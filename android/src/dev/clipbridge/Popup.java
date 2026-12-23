package dev.clipbridge;

import android.accessibilityservice.AccessibilityService;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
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
import android.view.View;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import java.util.Locale;

/**
 * The card for a file on its way. It drops out of the top of the screen as a small pill around the camera and opens into a
 * wide one, at least as round as the screen's own corners. Only `progress` may be called from other threads. An accessibility
 * service may draw this without any further permission.
 */
final class Popup {
    /** Room at the round ends, in dp. */
    private static final int SIDE = 26;
    private static final int CARD = 0xFF17181C, EDGE = 0x24FFFFFF, TITLE = 0xFFF2F2F7, DETAIL = 0xFFB4B6C0, TRACK = 0xFF35373F;
    /** A soft spring that goes about 2% too far. */
    private static final Interpolator OPEN = t -> t >= 1 ? 1 : (float) (1 - Math.exp(-7.2 * t) * (Math.cos(5.8 * t) + 7.2 / 5.8 * Math.sin(5.8 * t)));

    private final AccessibilityService service;
    private final WindowManager windows;
    private final Ui ui;
    private Card card;

    Popup(AccessibilityService service) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        ui = new Ui(service);
    }

    /** Shows a file that starts moving; `key` stands for it in the other calls. */
    void start(Object key, String name, String where, long size) {
        Card c = show();
        c.begin(key, name, where, size);
    }

    void progress(Object key, long bytes) {
        Card c = card;
        if (c != null && c.key == key) c.moved = bytes;
    }

    void finish(Object key, String detail) {
        if (card != null && card.key == key) card.finish(detail);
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

    private final class Card extends View {
        volatile Object key;
        volatile long moved;
        boolean closing;
        private State state = State.MOVING;
        private String name = "", detail = "", where = "";
        private long size;
        private float open, shown, done;
        private long lastFrame;
        private int margin, corner, top, height;
        private float downY;
        private StaticLayout message;
        private ValueAnimator opening, finishing;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface strong = Typeface.create("variable-title-medium", Typeface.NORMAL), plain = Typeface.create("variable-body-medium", Typeface.NORMAL);
        private final Drawable mac = icon(R.drawable.ic_mac), check = icon(R.drawable.ic_check), info = icon(R.drawable.ic_info);
        private final Runnable leave = this::leave;

        Card(Context c) {
            super(c);
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        }

        private Drawable icon(int id) {
            return service.getDrawable(id).mutate();
        }

        // ---- Place on the screen

        WindowManager.LayoutParams place() {
            measureScreen();
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, margin + height + ui.dp(8),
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

        /** The ends are half circles, never less round than the screen's corners. The contents start below the camera. */
        private void measureScreen() {
            Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            margin = ui.dp(8);
            RoundedCorner c = d.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
            DisplayCutout cut = d.getCutout();
            Rect camera = cut == null ? new Rect() : cut.getBoundingRectTop();
            top = Math.max(ui.dp(18), camera.isEmpty() ? 0 : cut.getSafeInsetTop() - margin);
            height = top + ui.dp(40 + 14 + 6 + 22);
            corner = Math.max(height / 2, c == null ? 0 : c.getRadius() - margin);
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

        /** A swipe up hides the card; the file carries on. */
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) downY = e.getY();
            else if (downY - e.getY() > ui.dp(20)) leave();
            return true;
        }

        // ---- What it shows

        void begin(Object key, String name, String where, long size) {
            moved = 0;
            this.key = key;
            this.name = name;
            this.size = size;
            detail = this.where = where;
            shown = done = 0;
            restart(State.MOVING);
            setContentDescription(name + ", " + size(size) + ". " + where);
        }

        void finish(String detail) {
            this.detail = detail;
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
            message = StaticLayout.Builder.obtain(s, 0, s.length(), new TextPaint(text), Math.round(cardWidth()) - ui.dp(SIDE + 40 + 14 + SIDE))
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build();
            setContentDescription(s);
            postDelayed(leave, 4000);
        }

        private void restart(State s) {
            state = s;
            removeCallbacks(leave);
            if (finishing != null) finishing.cancel();
            invalidate();
        }

        /** The bar has filled: the check mark appears, and shortly after that the card leaves. */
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
            postDelayed(leave, 1700);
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
            if (finishing != null) finishing.cancel();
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
            float pillW = ui.dp(96), pillH = ui.dp(34), wide = cardWidth();
            float w = pillW + (wide - pillW) * open, h = pillH + (height - pillH) * open, y = -pillH - ui.dp(4) + (margin + pillH + ui.dp(4)) * Math.min(1, open * 1.6f);
            float x = (getWidth() - w) / 2, r = Math.min(h / 2, pillH / 2 + (corner - pillH / 2) * Math.min(1, open));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(CARD);
            c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(EDGE);
            c.drawRoundRect(x, y, x + w, y + h, r, r, paint);
            paint.setStyle(Paint.Style.FILL);
            float visible = Math.max(0, Math.min(1, (open - 0.55f) / 0.35f));
            if (visible == 0) return;
            c.saveLayerAlpha(x, y, x + w, y + h, Math.round(255 * visible));
            c.translate((getWidth() - wide) / 2, y + top);
            contents(c, wide);
            c.restore();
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
            // The right-hand column: how far, and how much of the file.
            text.setTypeface(strong);
            text.setTextSize(sp(16));
            text.setColor(TITLE);
            text.setFontFeatureSettings("tnum");
            String percent = (int) (shown * 100) + "%";
            float used = text.measureText("100%"), gap = ui.dp(12);
            text.setAlpha(Math.round(255 * (1 - d)));
            c.drawText(percent, right - text.measureText(percent), row - ui.dp(3), text);
            text.setAlpha(255);
            text.setFontFeatureSettings(null);
            CharSequence title = TextUtils.ellipsize(name, text, right - left - (used + gap) * (1 - d), TextUtils.TruncateAt.MIDDLE);
            c.drawText(title, 0, title.length(), left, row - ui.dp(3), text);
            text.setTypeface(plain);
            text.setTextSize(sp(14));
            text.setColor(DETAIL);
            text.setFontFeatureSettings("tnum");
            String amount = state == State.DONE ? "" : sizes((double) shown * size, size);
            float amountWidth = text.measureText(amount);
            c.drawText(amount, right - amountWidth, row + ui.dp(16), text);
            String second = state == State.DONE ? size(size) + " · " + detail : where;
            CharSequence line = TextUtils.ellipsize(second, text, right - left - (amountWidth > 0 ? amountWidth + gap : 0), TextUtils.TruncateAt.END);
            c.drawText(line, 0, line.length(), left, row + ui.dp(16), text);
            text.setFontFeatureSettings(null);
            bar(c, side + ui.dp(4), right - ui.dp(4), ui.dp(54), ui.dp(6), d);
        }

        /** Android's own style: the filled part and the rest are two rounded pieces with a gap. */
        private void bar(Canvas c, float from, float to, float y, float thick, float d) {
            float r = thick / 2, at = from + thick + (to - from - thick) * shown, gap = ui.dp(4);
            if (at + gap + thick < to) {
                paint.setColor(TRACK);
                c.drawRoundRect(at + gap, y, to, y + thick, r, r, paint);
            }
            paint.setColor(blend(Ui.BLUE, Ui.GREEN, d));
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
