package dev.clipbridge;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import java.util.List;
import java.util.function.BooleanSupplier;

/** The building blocks of Pixel Settings on Android 17, with sizes measured from the real pages. */
final class Ui {
    static final int BLUE = 0xFFA1C9FF, ON_BLUE = 0xFF04409F, GREEN = 0xFF80DA88, ON_GREEN = 0xFF00522C, WHATSAPP = 0xFF25D366,
            ORANGE = 0xFFFFB683, ON_ORANGE = 0xFF753403,
            PURPLE = 0xFFD9BAFD, ON_PURPLE = 0xFF5629A4,
            CYAN = 0xFF67D4FF, ON_CYAN = 0xFF004D68;
    private static final float OUTER = 20, INNER = 4, DISABLED = 0.38f;
    /** Android's own “emphasized” curve, and one with a slight overshoot. Durations follow the phone's animation setting. */
    static final Interpolator EASE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1), SPRING = new PathInterpolator(0.3f, 1.35f, 0.4f, 1);

    private final Context context;
    private final float density;

    Ui(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    int color(int id) {
        return context.getColor(id);
    }

    TextView text(CharSequence s, float sp, String font, int color) {
        return style(new TextView(context), s, sp, font, color);
    }

    private TextView style(TextView t, CharSequence s, float sp, String font, int color) {
        t.setText(s);
        t.setTextSize(sp);
        t.setTypeface(Typeface.create(font, Typeface.NORMAL));
        t.setTextColor(color(color));
        return t;
    }

    TextView title(String s) {
        TextView t = text(s, 22, "variable-title-large-emphasized", R.color.title);
        t.setAccessibilityHeading(true);
        return t;
    }

    TextView body(String s) {
        return text(s, 16, "variable-body-large", R.color.title);
    }

    ImageView icon(int drawable, int color) {
        ImageView v = new ImageView(context);
        v.setImageResource(drawable);
        v.setImageTintList(ColorStateList.valueOf(color));
        v.setScaleType(ImageView.ScaleType.CENTER);
        return v;
    }

    ImageView circleIcon(int drawable, int circle, int color) {
        ImageView v = icon(drawable, color);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(circle);
        v.setBackground(g);
        return v;
    }

    ImageView backButton(View.OnClickListener action) {
        ImageView v = circleIcon(R.drawable.ic_back, color(R.color.round_button), color(R.color.summary));
        v.setBackground(pressable(v.getBackground(), v.getBackground().getConstantState().newDrawable(), R.color.title));
        v.setContentDescription("Back");
        v.setOnClickListener(action);
        return v;
    }

    /** A pill as wide as its text, like “Create your own mode”. Its corners tighten while pressed. */
    TextView button(String s, boolean filled, View.OnClickListener action) {
        int foreground = filled ? R.color.on_primary : R.color.on_secondary_container;
        GradientDrawable back = shape(color(filled ? R.color.primary : R.color.secondary_container), 28, 28), mask = shape(-1, 28, 28);
        TextView b = new TextView(context) {
            private final Morph morph = new Morph(t -> {
                float pill = getHeight() / 2f, r = pill + (dp(14) - pill) * t;
                back.setCornerRadius(r);
                mask.setCornerRadius(r);
            });

            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                morph.apply();
            }

            @Override protected void drawableStateChanged() {
                super.drawableStateChanged();
                if (morph != null) morph.set(isPressed());
            }
        };
        style(b, s, 16, "variable-title-medium", foreground);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(56));
        b.setPadding(dp(28), dp(12), dp(28), dp(12));
        b.setBackground(pressable(back, mask, foreground));
        b.setOnClickListener(action);
        b.setAccessibilityDelegate(role(android.widget.Button.class, false, () -> false));
        return b;
    }

    /** Runs from 0 to 1 while something is pressed and back afterwards. */
    private static final class Morph {
        interface Step {
            void at(float t);
        }

        private final Step step;
        private ValueAnimator running;
        private boolean on;
        private float t;

        Morph(Step step) {
            this.step = step;
        }

        void apply() {
            step.at(t);
        }

        void set(boolean pressed) {
            if (pressed == on) return;
            on = pressed;
            if (running != null) running.cancel();
            running = ValueAnimator.ofFloat(t, pressed ? 1 : 0);
            running.setDuration(pressed ? 120 : 350);
            running.setInterpolator(EASE);
            running.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                step.at(t);
            });
            running.start();
        }
    }

    // ---- Rows. A group of rows is one card: large corners outside, small ones between rows.

    static final class Row {
        final int icon, circle, tint;
        final String title, summary;
        View.OnClickListener action;
        /** Null for a row without a switch. */
        Boolean checked;
        boolean enabled = true;

        Row(int icon, int circle, int tint, String title, String summary) {
            this.icon = icon;
            this.circle = circle;
            this.tint = tint;
            this.title = title;
            this.summary = summary;
        }

        Row onClick(View.OnClickListener a) {
            action = a;
            return this;
        }

        Row toggle(boolean on) {
            checked = on;
            return this;
        }

        Row enabled(boolean e) {
            enabled = e;
            return this;
        }
    }

    LinearLayout group(List<Row> rows, List<RowView> views) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < rows.size(); i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) p.topMargin = dp(2);
            RowView v = new RowView(rows.get(i), i == 0 ? OUTER : INNER, i == rows.size() - 1 ? OUTER : INNER);
            views.add(v);
            group.addView(v, p);
        }
        return group;
    }

    final class RowView extends LinearLayout {
        private final GradientDrawable card, mask;
        private final Morph morph;
        private final ImageView icon;
        private final LinearLayout words;
        private final TextView title, summary;
        private Toggle toggle;
        private Row row;

        RowView(Row r, float top, float bottom) {
            super(Ui.this.context);
            card = shape(color(R.color.card), top, bottom);
            mask = shape(-1, top, bottom);
            morph = new Morph(t -> {
                float a = dp(top + (OUTER - top) * t), b = dp(bottom + (OUTER - bottom) * t);
                float[] radii = {a, a, a, a, b, b, b, b};
                card.setCornerRadii(radii);
                mask.setCornerRadii(radii);
            });
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(72));
            setPaddingRelative(dp(16), dp(16), dp(16), dp(16));
            icon = new ImageView(Ui.this.context);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            LayoutParams p = new LayoutParams(dp(40), dp(40));
            p.setMarginEnd(dp(12));
            addView(icon, p);
            words = new LinearLayout(Ui.this.context);
            words.setOrientation(VERTICAL);
            title = text("", 16, "variable-title-medium", R.color.title);
            summary = text("", 14, "variable-body-medium", R.color.summary);
            summary.setPadding(0, dp(1), 0, 0);
            words.addView(title);
            words.addView(summary);
            addView(words, new LayoutParams(0, -2, 1));
            if (r.checked != null) {
                toggle = new Toggle(r.checked);
                p = new LayoutParams(dp(52), dp(32));
                p.setMarginStart(dp(16));
                addView(toggle, p);
            }
            setAccessibilityDelegate(role(r.checked != null ? Switch.class : null, r.checked != null, () -> row != null && Boolean.TRUE.equals(row.checked)));
            bind(r, false);
        }

        /** Shows new contents; when animated, only what changed moves or fades. */
        void bind(Row r, boolean animate) {
            Row old = row;
            row = r;
            Runnable setIcon = () -> {
                icon.setImageResource(r.icon);
                icon.setImageTintList(ColorStateList.valueOf(r.tint));
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(r.circle);
                icon.setBackground(g);
            };
            if (old == null || !animate) setIcon.run();
            else if (old.icon != r.icon || old.circle != r.circle || old.tint != r.tint) {
                icon.animate().scaleX(0.7f).scaleY(0.7f).alpha(0).setDuration(100).setInterpolator(EASE).withEndAction(() -> {
                    setIcon.run();
                    icon.animate().scaleX(1).scaleY(1).alpha(row.enabled ? 1 : DISABLED).setDuration(300).setInterpolator(SPRING);
                });
            }
            swap(title, r.title, animate);
            swap(summary, r.summary, animate);
            if (toggle != null && r.checked != null) toggle.set(r.checked, animate);
            float alpha = r.enabled ? 1 : DISABLED;
            for (View v : new View[] {icon, words, toggle}) {
                if (v == null) continue;
                if (!animate) v.setAlpha(alpha);
                else if (old.enabled != r.enabled) v.animate().alpha(alpha).setDuration(250).setInterpolator(EASE);
            }
            setEnabled(r.enabled);
            boolean active = r.action != null && r.enabled;
            if (old == null || active != (old.action != null && old.enabled)) setBackground(active ? pressable(card, mask, R.color.title) : card);
            setOnClickListener(active ? r.action : null);
            setClickable(active);
            setFocusable(true); // read as one item
        }

        private void swap(TextView t, String s, boolean animate) {
            if (s != null && s.contentEquals(t.getText()) && t.getVisibility() == VISIBLE) return;
            t.setText(s);
            t.setVisibility(s == null ? GONE : VISIBLE);
            if (!animate || s == null) return;
            t.setAlpha(0);
            t.animate().alpha(1).setDuration(300).setInterpolator(EASE);
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            if (morph != null) morph.set(isPressed() && row != null && row.action != null);
        }
    }

    /** A card with free content. */
    LinearLayout card() {
        LinearLayout c = new LinearLayout(context);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(24), dp(20), dp(24));
        c.setBackground(shape(color(R.color.card), 28, 28));
        return c;
    }

    private GradientDrawable shape(int color, float top, float bottom) {
        GradientDrawable g = new GradientDrawable();
        float t = dp(top), b = dp(bottom);
        g.setColor(color);
        g.setCornerRadii(new float[] {t, t, t, t, b, b, b, b});
        return g;
    }

    private Drawable pressable(Drawable content, Drawable mask, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(color(rippleColor) & 0xFFFFFF | 0x1F000000), content, mask);
    }

    private static View.AccessibilityDelegate role(Class<?> widget, boolean checkable, BooleanSupplier checked) {
        return new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (widget != null) info.setClassName(widget.getName());
                info.setCheckable(checkable);
                info.setChecked(checked.getAsBoolean());
            }
        };
    }

    /** The Settings switch: a check mark when on, a cross when off. The row around it takes the taps. */
    private final class Toggle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ArgbEvaluator blend = new ArgbEvaluator();
        private final Drawable check = Ui.this.context.getDrawable(R.drawable.ic_check).mutate(), cross = Ui.this.context.getDrawable(R.drawable.ic_close).mutate();
        private ValueAnimator running;
        private boolean on;
        private float position;

        Toggle(boolean on) {
            super(Ui.this.context);
            this.on = on;
            position = on ? 1 : 0;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void set(boolean now, boolean animate) {
            if (now == on) return;
            on = now;
            if (running != null) running.cancel();
            if (!animate) {
                position = on ? 1 : 0;
                invalidate();
                return;
            }
            running = ValueAnimator.ofFloat(position, on ? 1 : 0);
            running.setDuration(400);
            running.setInterpolator(SPRING);
            running.addUpdateListener(v -> {
                position = (float) v.getAnimatedValue();
                invalidate();
            });
            running.start();
        }

        private int between(int off, int on, float t) {
            return (int) blend.evaluate(t, color(off), color(on));
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), line = dp(2), t = Math.max(0, Math.min(1, position));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(between(R.color.round_button, R.color.primary, t));
            c.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(line);
            paint.setColor(between(R.color.outline, R.color.primary, t));
            c.drawRoundRect(line / 2, line / 2, w - line / 2, h - line / 2, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.FILL);
            float shift = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 1 - position : position;
            float room = h / 2 - dp(12) - dp(1); // a small overshoot stays inside the track
            float x = Math.max(h / 2 - room, Math.min(w - h / 2 + room, h / 2 + shift * (w - h))), y = h / 2;
            paint.setColor(between(R.color.outline, R.color.on_primary, t));
            c.drawCircle(x, y, dp(12), paint);
            icon(c, cross, x, y, 1 - 2 * t, R.color.round_button);
            icon(c, check, x, y, 2 * t - 1, R.color.primary);
        }

        private void icon(Canvas c, Drawable d, float x, float y, float strength, int tint) {
            if (strength <= 0) return;
            int half = dp(8);
            d.setTint(color(tint));
            d.setAlpha(Math.round(255 * strength));
            d.setBounds(Math.round(x) - half, Math.round(y) - half, Math.round(x) + half, Math.round(y) + half);
            d.draw(c);
        }
    }
}
