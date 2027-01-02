package dev.relayapp;

import android.accessibilityservice.AccessibilityService;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.RoundedCorner;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * The card for a file on its way. It falls out of the camera like a drop, opens up right below it, at least as round as the
 * screen's own corners, and flows back into the camera in the end (see Drop). A received file adds two buttons, and so does the question
 * whether another Mac may send something. A touch does nothing, and pulling it up puts it away at any time. Only `progress` may be called from other threads. An accessibility
 * service may draw this without any further permission.
 */
final class Popup {
    /** Room at the round ends, in dp. */
    private static final int SIDE = 28, BUTTON_SIDE = 18;
    /** What the buttons add to the height, in dp. */
    private static final int EXTRA = 39;
    /** Where the question starts, in dp below the first line. */
    private static final int QUESTION_TOP = 50;
    private static final int CARD = 0xFF000000, EDGE = 0x24FFFFFF, TITLE = 0xFFF2F2F7, DETAIL = 0xFFB4B6C0, TRACK = 0xFF35373F;
    /** A soft spring that goes about 2% too far. */
    static final Interpolator OPEN = t -> t >= 1 ? 1 : (float) (1 - Math.exp(-7.2 * t) * (Math.cos(5.8 * t) + 7.2 / 5.8 * Math.sin(5.8 * t)));

    /** The way back: quick enough at first to carry on from the finger. */
    static final Interpolator BACK = new PathInterpolator(0.3f, 0.25f, 0.45f, 1);

    private final AccessibilityService service;
    private final WindowManager windows;
    private final Ui ui;
    /** The user put the card away. */
    private final Runnable onHidden;
    private final Supplier<Hole> camera;
    private Card card;

    Popup(AccessibilityService service, Supplier<Hole> camera, Runnable onHidden) {
        this.service = service;
        this.camera = camera;
        this.onHidden = onHidden;
        windows = service.getSystemService(WindowManager.class);
        ui = new Ui(service);
    }

    /** As much of the start of a name as fits, which tells files of one series apart, and always its ending. */
    static CharSequence shorten(String name, TextPaint paint, float width) {
        if (paint.measureText(name) <= width) return name;
        int dot = name.lastIndexOf('.');
        String ending = dot <= 0 || name.length() - dot > 8 ? "" : name.substring(dot + 1);
        CharSequence start = TextUtils.ellipsize(name, paint, width - paint.measureText(ending), TextUtils.TruncateAt.END);
        return start + ending;
    }

    /** Shows a file that starts moving; `key` stands for it in the other calls. */
    void start(Object key, String name, boolean incoming, String mac, long size) {
        Card c = show();
        c.begin(key, name, incoming, mac, size);
    }

    void progress(Object key, long bytes) {
        Card c = card;
        if (c != null && c.key == key) c.moved = bytes;
    }

    /** Says that the connection was lost, until it is back. */
    void waiting(Object key, boolean lost) {
        if (card != null && card.key == key) card.waiting(lost);
    }

    /** Leaves without a word, because the user cancelled the file. */
    boolean open() {
        return card != null;
    }

    void dismiss(Object key) {
        if (card != null && card.key == key) card.leave();
    }

    /** Shows a file that has arrived although its card was put away earlier. */
    void finished(Object key, String name, boolean incoming, String mac, long size, String detail, Runnable open, Runnable folder) {
        Card c = show();
        c.begin(key, name, incoming, mac, size);
        c.arrived(detail, open, folder);
    }

    /** The file has arrived. With `open` and `folder` the card offers both and stays a while. */
    void finish(Object key, String detail, Runnable open, Runnable folder) {
        if (card != null && card.key == key) card.finish(detail, open, folder);
    }

    /** Something the user should know, in a sentence. */
    void problem(String message) {
        show().problem(message);
    }

    /** Asks whether a Mac may send something. `answer` gets one of NearbySession's answers; putting the card away is a no. */
    void ask(Object key, String mac, String what, String code, IntConsumer answer) {
        show().ask(key, mac, what, code, answer);
    }

    /** Closes at once, for example when the phone is locked. */
    void close() {
        if (card == null) return;
        Card c = card;
        card = null;
        c.stop();
        windows.removeViewImmediate(c);
    }

