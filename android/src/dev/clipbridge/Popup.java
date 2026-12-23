package dev.clipbridge;

import android.accessibilityservice.AccessibilityService;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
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
import android.view.animation.Interpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.Locale;

/**
 * The card for a file on its way. It drops out of the top of the screen as a small pill around the camera and opens into a
 * wide one, at least as round as the screen's own corners. A received file adds two buttons. It follows a finger and can be
 * swiped away up or to a side, or hidden with its button, at any time. Only `progress` may be called from other threads. An accessibility
 * service may draw this without any further permission.
 */
final class Popup {
    /** Room at the round ends, in dp. */
    private static final int SIDE = 26, BUTTON_SIDE = 18;
    /** What the buttons add to the height, in dp. */
    private static final int EXTRA = 34;
    private static final int CARD = 0xFF17181C, EDGE = 0x24FFFFFF, TITLE = 0xFFF2F2F7, DETAIL = 0xFFB4B6C0, TRACK = 0xFF35373F;
    /** A soft spring that goes about 2% too far. */
    private static final Interpolator OPEN = t -> t >= 1 ? 1 : (float) (1 - Math.exp(-7.2 * t) * (Math.cos(5.8 * t) + 7.2 / 5.8 * Math.sin(5.8 * t)));

    private final AccessibilityService service;
    private final WindowManager windows;
    private final Ui ui;
    /** The user put the card away. */
    private final Runnable onHidden;
    private Card card;

