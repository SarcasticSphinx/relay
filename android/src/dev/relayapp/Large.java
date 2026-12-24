package dev.relayapp;

import android.accessibilityservice.AccessibilityService;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.RoundedCorner;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageButton;

/**
 * What the ring shows, as a card like the one for files: it grows out of the camera when the camera is held, and goes back
 * there when it is pulled up or left alone. Main thread only.
 */
final class Large extends FrameLayout {
    interface Content {
        String title();

        String second();

        /** On the right, and how big. */
        String value();

        int valueSize();

        /** A picture that fills the card, or null; then there is an icon. */
        Bitmap picture();

        int icon();

        /** Something to draw instead of the icon, or null. */
        Drawable drawing();

        int color();

        /** How far along it is, from 0 to 1; negative for no bar. */
        float progress();

        /** The strength of the notes that move the bar, or null for a plain one. */
        float[] notes(float dt);

        /** Up to three round buttons, 0 where there is none. The one at `mainButton` has the colour. */
        int[] buttons();

        int mainButton();

        String buttonSays(int i);

        void press(int i);

        /** What a tap on the picture and the words opens, for TalkBack; null for nothing. */
        String linkSays();

        void follow();

        long next();

        /** Whether a tap on the bar goes there. */
        default boolean seeks() {
            return false;
        }

        void seek(float part);

        /** What `value` would be with the bar there. */
        default String valueAt(float part) {
            return value();
        }

        /** The heart: 0 for none, 1 for an empty one, 2 for a full one. */
        default int heart() {
            return 0;
        }

        void pressHeart();

        /** How far a big slider is, from 0 to 1; negative for none. */
        default float level() {
            return -1;
        }

        void level(float part);

        /** Into how many steps the bar is divided; 0 for a whole one. */
        default int steps() {
            return 0;
        }

        /** Two lines about something that can be turned on, for a card of its own below this one; or null. */
        default String[] offer() {
            return null;
        }

        /** The user wants it, or doesn't. */
        default void offer(boolean taken) {}

        /** Two lines beside the only button, or null. */
        default String[] foot() {
            return null;
        }
    }

    private static final int CARD = 0xFF17181C, EDGE = 0x24FFFFFF, TITLE = 0xFFF2F2F7, DETAIL = 0xFFB4B6C0, TRACK = 0xFF35373F,
            /** On a picture. */
            DETAIL_ON = 0xFFECECF1, TRACK_ON = 0x59FFFFFF, BUTTON_ON = 0xCC44464E;
    /** In dp: the room at the sides, a button, the size of the ring that it comes from. */
    private static final int SIDE = 26, BUTTON = 52, RING = 40;
    /** The notes on the bar, in dp: the room of the lowest and of the highest, and how far the strongest gets. */
    private static final float WIDE = 17, THIN = 11, HIGH = 10;
    /** How many steps can be felt along the bar. */
    private static final int STEPS = 40;

