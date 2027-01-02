package dev.relayapp;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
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
    static final int BLUE = 0xFFA1C9FF, ON_BLUE = 0xFF04409F, GREEN = 0xFF80DA88, ON_GREEN = 0xFF00522C,
            ORANGE = 0xFFFFB683, ON_ORANGE = 0xFF753403,
            PURPLE = 0xFFD9BAFD, ON_PURPLE = 0xFF5629A4;
    private static final float OUTER = 20, INNER = 4, TILE = 24, DISABLED = 0.38f;
    /** Android's own “emphasized” curve, and one with a slight overshoot. Durations follow the phone's animation setting. */
    static final Interpolator EASE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1), SPRING = new PathInterpolator(0.3f, 1.35f, 0.4f, 1);

    /** The round pictures' colours, like in Pixel Settings. Everything else has the wallpaper's, which change with it. */
    enum Hue {
        BLUE(0xFFA1C9FF, 0xFF04409F), GREEN(0xFF80DA88, 0xFF00522C), ORANGE(0xFFFFB683, 0xFF753403), CYAN(0xFF67D4FF, 0xFF004D68),
        VIOLET(0xFFC3C0FF, 0xFF3A2F9E), YELLOW(0xFFF5D060, 0xFF5A4300);

        final int bright, on;

        Hue(int bright, int on) {
            this.bright = bright;
            this.on = on;
        }
    }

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

    /** Something to type into, on the colour of a card. */
    android.widget.EditText field(String s, String hint, int type) {
        android.widget.EditText t = new android.widget.EditText(context);
        t.setInputType(type);
        style(t, s, 18, "variable-body-large", R.color.title);
        t.setHint(hint);
        t.setHintTextColor(color(R.color.outline));
        t.setBackground(shape(color(R.color.card), OUTER, OUTER));
        t.setMinHeight(dp(64));
        t.setPadding(dp(20), dp(16), dp(20), dp(16));
        t.setSelection(t.length());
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

    /** A round button that does it again and again while it is held. */
    ImageView roundButton(int drawable, String says, Runnable action) {
        ImageView v = circleIcon(drawable, color(R.color.secondary_container), color(R.color.on_secondary_container));
        v.setBackground(pressable(v.getBackground(), v.getBackground().getConstantState().newDrawable(), R.color.on_secondary_container));
        v.setContentDescription(says);
        v.setAccessibilityDelegate(role(android.widget.Button.class, false, () -> false));
        v.setOnClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        v.setOnLongClickListener(x -> {
            x.post(new Runnable() {
                @Override public void run() {
                    if (!x.isPressed() || !x.isAttachedToWindow()) return;
                    x.performHapticFeedback(android.os.Build.VERSION.SDK_INT < 34 ? HapticFeedbackConstants.CLOCK_TICK : HapticFeedbackConstants.SEGMENT_FREQUENT_TICK);
                    action.run();
                    x.postDelayed(this, 60);
                }
            });
            return true;
        });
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

        Row(int icon, Hue hue, String title, String summary) {
            this(icon, hue.bright, hue.on, title, summary);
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

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            if (morph != null) morph.set(isPressed() && row != null && row.action != null);
        }
    }

    // ---- Tiles of the first page. Each has its picture at the top, its words at the bottom and its switch, if any, at the top right.

    static final class Tile {
        final int icon;
        /** Of the round picture; null for a plain one. */
        final Hue hue;
        final String title, summary;
        View.OnClickListener action, flip;
        /** Null for a tile without a switch. */
        Boolean checked;
        /** Filled with the wallpaper's colour. */
        boolean strong;

        Tile(int icon, Hue hue, String title, String summary) {
            this.icon = icon;
            this.hue = hue;
            this.title = title;
            this.summary = summary;
        }

        Tile onClick(View.OnClickListener a) {
            action = a;
            return this;
        }

        /** With `flip` the switch has taps of its own; without, the whole tile is the switch. */
        Tile toggle(boolean on, View.OnClickListener flip) {
            checked = on;
            this.flip = flip;
            return this;
        }

        Tile strong(boolean s) {
            strong = s;
            return this;
        }
    }

    enum Shape {WIDE, SMALL, PLAIN, VOID}

    final class TileView extends android.widget.FrameLayout {
        private final GradientDrawable card = shape(0, TILE, TILE), mask = shape(-1, TILE, TILE);
        private final Morph morph = new Morph(t -> {
            float r = dp(TILE + (14 - TILE) * t);
            card.setCornerRadius(r);
            mask.setCornerRadius(r);
        });
        private final ImageView icon;
        private final TextView title, summary;
        private final Hole hole;
        private final Toggle toggle;
        private ValueAnimator filling;
        private float filled;
        private Tile tile;

        TileView(Tile t, Shape shape) {
            super(Ui.this.context);
            boolean beside = shape == Shape.WIDE || shape == Shape.SMALL;
            int high = dp(shape == Shape.WIDE ? 112 : shape == Shape.SMALL ? 64 : shape == Shape.VOID ? 240 : 116);
            LinearLayout content = new LinearLayout(Ui.this.context);
            content.setOrientation(beside ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            if (beside) content.setGravity(Gravity.CENTER_VERTICAL);
            int side = dp(shape == Shape.WIDE ? 24 : 16), above = dp(shape == Shape.SMALL ? 12 : 16);
            content.setPaddingRelative(side, above, dp(16), above);
            content.setMinimumHeight(high);
            setMinimumHeight(high);

            hole = shape == Shape.VOID ? new Hole(Boolean.TRUE.equals(t.checked)) : null;
            if (hole != null) addView(hole, new LayoutParams(-1, -1)); // behind everything
            icon = new ImageView(Ui.this.context);
            icon.setScaleType(shape == Shape.WIDE ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER);
            if (shape == Shape.WIDE) icon.setPadding(dp(14), dp(14), dp(14), dp(14));
            int size = dp(shape == Shape.WIDE ? 64 : shape == Shape.SMALL ? 24 : 40);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(size, size);
            if (beside) p.setMarginEnd(dp(shape == Shape.WIDE ? 20 : 12));
            content.addView(icon, p);
            if (hole != null) {
                icon.setVisibility(GONE); // the hole is its picture
                content.addView(new View(Ui.this.context), new LinearLayout.LayoutParams(1, dp(160), 1));
            } else if (!beside) content.addView(new View(Ui.this.context), new LinearLayout.LayoutParams(1, dp(12), 1));

            LinearLayout words = new LinearLayout(Ui.this.context);
            words.setOrientation(LinearLayout.VERTICAL);
            boolean large = shape == Shape.WIDE || shape == Shape.VOID;
            title = text("", large ? 20 : 16, large ? "variable-title-large-emphasized" : "variable-title-medium", R.color.title);
            summary = text("", 14, "variable-body-medium", R.color.summary);
            summary.setPadding(0, dp(1), 0, 0);
            words.addView(title);
            words.addView(summary);
            content.addView(words, beside ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2));
            addView(content, new LayoutParams(-1, -1));

            toggle = t.checked == null ? null : new Toggle(t.checked);
            if (toggle != null) {
                android.widget.FrameLayout around = new android.widget.FrameLayout(Ui.this.context); // room for the finger
                around.addView(toggle, new LayoutParams(dp(52), dp(32), Gravity.CENTER));
                addView(around, new LayoutParams(dp(84), dp(72), (shape == Shape.WIDE ? Gravity.CENTER_VERTICAL : Gravity.TOP) | Gravity.END));
                if (shape == Shape.WIDE) words.setPaddingRelative(0, 0, dp(64), 0);
                if (t.flip != null) {
                    around.setOnClickListener(v -> tile.flip.onClick(v));
                    around.setContentDescription(t.title);
                    around.setAccessibilityDelegate(role(Switch.class, true, () -> Boolean.TRUE.equals(tile.checked)));
                }
            }
            if (t.checked != null && t.flip == null)
                setAccessibilityDelegate(role(Switch.class, true, () -> Boolean.TRUE.equals(tile.checked)));
            setBackground(t.action == null ? card : pressable(card, mask, R.color.title));
            if (t.action != null) setOnClickListener(v -> tile.action.onClick(v));
            setFocusable(true);
            bind(t, false);
        }

        /** Shows new contents; when animated, only what changed moves or fades. */
        void bind(Tile t, boolean animate) {
            Tile old = tile;
            tile = t;
            if (old == null || old.icon != t.icon) icon.setImageResource(t.icon);
            swap(title, t.title, animate);
            swap(summary, t.summary, animate);
            if (toggle != null) toggle.set(t.checked, animate);
            if (hole != null) hole.set(t.checked, animate);
            float to = t.strong ? 1 : 0;
            if (filling != null) filling.cancel();
            if (!animate || filled == to) {
                fill(to);
                return;
            }
            filling = ValueAnimator.ofFloat(filled, to);
            filling.setDuration(400);
            filling.setInterpolator(EASE);
            filling.addUpdateListener(a -> fill((float) a.getAnimatedValue()));
            filling.start();
        }

        private void fill(float t) {
            filled = t;
            card.setColor(hole != null ? 0xFF000000 : mix(color(R.color.card), color(R.color.primary), t));
            title.setTextColor(mix(color(R.color.title), color(R.color.on_primary), t));
            summary.setTextColor(mix(color(R.color.summary), color(R.color.on_primary), t));
            Hue h = tile.hue;
            if (h == null) {
                icon.setImageTintList(ColorStateList.valueOf(color(R.color.primary)));
                return;
            }
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(mix(h.bright, color(R.color.on_primary), t));
            icon.setBackground(circle);
            icon.setImageTintList(ColorStateList.valueOf(mix(h.on, color(R.color.primary), t)));
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            if (morph != null) morph.set(isPressed() && tile != null && tile.action != null);
        }

        @Override public void dispatchSetPressed(boolean pressed) {} // the switch isn't pressed with the tile
    }

    private static int mix(int from, int to, float t) {
        return (int) new ArgbEvaluator().evaluate(t, from, to);
    }

    private static void swap(TextView t, String s, boolean animate) {
        if (s != null && s.contentEquals(t.getText()) && t.getVisibility() == View.VISIBLE) return;
        t.setText(s);
        t.setVisibility(s == null ? View.GONE : View.VISIBLE);
        if (!animate || s == null) return;
        t.setAlpha(0);
        t.animate().alpha(1).setDuration(300).setInterpolator(EASE);
    }

    /** With the dark theme's colours, for what is black in both themes. */
    Ui dark() {
        Configuration c = new Configuration(context.getResources().getConfiguration());
        c.uiMode = c.uiMode & ~Configuration.UI_MODE_NIGHT_MASK | Configuration.UI_MODE_NIGHT_YES;
        return new Ui(context.createConfigurationContext(c));
    }

    /**
     * Hungry Void: the ring in waves, and thin rings that are drawn into it one after the other. It swells a little with each.
     * Switched off, or without animations on the phone, it stands still.
     */
    private final class Hole extends View {
        private static final int RINGS = 3;
        private static final float FALL = 7; // seconds from the edge to the ring
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private final int light = color(R.color.primary), off = 0xFF5E606A;
        private ValueAnimator running;
        private float on, time;
        private long last;

        Hole(boolean on) {
            super(Ui.this.context);
            this.on = on ? 1 : 0;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(boolean now, boolean animate) {
            float to = now ? 1 : 0;
            if (running != null) running.cancel();
            if (!animate || on == to) {
                on = to;
                invalidate();
                return;
            }
            running = ValueAnimator.ofFloat(on, to);
            running.setDuration(700);
            running.setInterpolator(EASE);
            running.addUpdateListener(a -> {
                on = (float) a.getAnimatedValue();
                invalidate();
            });
            running.start();
        }

        /** As high as the tile's words make it. */
        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(getDefaultSize(0, w), MeasureSpec.getMode(h) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(h) : 0);
        }

        @Override protected void onDraw(Canvas c) {
            boolean moves = on > 0 && ValueAnimator.areAnimatorsEnabled();
            long now = android.os.SystemClock.uptimeMillis();
            if (moves) time += Math.min(0.05f, (now - last) / 1000f);
            last = now;

            float x = getWidth() / 2f, y = dp(100), r = dp(48), far = Math.min(x, dp(100)) - dp(4), full = 0;
            for (int i = 0; i < RINGS && on > 0; i++) {
                float t = (time / FALL + (i + 0.4f) / RINGS) % 1, in = t * t; // faster and faster
                full = Math.max(full, Math.max(0, 1 - (1 - t) * 12)); // about to be swallowed
                full = Math.max(full, Math.max(0, 1 - t * 9));
                ring(c, x, y, far + (r - far) * in, dp(1) + dp(2) * in, 0.02f + 0.05f * in, i * 2 + time * 0.3f, light, on * Math.min(1, t * 3) * (0.16f + 0.5f * in));
            }
            float swell = full * full * on;
            ring(c, x, y, r + dp(2) * swell, dp(2) + dp(4) * on + dp(2) * swell, 0.075f * on, time * 0.5f, mix(off, light, on), 1);
            if (moves) postInvalidateDelayed(16);
        }

        private void ring(Canvas c, float x, float y, float r, float line, float waves, float turned, int color, float alpha) {
            path.rewind();
            for (int i = 0; i < 180; i++) {
                double a = i * Math.PI / 90;
                float at = r * (1 + waves * (float) (0.62 * Math.sin(9 * a + turned * 2) + 0.38 * Math.sin(7 * a - turned * 3)));
                float px = x + at * (float) Math.sin(a), py = y - at * (float) Math.cos(a);
                if (i == 0) path.moveTo(px, py);
                else path.lineTo(px, py);
            }
            path.close();
            paint.setStrokeWidth(line);
            paint.setColor(color);
            paint.setAlpha(Math.round(255 * Math.max(0, Math.min(1, alpha))));
            c.drawPath(path, paint);
        }
    }

    /** Tiles next to each other, equally high; below each other when the text is very large. */
    LinearLayout beside(View... tiles) {
        LinearLayout row = new LinearLayout(context);
        boolean large = context.getResources().getConfiguration().fontScale > 1.3f;
        row.setOrientation(large ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (int i = 0; i < tiles.length; i++) {
            LinearLayout.LayoutParams p = large ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0 && large) p.topMargin = dp(8);
            else if (i > 0) p.setMarginStart(dp(8));
            row.addView(tiles[i], p);
        }
        return row;
    }

    LinearLayout below(View... tiles) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < tiles.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2, 1);
            if (i > 0) p.topMargin = dp(8);
            column.addView(tiles[i], p);
        }
        return column;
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
        private final int track = color(R.color.primary), knob = color(R.color.on_primary);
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
            return (int) blend.evaluate(t, color(off), on);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), line = dp(2), t = Math.max(0, Math.min(1, position));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(between(R.color.round_button, track, t));
            c.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(line);
            paint.setColor(between(R.color.outline, track, t));
            c.drawRoundRect(line / 2, line / 2, w - line / 2, h - line / 2, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.FILL);
            float shift = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 1 - position : position;
            float room = h / 2 - dp(12) - dp(1); // a small overshoot stays inside the track
            float x = Math.max(h / 2 - room, Math.min(w - h / 2 + room, h / 2 + shift * (w - h))), y = h / 2;
            paint.setColor(between(R.color.outline, knob, t));
            c.drawCircle(x, y, dp(12), paint);
            icon(c, cross, x, y, 1 - 2 * t, color(R.color.round_button));
            icon(c, check, x, y, 2 * t - 1, track);
        }

        private void icon(Canvas c, Drawable d, float x, float y, float strength, int tint) {
            if (strength <= 0) return;
            int half = dp(8);
            d.setTint(tint);
            d.setAlpha(Math.round(255 * strength));
            d.setBounds(Math.round(x) - half, Math.round(y) - half, Math.round(x) + half, Math.round(y) + half);
            d.draw(c);
        }
    }
}