    private Card show() {
        if (card != null && !card.closing) return card;
        close();
        Card c = new Card(service);
        try {
            windows.addView(c, c.place());
            card = c;
        } catch (WindowManager.BadTokenException e) { // Android is just turning Relay's access off
            Log.w(PhoneLink.TAG, "no card: " + e.getMessage());
        }
        return c;
    }

    /** “200 MB”, in the same units as Android's own Files app. */
    static String size(double bytes) {
        if (bytes < 1e3) return Math.round(bytes) + " B";
        if (bytes < 1e6) return Math.round(bytes / 1e3) + " KB";
        if (bytes < 1e9) return number(bytes / 1e6) + " MB";
        return String.format(Locale.getDefault(), "%.2f GB", bytes / 1e9);
    }

    /** “84 / 200 MB”; both in the unit of the whole file. */
    static String sizes(double moved, double all) {
        if (all < 1e3) return size(all);
        if (all < 1e6) return Math.round(moved / 1e3) + " / " + size(all);
        if (all < 1e9) return (all < 1e7 ? String.format(Locale.getDefault(), "%.1f", moved / 1e6) : String.valueOf(Math.round(moved / 1e6))) + " / " + size(all);
        return String.format(Locale.getDefault(), "%.2f", moved / 1e9) + " / " + size(all);
    }

    private static String number(double v) {
        return v < 10 ? String.format(Locale.getDefault(), "%.1f", v) : String.valueOf(Math.round(v));
    }

    private enum State {ASKING, WAITING, MOVING, FILLING, DONE, PROBLEM}

    private final class Card extends FrameLayout {
        volatile Object key;
        volatile long moved;
        boolean closing;
        private boolean lost;
        private State state = State.MOVING;
        private String name = "", detail = "", verb = "";
        private long size;
        /** From 0 to 1: the bar is full, the check mark is there, there is room for the buttons. */
        private float shown, done, grown;
        private long lastFrame;
        /** The card at rest, and in it the room above what it shows. */
        private int margin, corner, tight, top, height;
        private final Drop drop = new Drop(ui.dp(100) / 100f);
        private final Path path = new Path();
        /** The finger's way, and how far the card has followed it. */
        private float downY, dragY;
        private boolean dragging;
        private VelocityTracker speed;
        private Runnable openFile, openFolder;
        /** What the buttons or the question add to the height once `grown` is 1. */
        private int extra;
        private IntConsumer answer;
        private long askedAt;
        private final CheckBox always = new CheckBox(service);
        private final TextView code = line("", 32, "variable-display-small", TITLE), compare = line("Accept only if the computer shows the same code.", 14, "variable-body-medium", DETAIL);
        private final LinearLayout question = question();
        private final TextView openButton = button("Open", Ui.BLUE, Ui.ON_BLUE, () -> openFile), folderButton = button("Show in folder", TRACK, TITLE, () -> openFolder);
        private StaticLayout message;
        private ValueAnimator opening = way(Drop.COMES), leaving, finishing, growing, settling;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface strong = Typeface.create("variable-title-medium", Typeface.NORMAL), plain = Typeface.create("variable-body-medium", Typeface.NORMAL);
        private final Drawable mac = icon(R.drawable.ic_mac), check = icon(R.drawable.ic_check), info = icon(R.drawable.ic_info);
        private final Runnable leave = this::leave;

        Card(Context c) {
            super(c);
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            setWillNotDraw(false);
            addView(openButton);
            addView(folderButton);
            addView(question);
        }

        private TextView line(String s, float sp, String font, int color) {
            TextView t = new TextView(service);
            t.setText(s);
            t.setTextSize(sp);
            t.setTextColor(color);
            t.setTypeface(Typeface.create(font, Typeface.NORMAL));
            t.setGravity(Gravity.CENTER);
            return t;
        }

