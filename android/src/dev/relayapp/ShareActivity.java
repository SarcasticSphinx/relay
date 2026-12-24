package dev.relayapp;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.window.OnBackInvokedDispatcher;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Share > Relay: a list of Macs, the paired one first and then others on the same Wi-Fi. The paired Mac gets a screenshot on
 * its clipboard, files in its Downloads, and a single photo in both; text goes straight to its clipboard. Another Mac gets
 * files, once its user has accepted them.
 */
public class ShareActivity extends Activity implements Visit.Screen {
    private final Handler main = new Handler(Looper.getMainLooper());
    private ClipService service;
    private Ui ui;
    private Nearby nearby;
    private List<Uri> uris;
    /** Null until they are open. */
    private List<Files.Item> items;
    private Consumer<List<Files.Item>> whenOpen;
    private boolean handedOver, leaving, lookedLong;
    /** How long to look for the paired computer on the Wi-Fi, in ms, since when that goes on, and whether a file waits for it. */
    private static final long LOOK = 3000;
    private long nearbySince;
    private boolean deciding;
    private Visit visit;
    /** The other Mac that was chosen. */
    private String chosen;
    /** From a target in Android's share sheet: a Mac to send to as soon as it is found. */
    private String wanted;

    private FrameLayout root;
    private LinearLayout sheet, page;
    private TextView summary, hint;
    private FrameLayout list;
    private String listed;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        service = ClipService.instance;
        if (saved != null) {
            finish();
            return;
        }
        uris = shared();
        String text = getIntent().getStringExtra(Intent.EXTRA_TEXT);
        if (service == null || uris.isEmpty() && service.loadKey() == null) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        if (uris.isEmpty()) {
            if (text == null || text.isEmpty()) say("Relay can’t send this");
            else {
                if (service.link.isSecure()) service.tellWhenCopied();
                else sayLater();
                service.link.share(text, null);
            }
            finish();
            return;
        }
        String target = getIntent().getStringExtra(Intent.EXTRA_SHORTCUT_ID);
        if (Targets.PAIRED.equals(target) && service.loadKey() != null) {
            toPaired();
            return;
        }
        prepare();
        for (Nearby.Kept k : Nearby.kept(service.prefs(), Nearby.RECEIVERS)) {
            if (!k.id.equals(target)) continue;
            wanted = k.id;
            showWaiting("Looking for " + k.name, "Without a shared Wi-Fi, open Relay there.");
            main.postDelayed(() -> {
                if (wanted == null) return;
                wanted = null;
                onProblem(k.name + " wasn’t found. Open Relay there and try again.");
            }, 8000);
            return;
        }
        showList();
    }

    @Override protected void onStart() {
        super.onStart();
        if (nearby != null) nearby.start();
    }

    /** Nothing goes on behind the user's back. */
    @Override protected void onStop() {
        super.onStop();
        if (nearby == null) return;
        nearby.stop();
        if (!isFinishing()) finish();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        if (nearby == null) return;
        if (visit != null) visit.cancel();
        if (items != null && !handedOver) items.forEach(Files::close);
    }

    // ---- What is shared

    private void onOpen(List<Files.Item> open) {
        if (isDestroyed()) {
            open.forEach(Files::close);
            return;
        }
        items = open;
        if (open.isEmpty()) {
            say("Relay can’t send this");
            leave();
            return;
        }
        if (open.size() < uris.size()) say("Relay can’t send " + (uris.size() - open.size()) + " of these files");
        if (summary != null) summary.setText(what());
        if (whenOpen != null) whenOpen.accept(open);
        whenOpen = null;
    }

    private void open(Consumer<List<Files.Item>> then) {
        if (items != null) then.accept(items);
        else whenOpen = then;
    }

    private String what() {
        if (items == null) return uris.size() == 1 ? "Opening the file…" : "Opening " + uris.size() + " files…";
        long size = 0;
        for (Files.Item f : items) size += f.size;
        return (items.size() == 1 ? items.get(0).name : items.size() + " files") + " · " + Popup.size(size);
    }

    // ---- The paired Mac

    private void toPaired() {
        String type = getContentResolver().getType(uris.get(0));
        boolean picture = uris.size() == 1 && (type == null ? String.valueOf(getIntent().getType()) : type).startsWith("image/");
        boolean screenshot = picture && name(uris.get(0)).toLowerCase(Locale.ROOT).startsWith("screenshot");
        boolean connected = service.link.isSecure();
        if (!screenshot && connected && asksForDirect()) return;
        Targets.used(this, Targets.PAIRED);
        if (screenshot) {
            if (connected) service.tellWhenCopied();
            service.sendPicture(uris.get(0), null, ok -> {
                if (!ok) say("Relay can’t send this");
                else if (!connected) sayLater();
                leave();
            });
            return;
        }
        // This closes only when nothing needs the files any more, because Android lets go of them then.
        Consumer<List<Files.Item>> send = all -> {
            handedOver = true;
            service.files.send(all, null);
            if (picture && !all.isEmpty()) service.sendPicture(uris.get(0), all.get(0), ok -> leave());
            else leave();
        };
        // Without the list, the files are not open yet.
        if (ui == null) service.openFiles(uris, all -> {
            if (all.size() < uris.size()) say("Relay can’t send this");
            send.accept(all);
        });
        else open(send);
    }

    /**
     * Asks for what a direct connection needs, the first time a file is sent and the two share no Wi-Fi. False if there is nothing to ask;
     * otherwise this goes on with the file by itself.
     */
    private boolean asksForDirect() {
        if (Direct.permitted(this) || service.prefs().getBoolean("directAsked", false)) return false;
        // The two may be on the same Wi-Fi and still not reach each other, as in some hotels.
        if (!service.prefs().getBoolean("directMissed", false)) {
            Boolean shares = sharesNetwork();
            if (Boolean.TRUE.equals(shares)) return false;
            if (shares == null) {
                prepare();
                deciding = true;
                showWaiting("Connecting to " + service.macName(), null);
                main.postDelayed(this::decide, Math.max(100, nearbySince + LOOK - SystemClock.elapsedRealtime()));
                return true;
            }
        }
        prepare();
        start("Send files faster?");
        page.addView(ui.text("Relay can connect your phone and computer directly. " + (Edition.play(this) ? "Android will ask for permission to find nearby devices."
                : "Android will ask for your location, which Relay never uses."), 16, "variable-body-large", R.color.summary));
        buttons("Not now", v -> {
            service.prefs().edit().putBoolean("directAsked", true).apply();
            toPaired();
        }, "Allow", v -> {
            service.prefs().edit().putBoolean("directAsked", true).apply();
            requestPermissions(Edition.nearby(this), 5);
        });
        return true;
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == 5 && !leaving && !isFinishing()) toPaired();
    }

    /** Without the list, there is no sheet yet. */
    private void prepare() {
        if (ui != null) return;
        ui = new Ui(this);
        nearby = new Nearby(this, this::onMacs);
        nearbySince = SystemClock.elapsedRealtime();
        build();
        service.openFiles(uris, this::onOpen);
    }

    private void decide() {
        if (!deciding || leaving) return;
        deciding = false;
        toPaired();
    }

    /** Whether the paired computer is on this phone's network; null while it can't be told yet. */
    private Boolean sharesNetwork() {
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        boolean any = false;
        for (android.net.Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities c = cm.getNetworkCapabilities(n);
            any |= c != null && (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET));
        }
        if (!any) return false;
        if (nearby == null) return null;
        byte[] key = service.loadKey();
        String own = key == null ? null : Nearby.pairedTag(key);
        for (Nearby.Mac m : nearby.macs()) if (own != null && own.equals(m.paired) && m.addresses.length > 0) return true;
        return SystemClock.elapsedRealtime() - nearbySince < LOOK ? null : false;
    }

    // ---- Another Mac

    private void to(Nearby.Mac mac) {
        if (service.files.isSending()) {
            onProblem("Relay is still sending something else. Try again when that’s done.");
            return;
        }
        chosen = mac.name;
        showWaiting("Connecting to " + mac.name, null);
        open(all -> {
            visit = new Visit(service, mac, all, this);
            visit.start();
        });
    }

    @Override public void onCode(String code) {
        start("Does " + chosen + " show this code?");
        TextView number = ui.text(code.substring(0, 3) + " " + code.substring(3), 40, "variable-display-small", R.color.title);
        number.setGravity(Gravity.CENTER);
        number.setPadding(0, ui.dp(20), 0, ui.dp(20));
        number.setContentDescription(String.join(" ", code.split("")));
        page.addView(number, new LinearLayout.LayoutParams(-1, -2));
        page.addView(ui.text("Only send if it’s the same. It has to be accepted there, too.", 14, "variable-body-medium", R.color.summary));
        buttons("Cancel", v -> leave(), "Send", v -> {
            visit.confirm();
            showWaiting("Waiting for " + chosen, "Accept the files there to start.");
        });
    }

    @Override public void onProblem(String message) {
        visit = null;
        start("Nothing was sent");
        page.addView(ui.text(message, 16, "variable-body-large", R.color.summary));
        buttons("Close", v -> leave(), "Back to the list", v -> showList());
    }

    @Override public void onSent() {
        handedOver = true;
        visit = null;
        leave();
    }

    // ---- The sheet

    private void build() {
        getWindow().setDecorFitsSystemWindows(false);
        // Android no longer calls onBackPressed in apps made for its newest version.
        if (Edition.play(this)) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leave);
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
    private void leave() {
        if (leaving) return;
        leaving = true;
        if (visit != null) visit.cancel();
        if (root == null) {
            finish();
            return;
        }
        dim(root.getBackground().getAlpha(), 0, 200);
        sheet.animate().translationY(sheet.getHeight()).setDuration(220).setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(this::finish);
    }

    @Override public void onBackPressed() {
        if (root == null) super.onBackPressed();
        else leave();
    }

    /** An empty page with a title. */
    private void start(String title) {
        list = null;
        summary = hint = null;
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

    private void showWaiting(String title, String detail) {
        start(title);
        if (detail != null) page.addView(ui.text(detail, 16, "variable-body-large", R.color.summary));
        android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.color(R.color.primary)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(ui.dp(8), ui.dp(16), ui.dp(8), 0);
        page.addView(bar, p);
        buttons("Cancel", v -> leave(), null, null);
    }

    private void buttons(String left, View.OnClickListener onLeft, String right, View.OnClickListener onRight) {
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

    private void showList() {
        start("Send with Relay");
        summary = ui.text(what(), 14, "variable-body-medium", R.color.summary);
        summary.setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(16));
        summary.setMaxLines(2);
        summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        page.addView(summary);
        list = new FrameLayout(this);
        page.addView(list);
        hint = ui.text("", 14, "variable-body-medium", R.color.summary);
        hint.setPadding(ui.dp(8), ui.dp(16), ui.dp(8), 0);
        page.addView(hint);
        listed = null;
        fill();
        main.postDelayed(() -> {
            lookedLong = true;
            fill();
        }, 5000);
    }

    private void onMacs() {
        if (deciding) {
            if (Boolean.TRUE.equals(sharesNetwork())) decide();
            return;
        }
        if (wanted != null) for (Nearby.Mac m : nearby.macs()) {
            if (!m.id.equals(wanted)) continue;
            wanted = null;
            to(m);
            return;
        }
        fill();
    }

    private void fill() {
        if (list == null) return;
        byte[] key = service.loadKey();
        String own = key == null ? null : Nearby.pairedTag(key);
        List<Ui.Row> rows = new ArrayList<>();
        StringBuilder now = new StringBuilder();
        if (key != null) {
            String state = service.link.isSecure() ? "Your computer · Connected" : "Your computer · Not connected";
            rows.add(new Ui.Row(R.drawable.ic_mac, Ui.BLUE, Ui.ON_BLUE, service.macName(), state).onClick(v -> toPaired()));
            now.append(state);
        }
        int others = 0;
        for (Nearby.Mac m : nearby.macs()) {
            if (own != null && own.equals(m.paired)) continue;
            boolean known = Nearby.keptKey(service.prefs(), Nearby.RECEIVERS, m.id) != null;
            rows.add(new Ui.Row(R.drawable.ic_mac, Ui.PURPLE, Ui.ON_PURPLE, m.name, known ? "Nearby · Always accepts" : "Nearby").onClick(v -> to(m)));
            now.append('\n').append(m.id).append(m.name).append(known);
            others++;
        }
        hint.setText(others > 0 ? "Another computer asks its user before anything arrives." : !lookedLong ? "Looking for other computers nearby…"
                : Direct.allowed(this) ? "To send to another computer, open Relay there. No shared Wi-Fi is needed."
                : "To send to another computer, connect it to the same Wi-Fi. To do without, turn on “Fast without shared Wi-Fi” in Relay on this phone.");
        if (now.toString().equals(listed)) return;
        listed = now.toString();
        list.removeAllViews();
        if (rows.isEmpty()) return;
        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(ui.dp(74 * 4 + 40), MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(ui.group(rows, new ArrayList<>()));
        list.addView(scroll);
    }

    // ---- Small things

    /** Only what another app shares, never a file of this app's own. */
    private List<Uri> shared() {
        List<Uri> all = new ArrayList<>(), good = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(getIntent().getAction())) {
            Uri one = getIntent().getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (one != null) all.add(one);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(getIntent().getAction())) {
            List<Uri> many = getIntent().getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (many != null) all.addAll(many);
        }
        for (Uri u : all) {
            if (u != null && "content".equals(u.getScheme()) && !String.valueOf(u.getAuthority()).endsWith(Pictures.AUTHORITY)) good.add(u);
        }
        return good.size() > 1000 ? good.subList(0, 1000) : good;
    }

    private String name(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return String.valueOf(u.getLastPathSegment());
    }

    private void sayLater() {
        say(service.macName() + " isn’t nearby. Relay will send it when it connects.");
    }

    private void say(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }
}