    private final Content content;
    private final WindowManager windows;
    private final Ui ui;
    private final Runnable gone;
    private final ImageButton[] buttons = new ImageButton[3];
    /** Over the picture and the words, over the bar, and over the big slider, which are only drawn. */
    private final View link, seek, slider;
    private final ImageButton heart;
    /** The offer below the card, with a small ring that shows it, what closes it, and how far it is out, from 0 to 1. */
    private final String[] offer;
    private final View take;
    private final ImageButton refuse;
    private float offered, beat;
    private ValueAnimator offering;
    private static final int OFFER = 68, APART = 8;
    /** The card comes first, so that each can be read by itself. */
    private final Runnable bring = () -> offer(1, 560, Popup.OPEN, null);
    private int hearted = -1;
    /** Where the finger holds the bar, or -1; and where the bar is drawn, which glides there after a tap. */
    private float held = -1, shows = -1;
    /** One button at the right edge; and nothing below the bar. */
    private final boolean aside, bare;
    private final int[] icons = new int[3], colors = new int[3];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), small = new Paint(art);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface strong = Typeface.create("variable-title-medium", Typeface.NORMAL), plain = Typeface.create("variable-body-medium", Typeface.NORMAL);
    private final Path wave = new Path();
    private final boolean bar;
    /** The picture on the card, and how much of it can be seen: it comes in softly when it arrives after its song. */
    private Bitmap picture;
    private float seen, valueWide;
    private LinearGradient shade;
    private int margin, top, height, corner, camera, middle;
    private float open;
    /** 1 while a finger holds the bar. */
    private float thick;
    private long last;
    private boolean closing, dragging;
    private float downY, dragY, lowest = Float.MAX_VALUE;
    private VelocityTracker speed;
    private ValueAnimator moving;
    private final int stay;
    private final Hole at;
    private final Runnable leave = this::leave;

    /** `gone` runs once it is back in the camera, and `stay` is how long it stays without a touch. */
    Large(AccessibilityService service, Hole at, Content content, int stay, Runnable gone) {
        super(service);
        this.at = at;
        this.content = content;
        offer = content.offer();
        this.stay = offer == null ? stay : stay + 4000; // there is more to read
        this.gone = gone;
        windows = service.getSystemService(WindowManager.class);
        ui = new Ui(service);
        bar = content.progress() >= 0;
        aside = content.level() >= 0 || content.foot() != null;
        int count = content.heart();
        for (int i : content.buttons()) count += i;
        bare = !aside && count == 0;
        setWillNotDraw(false);
        for (int i = 0; i < 3; i++) {
            int n = i;
            ImageButton b = buttons[i] = new ImageButton(service);
            b.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
            b.setScaleType(ImageButton.ScaleType.FIT_CENTER);
            b.setAlpha(0f);
            b.setOnClickListener(v -> {
                if (closing) return;
                content.press(n);
                invalidate();
            });
            addView(b, new LayoutParams(ui.dp(BUTTON), ui.dp(BUTTON)));
        }
        link = new View(service);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(ui.dp(14));
        shape.setColor(-1);
        link.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, shape));
        link.setVisibility(GONE);
        link.setOnClickListener(v -> {
            if (closing) return;
            content.follow();
            leave();
        });
        addView(link, new LayoutParams(0, 0));
        seek = new Slide(service, "Place in the song", content::progress, content::seek, true);
        slider = new Slide(service, "Brightness", content::level, content::level, false);
        for (View v : new View[] {seek, slider}) addView(v, new LayoutParams(0, 0));
        seek.setVisibility(content.seeks() ? VISIBLE : GONE);
        slider.setVisibility(content.level() >= 0 ? VISIBLE : GONE);
        // Only the heart itself, without a ground.
        heart = new ImageButton(service);
        heart.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        heart.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        heart.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, round(-1)));
        heart.setAlpha(0f);
        heart.setOnClickListener(v -> {
            if (closing) return;
            content.pressHeart();
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
            v.setScaleX(0.7f);
            v.setScaleY(0.7f);
            v.animate().scaleX(1).scaleY(1).setDuration(500).setInterpolator(Ui.SPRING);
            invalidate();
        });
        addView(heart, new LayoutParams(ui.dp(BUTTON), ui.dp(BUTTON)));
        take = new View(service);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(ui.dp(OFFER) / 2f);
        pill.setColor(-1);
        take.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, pill));
        take.setVisibility(GONE);
        take.setOnClickListener(v -> {
            if (closing) return;
            content.offer(true);
            leave();
        });
        addView(take, new LayoutParams(0, 0));
        refuse = new ImageButton(service);
        refuse.setImageResource(R.drawable.ic_ring_close);
        refuse.setImageTintList(ColorStateList.valueOf(DETAIL));
        refuse.setPadding(ui.dp(15), ui.dp(15), ui.dp(15), ui.dp(15));
        refuse.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        refuse.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, round(-1)));
        refuse.setContentDescription("Not now");
        refuse.setVisibility(GONE);
        refuse.setOnClickListener(v -> {
            if (closing) return;
            content.offer(false);
            withdraw();
        });
        addView(refuse, new LayoutParams(ui.dp(48), ui.dp(48)));
        if (offer != null) take.setContentDescription(offer[0] + ". " + offer[1]);
        refresh();
        setContentDescription(content.title() + ". " + content.second());
    }

    void show() {
        windows.addView(this, place());
        move(0, 1, 620, Popup.OPEN, null);
        if (offer != null) postDelayed(bring, 900);
        rest();
    }

    /** At once, for example when the phone is locked. */
    void close() {
        closing = true;
        removeCallbacks(leave);
        removeCallbacks(bring);
        if (offering != null) {
            offering.removeAllListeners();
            offering.cancel();
        }
        if (moving != null) {
            moving.removeAllListeners();
            moving.cancel();
        }
        if (getParent() != null) windows.removeViewImmediate(this);
    }

    /** Brings the offer out from behind the card, or back. */
    private void offer(float to, long time, android.view.animation.Interpolator how, Runnable then) {
        if (offering != null) offering.cancel();
        take.setVisibility(to == 1 ? VISIBLE : GONE);
        refuse.setVisibility(to == 1 ? VISIBLE : GONE);
        offering = ValueAnimator.ofFloat(offered, to);
        offering.setDuration(time);
        offering.setInterpolator(how);
        offering.addUpdateListener(a -> {
            offered = (float) a.getAnimatedValue();
            invalidate();
        });
        if (then != null) offering.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator x) {
                then.run();
            }
        });
        offering.start();
    }

    private void withdraw() {
        offer(0, 260, Popup.BACK, () -> {
            if (getParent() == null || closing) return;
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) getLayoutParams();
            p.height = margin + height + ui.dp(12); // what is below the card can be touched again
            windows.updateViewLayout(this, p);
        });
    }

    void leave() {
        if (closing) return;
        closing = true;
        removeCallbacks(leave);
        removeCallbacks(bring);
        if (offered > 0) offer(0, 200, Popup.BACK, null); // back behind the card first
        move(open, 0, 420, Popup.BACK, gone);
    }

    private void rest() {
        removeCallbacks(leave);
        if (stay > 0) postDelayed(leave, getContext().getSystemService(AccessibilityManager.class).getRecommendedTimeoutMillis(stay,
                AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_CONTROLS));
    }

    private void move(float from, float to, long time, android.view.animation.Interpolator how, Runnable then) {
        if (moving != null) moving.cancel();
        moving = ValueAnimator.ofFloat(from, to);
        moving.setDuration(time);
        moving.setInterpolator(how);
        moving.addUpdateListener(a -> {
            open = (float) a.getAnimatedValue();
            invalidate();
        });
        if (then != null) moving.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator x) {
                then.run();
            }
        });
        moving.start();
    }

    private WindowManager.LayoutParams place() {
        Display d = getContext().getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        margin = ui.dp(8);
        DisplayCutout cut = d.getCutout();
        Rect hole = cut == null ? new Rect() : cut.getBoundingRectTop();
        RoundedCorner c = d.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
        camera = Math.round(at.y());
        middle = Math.round(at.x());
        top = Math.max(ui.dp(18), hole.isEmpty() ? 0 : cut.getSafeInsetTop() - margin);
        corner = Math.max(ui.dp(28), c == null ? 0 : c.getRadius() - margin);
        height = top + ui.dp(bare ? 94 : 40 + (bar ? 32 : 6) + 10 + BUTTON + 18);
        // Only as high as the card, because the window takes every touch.
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, margin + height + ui.dp(offer == null ? 12 : APART + OFFER + 12),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        p.setTitle("Relay card");
        return p;
    }

    /** The buttons change with what they do, for example from pause to play. */
    private void refresh() {
        int[] now = content.buttons();
        for (int i = 0; i < 3; i++) {
            int color = i == content.mainButton() ? content.color() : picture != null ? BUTTON_ON : TRACK;
            if (now[i] == icons[i] && color == colors[i]) continue;
            icons[i] = now[i];
            colors[i] = color;
            ImageButton b = buttons[i];
            b.setVisibility(now[i] == 0 ? GONE : VISIBLE);
            if (now[i] == 0) continue;
            int front = i == content.mainButton() ? 0xFF000000 : TITLE;
            b.setImageDrawable(getContext().getDrawable(now[i]).mutate());
            b.setImageTintList(ColorStateList.valueOf(front));
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(front & 0xFFFFFF | 0x33000000), round(color), round(-1)));
            b.setContentDescription(content.buttonSays(i));
        }
        int h = content.heart();
        if (h != hearted) {
            hearted = h;
            heart.setVisibility(h == 0 ? GONE : VISIBLE);
            if (h != 0) {
                heart.setImageResource(h == 2 ? R.drawable.ic_ring_hearted : R.drawable.ic_ring_heart);
                heart.setImageTintList(ColorStateList.valueOf(h == 2 ? content.color() : TITLE));
                heart.setContentDescription(h == 2 ? "In your Liked Songs" : "Like");
            }
        }
        String says = content.linkSays();
        link.setVisibility(says == null ? GONE : VISIBLE);
        if (!TextUtils.equals(says, link.getContentDescription())) link.setContentDescription(says);
    }

    private static GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** Follows a finger along the bar or the big slider. For a screen reader it is a slider like any other. */
    private final class Slide extends View {
        private final java.util.function.Supplier<Float> at;
        private final java.util.function.Consumer<Float> to;
        /** The bar goes there when the finger is lifted, the big slider at once. */
        private final boolean later;
        private float from;
        private boolean moved;
        private int step;

        Slide(android.content.Context c, String says, java.util.function.Supplier<Float> at, java.util.function.Consumer<Float> to, boolean later) {
            super(c);
            this.at = at;
            this.to = to;
            this.later = later;
            setContentDescription(says);
            setFocusable(true);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (closing) return true;
            int what = e.getActionMasked();
            float side = later ? ui.dp(12) : 0, part = Math.max(0, Math.min(1, (e.getX() - side) / (getWidth() - 2 * side)));
            if (what == MotionEvent.ACTION_DOWN) {
                from = e.getRawX();
                moved = false;
                step = Math.round(part * STEPS);
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); // it is held now
            }
            // Along the bar it is no longer a pull at the card.
            if (what == MotionEvent.ACTION_MOVE && Math.abs(e.getRawX() - from) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                moved = true;
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            // Every step on the way can be felt, and the two ends more.
            int now = Math.round(part * STEPS);
            if (moved && what == MotionEvent.ACTION_MOVE && now != step) {
                step = now;
                performHapticFeedback(now == 0 || now == STEPS ? android.view.HapticFeedbackConstants.VIRTUAL_KEY 
                        : android.os.Build.VERSION.SDK_INT < 34 ? android.view.HapticFeedbackConstants.CLOCK_TICK : android.view.HapticFeedbackConstants.SEGMENT_TICK);
            }
            if (what == MotionEvent.ACTION_CANCEL) held = -1;
            else if (!later) to.accept(part);
            else if (what == MotionEvent.ACTION_UP) {
                held = -1;
                to.accept(part);
                if (moved) performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); // and let go
            } else held = part;
            Large.this.invalidate();
            return true;
        }

        @Override public CharSequence getAccessibilityClassName() {
            return "android.widget.SeekBar";
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, at.get() * 100));
            i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            int way = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD ? -1 : 0;
            if (way == 0) return super.performAccessibilityAction(action, arguments);
            to.accept(Math.max(0, Math.min(1, at.get() + way * 0.1f)));
            Large.this.invalidate();
            return true;
        }
    }

    // ---- Touch: pulling it up sends it back into the camera, also from a button.

    /** Nothing closes under the user's finger. */
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) removeCallbacks(leave);
        boolean handled = super.dispatchTouchEvent(e);
        if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && !closing) rest();
        return handled;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        return follow(e);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        follow(e);
        return true;
    }

    private boolean follow(MotionEvent e) {
        if (closing) return true;
        int what = e.getActionMasked(), slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        if (what == MotionEvent.ACTION_DOWN) {
            downY = e.getRawY();
            dragging = false;
            if (speed != null) speed.recycle();
            speed = VelocityTracker.obtain();
        }
        if (speed == null) return false;
        speed.addMovement(e);
        float y = e.getRawY() - downY;
        if (what == MotionEvent.ACTION_MOVE) {
            if (!dragging && Math.abs(y) > slop) {
                dragging = true;
                downY += Math.signum(y) * slop; // no jump
                y = e.getRawY() - downY;
            }
            if (dragging) {
                dragY = y < 0 ? y : ui.dp(14) * (float) Math.tanh(y / ui.dp(90));
                invalidate();
            }
        } else if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) {
            boolean was = dragging;
            dragging = false;
            if (was) {
                speed.computeCurrentVelocity(1000);
                float up = -speed.getYVelocity();
                if (what == MotionEvent.ACTION_UP && y < 0 && (up > ui.dp(300) || -y > ui.dp(32) && up > -ui.dp(150))) leave();
                else {
                    ValueAnimator back = ValueAnimator.ofFloat(dragY, 0);
                    back.setDuration(400);
                    back.setInterpolator(Ui.SPRING);
                    back.addUpdateListener(a -> {
                        if (dragging || closing) return;
                        dragY = (float) a.getAnimatedValue();
                        invalidate();
                    });
                    back.start();
                }
            }
            speed.recycle();
            speed = null;
            return was;
        }
        return dragging;
    }

    /** The same for people who use a screen reader. */
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS);
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action != AccessibilityNodeInfo.ACTION_DISMISS) return super.performAccessibilityAction(action, arguments);
        leave();
        return true;
    }

    // ---- Drawing

    @Override protected void onDraw(Canvas c) {
        long time = getDrawingTime();
        float dt = last == 0 ? 0.016f : Math.min(0.05f, (time - last) / 1000f);
        last = time;
        cover(dt);
        refresh();
        float wide = Math.min(getWidth() - 2 * margin, ui.dp(440)), ring = ui.dp(RING), part = Math.min(1, open);
        float w = ring + (wide - ring) * open, h = ring + (height - ring) * open;
        float y = camera - ring / 2 + (margin - camera + ring / 2) * part, drag = dragY;
        if (closing) {
            // From where the finger left it, back into the camera.
            drag = Math.min(dragY * open, lowest - y - h);
            lowest = Math.max(camera + ring / 2, y + h + drag);
            drag = Math.max(drag, dragY);
        }
        // Out of the camera, wherever that is, and to the middle of the screen.
        float x = middle + (getWidth() / 2f - middle) * part - w / 2, r = Math.min(h / 2, ring / 2 + (corner - ring / 2) * part), visible = Math.max(0, Math.min(1, (open - 0.6f) / 0.35f));
        c.save();
        c.translate(0, drag);
        if (offered > 0) offer(c, wide, y + h, dt);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(CARD);
        c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
        if (picture != null) {
            // It fills the open card, and stays where it is while the card opens around it.
            float left = (getWidth() - wide) / 2, scale = Math.max(wide / picture.getWidth(), (float) height / picture.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate(left + (wide - picture.getWidth() * scale) / 2, y + (height - picture.getHeight() * scale) / 2);
            art.getShader().setLocalMatrix(m);
            int strength = Math.round(255 * seen * part);
            art.setAlpha(strength);
            c.drawRoundRect(x, y, x + w, y + h, r, r, art);
            // Dark enough behind the words and the bar, and lighter below them, where the buttons have a ground of their own.
            if (shade == null) {
                float words = (float) (top + ui.dp(68)) / height, dark = darkness(wide, words);
                shade = new LinearGradient(0, 0, 0, 1, new int[] {black(dark), black(dark), black(Math.min(dark, 0.3f))},
                        new float[] {0, words, 1}, Shader.TileMode.CLAMP);
            }
            m.setScale(1, height);
            m.postTranslate(0, y);
            shade.setLocalMatrix(m);
            paint.setColor(0xFF000000);
            paint.setAlpha(strength);
            paint.setShader(shade);
            c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
            paint.setShader(null);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(1));
        paint.setColor(EDGE);
        c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
        paint.setStyle(Paint.Style.FILL);
        float[] notes = content.notes(dt);
        if (visible > 0) {
            c.saveLayerAlpha(x, y, x + w, y + h, Math.round(255 * visible));
            c.translate((getWidth() - wide) / 2, y + top);
            contents(c, wide, notes, dt);
            c.restore();
        }
        c.restore();
        placeButtons(wide, y + height - ui.dp(BUTTON + 18) + drag, visible);
        placeLink(wide, y + top + drag);
        float start = (getWidth() - wide) / 2;
        put(seek, start + ui.dp(SIDE - 8), y + top + ui.dp(46) + drag, wide - 2 * ui.dp(SIDE - 8), ui.dp(35));
        put(slider, start + ui.dp(SIDE), y + top + ui.dp(56) + drag, sliderWide(wide), ui.dp(BUTTON));
        heart.setTranslationX(Math.round(start + wide - ui.dp(45) - ui.dp(BUTTON) / 2f));
        heart.setTranslationY(Math.round(y + height - ui.dp(BUTTON + 18) + drag));
        heart.setAlpha(visible);
        float low = y + h + ui.dp(APART) + drag;
        put(take, start, low, wide, ui.dp(OFFER));
        refuse.setTranslationX(Math.round(start + wide - ui.dp(58)));
        refuse.setTranslationY(Math.round(low + ui.dp(10)));
        refuse.setAlpha(Math.max(0, Math.min(1, (offered - 0.6f) / 0.35f)));
        if (!moving.isRunning() && !closing) {
            if (content.next() == 1 || offered > 0 && ValueAnimator.areAnimatorsEnabled() || picture != null && seen < 1 || bar && (Math.abs(shows - at()) > 0.001f || thick > 0.01f && thick < 0.99f || waves(notes))) postInvalidateOnAnimation();
            else postInvalidateDelayed(content.next());
        }
    }

    /** It grows out from behind the card, as the card does out of the camera. `y` is where the card ends. */
    private void offer(Canvas c, float wide, float y, float dt) {
        float high = ui.dp(OFFER), size = ui.dp(RING) + (high - ui.dp(RING)) * Math.min(1, offered), w = size + (wide - size) * offered;
        float x = (getWidth() - w) / 2, up = y - size + (ui.dp(APART) + size) * offered, r = size / 2;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF000000);
        c.drawRoundRect(x, up, x + w, up + size, r, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(1));
        paint.setColor(EDGE);
        c.drawRoundRect(x, up, x + w, up + size, r, r, paint);
        paint.setStyle(Paint.Style.FILL);
        float visible = Math.max(0, Math.min(1, (offered - 0.6f) / 0.35f));
        if (visible == 0) return;
        c.saveLayerAlpha(x, up, x + w, up + size, Math.round(255 * visible));
        if (ValueAnimator.areAnimatorsEnabled()) beat += dt;
        float mid = up + size / 2, left = (getWidth() - wide) / 2 + ui.dp(74);
        c.save();
        c.translate((getWidth() - wide) / 2 + ui.dp(39), mid);
        c.scale(ui.dp(1), ui.dp(1));
        Ring.demo(c, paint, wave, beat, content.color());
        c.restore();
        text.clearShadowLayer();
        for (int i = 0; i < 2; i++) {
            text.setTypeface(i == 0 ? strong : plain);
            text.setTextSize(sp(i == 0 ? 16 : 14));
            text.setColor(i == 0 ? TITLE : DETAIL);
            CharSequence s = TextUtils.ellipsize(offer[i], text, (getWidth() + wide) / 2 - ui.dp(62) - left, TextUtils.TruncateAt.END);
            c.drawText(s, 0, s.length(), left, mid + ui.dp(i == 0 ? -3 : 16), text);
        }
        c.restore();
    }

    private float sliderWide(float wide) {
        return wide - 2 * ui.dp(SIDE) - ui.dp(BUTTON + 20);
    }

    /** Where the bar should be. */
    private float at() {
        return held >= 0 ? held : Math.min(1, content.progress());
    }

    /** Not a layout, which would be asked for again in every frame. */
    private static void put(View v, float x, float y, float wide, float high) {
        v.setLeftTopRightBottom(0, 0, Math.max(0, Math.round(wide)), Math.round(high));
        v.setTranslationX(Math.round(x));
        v.setTranslationY(Math.round(y));
    }

    private static int black(float strength) {
        return Math.round(255 * strength) << 24;
    }

    /**
     * How much black the cover needs for the words to be easy to read on it: as much as its brightest parts there need
     * for a contrast of 4.5 to 1. A dark cover stays nearly as it is. `words` is the part of the card that has them.
     */
    private float darkness(float wide, float words) {
        Bitmap b = picture.copy(Bitmap.Config.ARGB_8888, false); // the pixels of some pictures cannot be read directly
        if (b == null) return 0.6f;
        float scale = Math.max(wide / b.getWidth(), (float) height / b.getHeight());
        float left = (b.getWidth() - wide / scale) / 2, up = (b.getHeight() - height / scale) / 2;
        int n = 48;
        float[] bright = new float[n * n];
        for (int i = 0; i < n * n; i++) {
            int x = (int) (left + wide / scale * (i % n + 0.5f) / n), y = (int) (up + words * height / scale * (i / n + 0.5f) / n);
            bright[i] = android.graphics.Color.luminance(b.getPixel(Math.min(b.getWidth() - 1, Math.max(0, x)), Math.min(b.getHeight() - 1, Math.max(0, y))));
        }
        java.util.Arrays.sort(bright);
        // Black over a colour makes it darker by the power of about 2.2. The most that the words allow is 0.14.
        double most = Math.pow(0.14 / Math.max(0.01, bright[n * n * 95 / 100]), 1 / 2.2);
        return (float) Math.max(0.25, Math.min(0.7, 1 - most));
    }

    private void cover(float dt) {
        Bitmap b = content.picture();
        if (b != picture) {
            picture = b;
            seen = 0;
            shade = null;
            if (b != null) b.setHasMipMap(true); // smooth when it is small
            art.setShader(b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            small.setShader(b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        }
        seen = Math.min(1, seen + dt * 4);
    }

    private void placeButtons(float wide, float y, float visible) {
        int n = 0;
        for (int i : icons) if (i != 0) n++;
        float gap = ui.dp(20), x = (getWidth() - n * ui.dp(BUTTON) - (n - 1) * gap) / 2;
        if (aside) x = (getWidth() + wide) / 2 - ui.dp(SIDE + BUTTON);
        for (int i = 0; i < 3; i++) {
            if (icons[i] == 0) continue;
            // On whole pixels, or Android cuts a sliver off the circle.
            buttons[i].setTranslationX(Math.round(x));
            buttons[i].setTranslationY(Math.round(y));
            buttons[i].setAlpha(visible);
            x += ui.dp(BUTTON) + gap;
        }
    }

    /** From the picture to the end of the words, but not over the time on the right. */
    private void placeLink(float wide, float y) {
        float x = (getWidth() - wide) / 2 + ui.dp(SIDE - 6), w = wide - 2 * ui.dp(SIDE) - valueWide;
        put(link, x, y - ui.dp(9), w, ui.dp(55));
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    private void contents(Canvas c, float wide, float[] notes, float dt) {
        float side = ui.dp(SIDE), mid = side + ui.dp(20), row = ui.dp(20), left = side + ui.dp(54), right = wide - side;
        boolean on = picture != null;
        if (on) {
            // The cover once more, whole and in its own colours.
            float size = ui.dp(46), up = row - size / 2, scale = size / Math.min(picture.getWidth(), picture.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate(side + (size - picture.getWidth() * scale) / 2, up + (size - picture.getHeight() * scale) / 2);
            small.getShader().setLocalMatrix(m);
            c.drawRoundRect(side, up, side + size, up + size, ui.dp(10), ui.dp(10), small);
            left = side + size + ui.dp(12);
            text.setShadowLayer(ui.dp(3), 0, 0, 0x99000000); // readable on a white cover as well
        } else {
            text.clearShadowLayer();
            paint.setColor(content.color());
            c.drawCircle(mid, row, row, paint);
            Drawable d = content.drawing() != null ? content.drawing() : getContext().getDrawable(content.icon()).mutate();
            d.setAlpha(255);
            int half = ui.dp(12);
            d.setTint(0xFF000000);
            d.setBounds(Math.round(mid) - half, Math.round(row) - half, Math.round(mid) + half, Math.round(row) + half);
            d.draw(c);
        }
        text.setTypeface(strong);
        text.setFontFeatureSettings("tnum");
        text.setTextSize(sp(content.valueSize()));
        text.setColor(TITLE);
        String value = held >= 0 ? content.valueAt(held) : content.value();
        float used = valueWide = text.measureText(value);
        c.drawText(value, right - used, row - (text.ascent() + text.descent()) / 2, text);
        text.setFontFeatureSettings(null);
        for (int i = 0; i < 2; i++) {
            text.setTypeface(i == 0 ? strong : plain);
            text.setTextSize(sp(i == 0 ? on ? 18 : 16 : 14));
            text.setColor(i == 0 ? TITLE : on ? DETAIL_ON : DETAIL);
            CharSequence s = TextUtils.ellipsize(i == 0 ? content.title() : content.second(), text, right - left - used - ui.dp(12), TextUtils.TruncateAt.END);
            c.drawText(s, 0, s.length(), left, row + ui.dp(i == 0 ? -3 : 16), text);
        }
        shows = shows < 0 || !content.seeks() ? at() : shows + (at() - shows) * (1 - (float) Math.exp((held >= 0 ? -34 : -14) * dt));
        if (bar && content.steps() > 1) steps(c, side + ui.dp(4), wide - side - ui.dp(4), ui.dp(60), content.steps());
        else if (bar) bar(c, side + ui.dp(4), wide - side - ui.dp(4), ui.dp(60), notes, dt);
        if (content.level() >= 0) {
            float r = ui.dp(BUTTON) / 2f, y = ui.dp(56), w = sliderWide(wide);
            paint.setColor(TRACK);
            c.drawRoundRect(side, y, side + w, y + 2 * r, r, r, paint);
            paint.setColor(content.color());
            c.drawRoundRect(side, y, side + Math.max(2 * r, w * content.level()), y + 2 * r, r, r, paint);
        }
        String[] foot = content.foot();
        for (int i = 0; foot != null && i < 2; i++) {
            if (foot[i] == null) continue;
            text.setTypeface(i == 0 ? strong : plain);
            text.setTextSize(sp(i == 0 ? 18 : 14));
            text.setColor(i == 0 ? TITLE : DETAIL);
            CharSequence s = TextUtils.ellipsize(foot[i], text, wide - 2 * side - ui.dp(BUTTON + 20), TextUtils.TruncateAt.END);
            c.drawText(s, 0, s.length(), side + ui.dp(1), ui.dp(i == 0 ? 105 : 125), text);
        }
    }

    /** One line for each step, and a dot where it is. */
    private void steps(Canvas c, float from, float to, float y, int n) {
        float thick = ui.dp(6), gap = ui.dp(13), one = (to - from - gap * (n - 1)) / n, at = Math.min(n - 0.001f, shows * n);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(thick);
        for (int i = 0; i < n; i++) {
            float x = from + i * (one + gap);
            paint.setColor(i < (int) at ? content.color() : TRACK);
            c.drawLine(x, y, x + one, y, paint);
            if (i != (int) at) continue;
            paint.setColor(content.color());
            c.drawLine(x, y, x + one * (at - i), y, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(TITLE);
        c.drawCircle(from + (int) at * (one + gap) + one * (at - (int) at), y, ui.dp(6.5f), paint);
    }

    /** Whether a wave is still lying down. */
    private boolean waves(float[] notes) {
        if (notes != null) for (float n : notes) if (n > 0) return true;
        return false;
    }

    /**
     * Every note has a place of its own on the bar, the lowest where the song is, and pushes the line up or down there as
     * strongly as it sounds; near the start of a song a few share a place. So the line has the shape of the sound, and
     * silence is straight. Under a finger it is straight as well, and thicker.
     */
    private void bar(Canvas c, float from, float to, float y, float[] notes, float dt) {
        thick += ((held >= 0 ? 1 : 0) - thick) * (1 - (float) Math.exp(-18 * dt));
        if (held < 0 && thick < 0.01f) thick = 0;

        float unit = ui.dp(1), line = ui.dp(6) * (1 + 0.7f * thick), at = from + (to - from) * shows, gap = ui.dp(4) + line;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(line);
        paint.setColor(picture != null ? TRACK_ON : TRACK);
        if (at + gap < to) c.drawLine(at + gap, y, to, y, paint);
        paint.setColor(content.color());
        wave.rewind();
        wave.moveTo(at, y);
        if (notes != null && thick < 1) {
            // The last place is where the line comes back to its middle.
            float wide = (at - from) / unit, x = at, high = y;
            int places = Math.min(notes.length, (int) (wide / ((WIDE + THIN) / 2)) - 1);
            float close = places < 1 ? 1 : wide / ((places + 1) * (WIDE + THIN) / 2);
            for (int i = 0; i < places; i++) {
                float next = x - (WIDE - (WIDE - THIN) * i / places) * close * unit, loud = 0;
                for (int n = i * notes.length / places; n < (i + 1) * notes.length / places; n++) loud += notes[n] * places / notes.length;
                float top = y + (i % 2 == 0 ? -1 : 1) * Math.min(1, 1.5f * loud) * HIGH * unit * (1 - thick), half = (x + next) / 2;
                wave.cubicTo(half, high, half, top, next, top);
                x = next;
                high = top;
            }
            wave.cubicTo((x + from) / 2, high, (x + from) / 2, y, from, y);
        }
        wave.lineTo(from, y);
        c.drawPath(wave, paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
