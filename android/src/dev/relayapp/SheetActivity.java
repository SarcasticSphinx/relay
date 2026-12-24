package dev.relayapp;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

/** A sheet that slides up over the app below. `ui` has to be there before `build`. */
abstract class SheetActivity extends Activity {
    Ui ui;
    LinearLayout sheet, page;
    boolean leaving;
    private FrameLayout root;

    /** Before it slides away. */
    void onLeave() {}

    final void build() {
        getWindow().setDecorFitsSystemWindows(false);
        // Android no longer calls onBackPressed in apps made for its newest version.
        if (Edition.play(this) && !Old.TWELVE) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leave);
        root = new FrameLayout(this);
        root.setBackground(new ColorDrawable(Color.BLACK));
        root.getBackground().setAlpha(0);
        root.setOnClickListener(v -> leave());
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true); // a tap here doesn't close it
        GradientDrawable back = new GradientDrawable();
        float r = ui.dp(28);
        back.setColor(ui.color(R.color.page));
        back.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(back);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        sheet.addView(page, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.width = Math.min(getResources().getDisplayMetrics().widthPixels, ui.dp(560));
        root.addView(sheet, p);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            sheet.setPadding(ui.dp(16), ui.dp(24), ui.dp(16), ui.dp(20) + bars.bottom);
            p.topMargin = bars.top + ui.dp(40);
            sheet.setLayoutParams(p);
            return insets;
        });
        setContentView(root);
        sheet.setVisibility(View.INVISIBLE);
        sheet.post(() -> {
            sheet.setVisibility(View.VISIBLE);
            sheet.setTranslationY(sheet.getHeight());
            sheet.animate().translationY(0).setDuration(450).setInterpolator(Ui.EASE);
            dim(0, 110, 300);
        });
    }

    private void dim(int from, int to, long ms) {
        ValueAnimator a = ValueAnimator.ofInt(from, to);
        a.setDuration(ms);
        a.addUpdateListener(v -> root.getBackground().setAlpha((int) v.getAnimatedValue()));
        a.start();
    }

    /** Slides away and closes. */
    final void leave() {
        if (leaving) return;
        leaving = true;
        onLeave();
        if (root == null) {
            finish();
            return;
        }
        dim(root.getBackground().getAlpha(), 0, 200);
        sheet.animate().translationY(sheet.getHeight()).setDuration(220).setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(this::finish);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (root == null) super.onBackPressed();
        else leave();
    }

    /** An empty page with a title. */
    void start(String title) {
        page.removeAllViews();
        TextView t = ui.title(title);
        t.setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(8));
        page.addView(t);
        if (sheet.isLaidOut()) {
            page.setAlpha(0);
            page.animate().alpha(1).setDuration(250).setInterpolator(Ui.EASE);
        }
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    final void buttons(String left, View.OnClickListener onLeft, String right, View.OnClickListener onRight) {
        for (int i = 1; i < page.getChildCount(); i++) {
            View v = page.getChildAt(i);
            if (v instanceof TextView) v.setPadding(ui.dp(8), v.getPaddingTop(), ui.dp(8), v.getPaddingBottom());
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        row.addView(ui.button(left, false, onLeft));
        if (right != null) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.setMarginStart(ui.dp(8));
            row.addView(ui.button(right, true, onRight), p);
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = ui.dp(24);
        page.addView(row, p);
    }
}