        private LinearLayout question() {
            LinearLayout all = new LinearLayout(service), buttons = new LinearLayout(service);
            all.setOrientation(LinearLayout.VERTICAL);
            code.setFontFeatureSettings("tnum");
            all.addView(code, new LinearLayout.LayoutParams(-1, -2));
            all.addView(compare, new LinearLayout.LayoutParams(-1, -2));
            always.setText("Always accept from this computer");
            always.setTextSize(15);
            always.setTextColor(TITLE);
            always.setTypeface(Typeface.create("variable-body-large", Typeface.NORMAL));
            always.setButtonTintList(new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}}, new int[] {Ui.BLUE, DETAIL}));
            always.setMinHeight(ui.dp(48));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.gravity = Gravity.CENTER_HORIZONTAL;
            p.topMargin = ui.dp(4);
            all.addView(always, p);
            for (boolean yes : new boolean[] {false, true}) {
                p = new LinearLayout.LayoutParams(0, ui.dp(44), 1);
                if (yes) p.setMarginStart(ui.dp(8));
                TextView b = button(yes ? "Accept" : "Decline", yes ? Ui.BLUE : TRACK, yes ? Ui.ON_BLUE : TITLE);
                b.setFilterTouchesWhenObscured(true);
                b.setOnClickListener(v -> {
                    // Not a tap that was meant for what the card has just covered.
                    if (SystemClock.uptimeMillis() - askedAt > 700) reply(!yes ? NearbySession.DECLINE : always.isChecked() ? NearbySession.ALWAYS : NearbySession.ACCEPT);
                });
                buttons.addView(b, p);
            }
            p = new LinearLayout.LayoutParams(-1, -2);
            p.topMargin = ui.dp(4);
            all.addView(buttons, p);
            all.setVisibility(INVISIBLE);
            return all;
        }

        private Drawable icon(int id) {
            return service.getDrawable(id).mutate();
        }

        // ---- Place on the screen

        WindowManager.LayoutParams place() {
            measureScreen();
            int half = Math.round((cardWidth() - 2 * ui.dp(BUTTON_SIDE) - ui.dp(8)) / 2);
            int wide = Math.round(cardWidth()) - 2 * ui.dp(BUTTON_SIDE);
            question.setLayoutParams(new LayoutParams(wide, -2));
            if (state == State.ASKING) {
                question.measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                extra = ui.dp(QUESTION_TOP) + question.getMeasuredHeight() + ui.dp(BUTTON_SIDE) - (height - top);
            }
            openButton.setLayoutParams(new LayoutParams(half, ui.dp(44)));
            folderButton.setLayoutParams(new LayoutParams(half, ui.dp(44)));
            // Only as high as the card, because the window takes every touch.
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, Math.round(drop.top) + height + extra + ui.dp(16),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            p.setFitInsetsTypes(0);
            p.setTitle("Relay transfer");
            return p;
        }

        /** The ends are half circles until the buttons appear. */
        private void measureScreen() {
            Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            margin = ui.dp(8);
            RoundedCorner c = d.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
            DisplayCutout cut = d.getCutout();
            Rect missing = cut == null ? new Rect() : cut.getBoundingRectTop();
            Hole h = missing.isEmpty() ? null : camera.get();
            // Without a camera in the middle it comes out of the edge of the screen; out of a wide notch, from its lower edge.
            boolean middle = h != null && (h.below() || missing.contains(Math.round(h.x()), Math.round(h.y())) && Math.abs(h.x() - windows.getMaximumWindowMetrics().getBounds().width() / 2f) < ui.dp(6));
            drop.cameraR = middle ? h.below() ? ui.dp(12) : h.r() : ui.dp(13);
            drop.cameraY = !middle ? -drop.cameraR - ui.dp(2) : h.below() ? missing.bottom - drop.cameraR : h.y();
            drop.top = middle ? Math.max(missing.bottom, drop.cameraY + drop.cameraR + ui.dp(7)) + ui.dp(4) : Math.max(margin, cut == null ? 0 : cut.getSafeInsetTop() + ui.dp(4));
            top = ui.dp(17);
            height = top + ui.dp(40 + 14 + 6 + 17);
            // With the buttons, the corners run parallel to the screen's own.
            tight = Math.max(ui.dp(28), c == null ? 0 : c.getRadius() - margin);
            corner = Math.max(height / 2, tight);
        }

        @Override protected void onConfigurationChanged(android.content.res.Configuration c) {
            super.onConfigurationChanged(c);
            if (isAttachedToWindow()) windows.updateViewLayout(this, place());
            if (state == State.PROBLEM) problem(name);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            opening.start();
        }

        /** Takes the drop from the beginning of its way to the end, as often as the screen shows a new picture. */
        private ValueAnimator way(float seconds) {
            ValueAnimator a = ValueAnimator.ofFloat(0, seconds);
            a.setDuration(Math.round(1000 * seconds));
            a.setInterpolator(null);
            a.addUpdateListener(v -> {
                if (v == leaving) {
                    opening.cancel();
                    drop.leaves = true;
                }
                drop.time = (float) v.getAnimatedValue();
                invalidate();
            });
            return a;
        }

        // ---- Touch. A touch does nothing; pulling the card up sends it back to where it came from. The file carries on.

        /** Nothing closes under the user's finger. */
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) removeCallbacks(leave);
            boolean handled = super.dispatchTouchEvent(e);
            if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && !closing && (state == State.DONE || state == State.PROBLEM)) stay(5000);
            return handled;
        }

        /** Also when the pull starts on a button. */
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            return follow(e);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            follow(e);
            return true;
        }

        private boolean follow(MotionEvent e) {
            if (closing) return true;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downY = e.getRawY();
                dragging = false;
                if (speed != null) speed.recycle();
                speed = VelocityTracker.obtain();
            }
            if (speed == null) return false;
            speed.addMovement(e);
            float y = e.getRawY() - downY;
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging && Math.abs(y) > ViewConfiguration.get(service).getScaledTouchSlop()) {
                    dragging = true;
                    downY += Math.signum(y) * ViewConfiguration.get(service).getScaledTouchSlop(); // no jump
                    y = e.getRawY() - downY;
                    if (settling != null) settling.cancel();
                }
                if (dragging) {
                    dragY = y < 0 ? y : ui.dp(14) * (float) Math.tanh(y / ui.dp(90));
                    invalidate();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean was = dragging;
                if (dragging) {
                    speed.computeCurrentVelocity(1000);
                    float up = -speed.getYVelocity();
                    if (action == MotionEvent.ACTION_UP && y < 0 && (up > ui.dp(300) || -y > ui.dp(32) && up > -ui.dp(150))) putAway();
                    else springBack();
                }
                speed.recycle();
                speed = null;
                dragging = false;
                return was;
            }
            return dragging;
        }

        private void springBack() {
            settling = ValueAnimator.ofFloat(dragY, 0);
            settling.setDuration(400);
            settling.setInterpolator(Ui.SPRING);
            settling.addUpdateListener(a -> {
                dragY = (float) a.getAnimatedValue();
                invalidate();
            });
            settling.start();
        }

        private void putAway() {
            if (closing) return;
            if (state == State.ASKING) {
                reply(NearbySession.DECLINE);
                return;
            }
            leave();
            onHidden.run();
        }

        /** The same for people who use a screen reader. */
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action != AccessibilityNodeInfo.ACTION_DISMISS) return super.performAccessibilityAction(action, arguments);
            putAway();
            return true;
        }

        /** Leaves by itself after `ms`, or later if the user has asked Android for more time to read. */
        private void stay(int ms) {
            removeCallbacks(leave);
            postDelayed(leave, service.getSystemService(AccessibilityManager.class).getRecommendedTimeoutMillis(ms,
                    AccessibilityManager.FLAG_CONTENT_TEXT | (openFile == null ? 0 : AccessibilityManager.FLAG_CONTENT_CONTROLS)));
        }

        // ---- What it shows

        void begin(Object key, String name, boolean incoming, String mac, long size) {
            moved = 0;
            this.key = key;
            this.name = name;
            this.size = size;
            verb = incoming ? "Receiving" : "Sending";
            shown = done = 0;
            restart(State.MOVING);
            setContentDescription(verb + " " + name + ", " + size(size) + (incoming ? ", from " : ", to ") + mac);
        }

        void ask(Object key, String mac, String what, String code, IntConsumer answer) {
            this.key = key;
            this.answer = answer;
            name = mac;
            detail = what;
            done = 0;
            restart(State.ASKING);
            always.setChecked(false);
            this.code.setText(code.substring(0, 3) + " " + code.substring(3));
            this.code.setContentDescription(String.join(" ", code.split("")));
            askedAt = SystemClock.uptimeMillis();
            fit();
            grow(0, 1, drop.time < 0.4f ? 420 : 120, null); // not before it has fallen
            performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            setContentDescription(mac + ". " + what);
        }

        /** After a yes the card stays, because the Mac's user compares the code as well. */
        private void reply(int a) {
            if (state != State.ASKING || closing) return;
            IntConsumer to = answer;
            answer = null;
            if (a != NearbySession.DECLINE) {
                state = State.WAITING;
                detail = "Now choose Send on the computer";
                setContentDescription(detail);
                grow(grown, 0, 0, () -> {
                    extra = 0;
                    fit();
                });
            }
            to.accept(a);
        }

        private void grow(float from, float to, long wait, Runnable then) {
            if (growing != null) {
                growing.removeAllListeners();
                growing.cancel();
            }
            growing = ValueAnimator.ofFloat(from, to);
            growing.setStartDelay(wait);
            growing.setDuration(to > from ? 600 : 300);
            growing.setInterpolator(to > from ? OPEN : Ui.EASE);
            growing.addUpdateListener(a -> {
                grown = (float) a.getAnimatedValue();
                invalidate();
            });
            if (then != null) growing.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator x) {
                    then.run();
                }
            });
            growing.start();
        }

        void finish(String detail, Runnable open, Runnable folder) {
            this.detail = detail;
            openFile = open;
            openFolder = folder;
            moved = size;
            state = State.FILLING;
            invalidate();
        }

        /** Shows at once what finish() leads to. The bar has nothing left to tell. */
        void arrived(String detail, Runnable open, Runnable folder) {
            this.detail = detail;
            openFile = open;
            openFolder = folder;
            moved = size;
            shown = done = 1;
            grown = open == null ? 0 : 1;
            extra = open == null ? 0 : ui.dp(EXTRA);
            state = State.DONE;
            fit();
            performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            setContentDescription(name + ". " + detail);
            stay(open == null ? 2500 : 10000);
        }

        void problem(String s) {
            key = null;
            name = s;
            restart(State.PROBLEM);
            text.setTypeface(strong);
            text.setTextSize(sp(15));
            message = StaticLayout.Builder.obtain(s, 0, s.length(), new TextPaint(text), Math.round(cardWidth()) - ui.dp(SIDE + 40 + 14 + SIDE))
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build();
            setContentDescription(s);
            stay(6000);
        }

        void waiting(boolean now) {
            if (now == lost) return;
            lost = now;
            if (lost) announceForAccessibility("Reconnecting");
            invalidate();
        }

        private void restart(State s) {
            boolean shrinking = state == State.WAITING && s == State.MOVING && grown > 0;
            lost = false;
            state = s;
            removeCallbacks(leave);
            if (finishing != null) finishing.cancel();
            openFile = openFolder = null;
            if (!shrinking) {
                if (growing != null) {
                    growing.removeAllListeners();
                    growing.cancel();
                }
                grown = 0;
                extra = 0;
            }
            fit();
            invalidate();
        }

        /** Also in the moment before a new window is on the screen, when isAttachedToWindow() is still false. */
        private void fit() {
            if (getParent() != null) windows.updateViewLayout(this, place());
        }

        /** The bar has filled: the check mark appears, and for a received file the card opens further to show what to do with it. */
        private void celebrate() {
            if (state != State.FILLING) return;
            state = State.DONE;
            performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            setContentDescription(name + ". " + detail);
            finishing = ValueAnimator.ofFloat(0, 1);
            finishing.setDuration(450);
            finishing.setInterpolator(Ui.SPRING);
            finishing.addUpdateListener(a -> {
                done = (float) a.getAnimatedValue();
                invalidate();
            });
            finishing.start();
            if (openFile == null) {
                stay(2500);
                return;
            }
            extra = ui.dp(EXTRA);
            fit();
            grow(0, 1, 120, null);
            stay(10000);
        }

        private void leave() {
            if (closing) return;
            closing = true;
            key = null;
            if (settling != null) settling.cancel();
            leaving = way(Drop.GOES);
            // It opens first, so that it never turns back in the middle of its fall.
            if (opening.isRunning()) leaving.setStartDelay((long) (1000 * Math.max(0, Drop.SETTLES - drop.time)));
            leaving.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator x) {
                    if (card == Card.this) close();
                }
            });
            leaving.start();
        }

        void stop() {
            closing = true;
            removeCallbacks(leave);
            for (ValueAnimator a : new ValueAnimator[] {opening, leaving, finishing, growing, settling}) {
                if (a == null) continue;
                a.removeAllListeners();
                a.cancel();
            }
        }

        // ---- Drawing

        private float cardWidth() {
            float w = getWidth() > 0 ? getWidth() : windows.getMaximumWindowMetrics().getBounds().width();
            return Math.min(w - 2 * margin, ui.dp(440));
        }

        private float sp(float v) {
            return android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
        }

        private void step() {
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(64, now - lastFrame);
            lastFrame = now;
            if (state != State.MOVING && state != State.FILLING) return;
            long bytes = moved;
            float target = size <= 0 ? state == State.FILLING ? 1 : 0 : Math.min(1, (float) bytes / size);
            if (drop.words() > 0) shown += (target - shown) * (1 - (float) Math.exp(-dt / 90));
            if (state == State.FILLING && shown > 0.995f) {
                shown = 1;
                post(this::celebrate);
            }
            if (Math.abs(target - shown) > 0.0005f || state == State.FILLING) postInvalidateOnAnimation();
            else postInvalidateDelayed(60);
        }

        @Override protected void onDraw(Canvas c) {
            step();
            float wide = cardWidth(), h = height + extra * grown;
            drop.high = h / 2;
            drop.half = wide / 2;
            drop.corner = Math.min(h / 2, corner + (tight - corner) * Math.min(1, grown));
            drop.pulled = dragY;
            float words = drop.words(), x = (getWidth() - wide) / 2, y = drop.middle() - h / 2;
            path.rewind();
            if (drop.still()) path.addRoundRect(x, y, x + wide, y + h, drop.corner, drop.corner, Path.Direction.CW);
            else drop.outline(new Drop.Line() {
                private final float middle = getWidth() / 2f;

                @Override public void from(float x, float y) {
                    path.moveTo(middle + x, y);
                }

                @Override public void to(float x, float y) {
                    path.lineTo(middle + x, y);
                }

                @Override public void close() {
                    path.close();
                }
            });
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(CARD);
            c.drawPath(path, paint);
            children(x, y + top, wide, words);
            if (words == 0) return;
            // So that it can be told from something black behind it.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(EDGE & 0xFFFFFF | Math.round((EDGE >>> 24) * words) << 24);
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            c.saveLayerAlpha(x, y, x + wide, y + h, Math.round(255 * words));
            c.translate(x, y + top);
            contents(c, wide);
            c.restore();
        }

        /** Moves the buttons with the card. */
        private void children(float x, float y, float wide, float words) {
            float a = words * Math.max(0, Math.min(1, (grown - 0.35f) / 0.5f)), up = y + ui.dp(54) + ui.dp(10) * (1 - Math.min(1, grown));
            boolean asks = state != State.DONE;
            put(openButton, x + ui.dp(BUTTON_SIDE), up, asks ? 0 : a);
            put(folderButton, x + wide - ui.dp(BUTTON_SIDE) - folderButton.getWidth(), up, asks ? 0 : a);
            put(question, x + ui.dp(BUTTON_SIDE), y + ui.dp(QUESTION_TOP) + ui.dp(10) * (1 - Math.min(1, grown)), asks ? a : 0);
        }

        private void put(View v, float x, float y, float alpha) {
            v.setTranslationX(x);
            v.setTranslationY(y);
            v.setAlpha(alpha);
            v.setVisibility(alpha == 0 ? INVISIBLE : VISIBLE);
        }

        private TextView button(String s, int back, int front, Supplier<Runnable> action) {
            TextView b = button(s, back, front);
            b.setOnClickListener(v -> {
                Runnable r = action.get();
                if (closing || r == null) return;
                leave();
                r.run();
            });
            return b;
        }

        private TextView button(String s, int back, int front) {
            TextView b = new TextView(service);
            b.setText(s);
            b.setTextColor(front);
            b.setTypeface(Typeface.create("variable-title-medium", Typeface.NORMAL));
            b.setMaxLines(1);
            b.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            b.setGravity(Gravity.CENTER);
            b.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(front & 0xFFFFFF | 0x33000000), round(back), round(-1)));
            b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(v, info);
                    info.setClassName(android.widget.Button.class.getName());
                }
            });
            return b;
        }

        private GradientDrawable round(int color) {
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(ui.dp(22));
            g.setColor(color);
            return g;
        }

        private void contents(Canvas c, float wide) {
            float side = ui.dp(SIDE), mid = side + ui.dp(20), row = ui.dp(20), left = side + ui.dp(54), right = wide - side;
            boolean bad = state == State.PROBLEM;
            float d = Math.max(0, Math.min(1, done));
            circle(c, mid, row, ui.dp(20), bad ? Ui.ORANGE : Ui.BLUE);
            if (bad) {
                draw(c, info, mid, row, 1, Ui.ON_ORANGE);
                c.translate(left, Math.max(0, row - message.getHeight() / 2f));
                message.getPaint().setColor(TITLE);
                message.draw(c);
                return;
            }
            draw(c, mac, mid, row, 1 - d, Ui.ON_BLUE);
            if (done > 0) {
                circle(c, mid, row, ui.dp(20) * Math.max(0, done), Ui.GREEN);
                draw(c, check, mid, row, d, Ui.ON_GREEN);
            }
            if (state == State.ASKING || state == State.WAITING) {
                for (int i = 0; i < 2; i++) {
                    text.setTypeface(i == 0 ? strong : plain);
                    text.setTextSize(sp(i == 0 ? 16 : 14));
                    text.setColor(i == 0 ? TITLE : DETAIL);
                    CharSequence s = TextUtils.ellipsize(i == 0 ? name : detail, text, right - left, TextUtils.TruncateAt.END);
                    c.drawText(s, 0, s.length(), left, row + ui.dp(i == 0 ? -3 : 16), text);
                }
                return;
            }
            // How far, on the right.
            text.setTypeface(strong);
            text.setTextSize(sp(16));
            text.setColor(TITLE);
            text.setFontFeatureSettings("tnum");
            String percent = (int) (shown * 100) + "%";
            float used = text.measureText("100%"), gap = ui.dp(12);
            text.setAlpha(Math.round(255 * (1 - d)));
            c.drawText(percent, right - text.measureText(percent), row + ui.dp(6), text);
            text.setAlpha(255);
            text.setFontFeatureSettings(null);
            CharSequence title = shorten(name, text, right - left - (used + gap) * (1 - d));
            c.drawText(title, 0, title.length(), left, row - ui.dp(3), text);
            text.setTypeface(plain);
            text.setTextSize(sp(14));
            text.setColor(DETAIL);
            text.setFontFeatureSettings("tnum");
            String second = state == State.DONE ? size(size) + " · " + detail : (lost ? "Reconnecting…" : verb) + " · " + sizes((double) shown * size, size);
            CharSequence line = TextUtils.ellipsize(second, text, right - left - (used + gap) * (1 - d), TextUtils.TruncateAt.END);
            c.drawText(line, 0, line.length(), left, row + ui.dp(16), text);
            text.setFontFeatureSettings(null);
            bar(c, side + ui.dp(4), wide - side - ui.dp(4), ui.dp(54), ui.dp(6), d, 1 - Math.max(0, Math.min(1, grown * 2.5f)));
        }

        /** Android's own style: the filled part and the rest are two rounded pieces with a gap. */
        private void bar(Canvas c, float from, float to, float y, float thick, float d, float strength) {
            if (strength == 0) return;
            float r = thick / 2, at = from + thick + (to - from - thick) * shown, gap = ui.dp(4);
            if (at + gap + thick < to) {
                paint.setColor(TRACK);
                c.drawRoundRect(at + gap, y, to, y + thick, r, r, paint);
            }
            paint.setColor(blend(Ui.BLUE, Ui.GREEN, d) & 0xFFFFFF | Math.round(255 * strength) << 24);
            c.drawRoundRect(from, y, at, y + thick, r, r, paint);
        }

        private int blend(int a, int b, float t) {
            return (int) new android.animation.ArgbEvaluator().evaluate(t, a, b);
        }

        private void circle(Canvas c, float x, float y, float r, int color) {
            paint.setColor(color);
            c.drawCircle(x, y, r, paint);
        }

        private void draw(Canvas c, Drawable d, float x, float y, float strength, int tint) {
            if (strength <= 0) return;
            int half = ui.dp(12);
            d.setTint(tint);
            d.setAlpha(Math.round(255 * strength));
            d.setBounds(Math.round(x) - half, Math.round(y) - half, Math.round(x) + half, Math.round(y) + half);
            d.draw(c);
        }
    }
}