    Popup(AccessibilityService service, Runnable onHidden) {
        this.service = service;
        this.onHidden = onHidden;
        windows = service.getSystemService(WindowManager.class);
        ui = new Ui(service);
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

    /** The file has arrived. With `open` and `folder` the card offers both and stays a while. */
    void finish(Object key, String detail, Runnable open, Runnable folder) {
        if (card != null && card.key == key) card.finish(detail, open, folder);
    }

    /** Something the user should know, in a sentence. */
    void problem(String message) {
        show().problem(message);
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
        card = new Card(service);
        windows.addView(card, card.place());
        return card;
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

    private enum State {MOVING, FILLING, DONE, PROBLEM}

    private final class Card extends FrameLayout {
        volatile Object key;
        volatile long moved;
        boolean closing;
        private State state = State.MOVING;
        private String name = "", detail = "", verb = "";
        private long size;
        /** From 0 to 1: the card has opened, the bar is full, the check mark is there, there is room for the buttons. */
        private float open, shown, done, grown;
        private long lastFrame;
        private int margin, corner, tight, top, height;
        /** The finger's way, and how far the card has followed it. */
        private float downX, downY, dragX, dragY;
        private boolean dragging, sideways;
        private VelocityTracker speed;
        private Runnable openFile, openFolder;
        private final TextView openButton = button("Open", Ui.BLUE, Ui.ON_BLUE, () -> openFile), folderButton = button("Show in folder", TRACK, TITLE, () -> openFolder);
        private final ImageView hide = new ImageView(service);
        private StaticLayout message;
        private ValueAnimator opening, finishing, growing, settling;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface strong = Typeface.create("variable-title-medium", Typeface.NORMAL), plain = Typeface.create("variable-body-medium", Typeface.NORMAL);
        private final Drawable mac = icon(R.drawable.ic_mac), check = icon(R.drawable.ic_check), info = icon(R.drawable.ic_info);
        private final Runnable leave = this::leave;

        Card(Context c) {
            super(c);
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            setWillNotDraw(false);
            hide.setScaleType(ImageView.ScaleType.CENTER);
            hide.setImageTintList(ColorStateList.valueOf(DETAIL));
            hide.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, round(-1)));
            hide.setContentDescription("Hide");
            hide.setOnClickListener(v -> putAway());
            addView(hide);
            addView(openButton);
            addView(folderButton);
        }

        private Drawable icon(int id) {
            return service.getDrawable(id).mutate();
        }

        // ---- Place on the screen

        WindowManager.LayoutParams place() {
            measureScreen();
            int half = Math.round((cardWidth() - 2 * ui.dp(BUTTON_SIDE) - ui.dp(8)) / 2);
            openButton.setLayoutParams(new LayoutParams(half, ui.dp(44)));
            folderButton.setLayoutParams(new LayoutParams(half, ui.dp(44)));
            hide.setLayoutParams(new LayoutParams(ui.dp(44), ui.dp(44)));
            // Only as high as the card, because the window takes every touch.
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, margin + height + (openFile == null ? 0 : ui.dp(EXTRA)) + ui.dp(8),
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

        /** The ends are half circles until the buttons appear. The contents start below the camera. */
        private void measureScreen() {
            Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            margin = ui.dp(8);
            RoundedCorner c = d.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
            DisplayCutout cut = d.getCutout();
            Rect camera = cut == null ? new Rect() : cut.getBoundingRectTop();
            top = Math.max(ui.dp(18), camera.isEmpty() ? 0 : cut.getSafeInsetTop() - margin);
            height = top + ui.dp(40 + 14 + 6 + 22);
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
            opening = ValueAnimator.ofFloat(0, 1);
            opening.setDuration(700);
            opening.setInterpolator(OPEN);
            opening.addUpdateListener(a -> {
                open = (float) a.getAnimatedValue();
                invalidate();
            });
            opening.start();
        }

        // ---- Touch. The card follows the finger and leaves upwards or to a side; the file carries on.

        /** Nothing closes under the user's finger. */
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) removeCallbacks(leave);
            boolean handled = super.dispatchTouchEvent(e);
            if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && !closing && (state == State.DONE || state == State.PROBLEM)) stay(4000);
            return handled;
        }

        /** Also when the swipe starts on a button. */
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
                downX = e.getRawX();
                downY = e.getRawY();
                dragging = false;
                if (speed != null) speed.recycle();
                speed = VelocityTracker.obtain();
            }
            if (speed == null) return false;
            speed.addMovement(e);
            float x = e.getRawX() - downX, y = e.getRawY() - downY;
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging && Math.hypot(x, y) > ViewConfiguration.get(service).getScaledTouchSlop()) {
                    dragging = true;
                    sideways = Math.abs(x) > Math.abs(y);
                    if (settling != null) settling.cancel();
                }
                if (dragging) {
                    dragX = sideways ? x : 0;
                    dragY = sideways ? 0 : y < 0 ? y : ui.dp(16) * (float) Math.tanh(y / ui.dp(80));
                    invalidate();
                }
            } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                if (dragging) {
                    speed.computeCurrentVelocity(1000);
                    float v = sideways ? speed.getXVelocity() * Math.signum(x) : -speed.getYVelocity(), way = sideways ? Math.abs(x) : -y;
                    boolean away = action == MotionEvent.ACTION_UP && way > 0 && (v > ui.dp(400) || way > ui.dp(sideways ? 110 : 28) && v > -ui.dp(200));
                    if (away) throwAway();
                    else settle(0, 0, null);
                }
                speed.recycle();
                speed = null;
                boolean was = dragging;
                dragging = false;
                return was;
            }
            return dragging;
        }

        private void throwAway() {
            closing = true;
            key = null;
            settle(sideways ? Math.signum(dragX) * getWidth() : 0, sideways ? 0 : -(margin + height + ui.dp(EXTRA)), () -> {
                if (card == Card.this) close();
            });
            onHidden.run();
        }

        private void settle(float x, float y, Runnable then) {
            float fromX = dragX, fromY = dragY;
            settling = ValueAnimator.ofFloat(0, 1);
            settling.setDuration(then == null ? 350 : 220);
            settling.setInterpolator(Ui.EASE);
            settling.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                dragX = fromX + (x - fromX) * t;
                dragY = fromY + (y - fromY) * t;
                invalidate();
            });
            if (then != null) settling.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator x) {
                    then.run();
                }
            });
            settling.start();
        }

        private void putAway() {
            if (closing) return;
            leave();
            onHidden.run();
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

        void finish(String detail, Runnable open, Runnable folder) {
            this.detail = detail;
            openFile = open;
            openFolder = folder;
            moved = size;
            state = State.FILLING;
            invalidate();
        }

        void problem(String s) {
            key = null;
            name = s;
            restart(State.PROBLEM);
            text.setTypeface(strong);
            text.setTextSize(sp(15));
            message = StaticLayout.Builder.obtain(s, 0, s.length(), new TextPaint(text), Math.round(cardWidth()) - ui.dp(SIDE + 40 + 14 + 32 + SIDE))
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build();
            setContentDescription(s);
            stay(6000);
        }

        private void restart(State s) {
            state = s;
            removeCallbacks(leave);
            if (finishing != null) finishing.cancel();
            if (growing != null) growing.cancel();
            openFile = openFolder = null;
            grown = 0;
            hide.setImageResource(s == State.PROBLEM ? R.drawable.ic_close : R.drawable.ic_up);
            fit();
            invalidate();
        }

        private void fit() {
            if (isAttachedToWindow()) windows.updateViewLayout(this, place());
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
            hide.setImageResource(R.drawable.ic_close);
            if (openFile == null) {
                stay(2500);
                return;
            }
            fit();
            growing = ValueAnimator.ofFloat(0, 1);
            growing.setStartDelay(120);
            growing.setDuration(600);
            growing.setInterpolator(OPEN);
            growing.addUpdateListener(a -> {
                grown = (float) a.getAnimatedValue();
                invalidate();
            });
            growing.start();
            stay(10000);
        }

        private void leave() {
            if (closing) return;
            closing = true;
            key = null;
            opening.cancel();
            ValueAnimator a = ValueAnimator.ofFloat(open, 0);
            a.setDuration(380);
            a.setInterpolator(Ui.EASE);
            a.addUpdateListener(v -> {
                open = (float) v.getAnimatedValue();
                invalidate();
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator x) {
                    if (card == Card.this) close();
                }
            });
            opening = a;
            a.start();
        }

        void stop() {
            closing = true;
            removeCallbacks(leave);
            opening.removeAllListeners();
            opening.cancel();
            for (ValueAnimator a : new ValueAnimator[] {finishing, growing, settling}) {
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
            if (open > 0.6f) shown += (target - shown) * (1 - (float) Math.exp(-dt / 90));
            if (state == State.FILLING && shown > 0.995f) {
                shown = 1;
                post(this::celebrate);
            }
            if (Math.abs(target - shown) > 0.0005f || state == State.FILLING) postInvalidateOnAnimation();
            else postInvalidateDelayed(60);
        }

        @Override protected void onDraw(Canvas c) {
            step();
            c.translate(dragX, dragY);
            float pillW = ui.dp(96), pillH = ui.dp(34), wide = cardWidth();
            float w = pillW + (wide - pillW) * open, h = pillH + (height + ui.dp(EXTRA) * grown - pillH) * open, y = -pillH - ui.dp(4) + (margin + pillH + ui.dp(4)) * Math.min(1, open * 1.6f);
            float x = (getWidth() - w) / 2, round = corner + (tight - corner) * Math.min(1, grown), r = Math.min(h / 2, pillH / 2 + (round - pillH / 2) * Math.min(1, open));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(CARD);
            c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(EDGE);
            c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
            paint.setStyle(Paint.Style.FILL);
            float visible = Math.max(0, Math.min(1, (open - 0.55f) / 0.35f));
            children((getWidth() - wide) / 2 + dragX, y + top + dragY, wide, visible);
            if (visible == 0) return;
            c.saveLayerAlpha(x, y, x + w, y + h, Math.round(255 * visible));
            c.translate((getWidth() - wide) / 2, y + top);
            contents(c, wide);
            c.restore();
        }

        /** Moves the buttons with the card. */
        private void children(float x, float y, float wide, float visible) {
            put(hide, x + wide - ui.dp(SIDE + 14 + 22), y + ui.dp(20 - 22), visible);
            float a = visible * Math.max(0, Math.min(1, (grown - 0.35f) / 0.5f)), up = y + ui.dp(54) + ui.dp(10) * (1 - Math.min(1, grown));
            put(openButton, x + ui.dp(BUTTON_SIDE), up, a);
            put(folderButton, x + wide - ui.dp(BUTTON_SIDE) - folderButton.getWidth(), up, a);
        }

        private void put(View v, float x, float y, float alpha) {
            v.setTranslationX(x);
            v.setTranslationY(y);
            v.setAlpha(alpha);
            v.setVisibility(alpha == 0 ? INVISIBLE : VISIBLE);
        }

        private TextView button(String s, int back, int front, java.util.function.Supplier<Runnable> action) {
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
                @Override public void onInitializeAccessibilityNodeInfo(View v, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(v, info);
                    info.setClassName(android.widget.Button.class.getName());
                }
            });
            b.setOnClickListener(v -> {
                Runnable r = action.get();
                if (closing || r == null) return;
                leave();
                r.run();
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
            float side = ui.dp(SIDE), mid = side + ui.dp(20), row = ui.dp(20), left = side + ui.dp(54), right = wide - side - ui.dp(32);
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
            // How far, next to the button that hides the card.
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
            CharSequence title = TextUtils.ellipsize(name, text, right - left - (used + gap) * (1 - d), TextUtils.TruncateAt.MIDDLE);
            c.drawText(title, 0, title.length(), left, row - ui.dp(3), text);
            text.setTypeface(plain);
            text.setTextSize(sp(14));
            text.setColor(DETAIL);
            text.setFontFeatureSettings("tnum");
            String second = state == State.DONE ? size(size) + " · " + detail : verb + " · " + sizes((double) shown * size, size);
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
