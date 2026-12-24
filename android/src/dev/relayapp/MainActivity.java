package dev.relayapp;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.NotificationManager;
import android.bluetooth.le.ScanFilter;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelUuid;
import android.provider.Settings;
import android.util.Log;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Setup, then a page of tiles. Each opens a group of settings, which looks like a page of Pixel Settings. */
public class MainActivity extends Activity {
    /** A paired device. There can be one Mac at a time for now; the screen shows however many are in the list. */
    record Device(String name, boolean connected) {}

    /** Everything the screen depends on. */
    static final class State {
        boolean permitted, running, bluetoothOn, paired, connected, smsCodes, whatsAppCodes, whatsAppLinked, screenshots, notices, guests, remembersGuests, direct, directPermitted, ring, sound,
                copiesOut, copiesIn, mayRing, ringCodes, ringTimers, ringMusic, ringFiles, ringMoves, ringRoutes, ringTorch, ringRides, ringPower, ringBuds, ringCopied, ringMoved;
        String code;
        final List<Device> devices = new ArrayList<>();

        static State read(Context c) {
            State s = new State();
            ClipService service = ClipService.instance;
            s.permitted = PhoneLink.permitted(c);
            s.running = service != null && ClipService.agreed(c);
            if (!s.running) return s;
            s.bluetoothOn = service.bluetooth.bluetoothOn();
            s.paired = service.loadKey() != null;
            s.connected = service.link.isSecure();
            s.code = service.code;
            if (s.paired) s.devices.add(new Device(service.macName(), s.connected));
            s.smsCodes = service.sendsCodes();
            s.notices = Notices.allowed(c);
            s.screenshots = service.sendsScreenshots();
            s.guests = service.guests.isOn();
            s.remembersGuests = service.guests.remembers();
            s.directPermitted = Direct.permitted(c);
            s.direct = Direct.allowed(c);
            s.ring = service.ring.isOn();
            s.sound = Sound.permitted(c);
            s.copiesOut = service.wants(ClipService.COPIES_OUT);
            s.copiesIn = service.wants(ClipService.COPIES_IN);
            s.mayRing = service.wants(ClipService.MAY_RING);
            s.ringCodes = service.wants(Ring.CODES);
            s.ringTimers = Ring.TIMES && service.wants(Ring.TIMERS);
            s.ringMusic = service.wants(Ring.MUSIC);
            s.ringFiles = service.wants(Ring.FILES);
            s.ringMoves = service.wants(Ring.MOVES);
            s.ringRoutes = service.wants(Ring.ROUTES);
            s.ringTorch = service.wants(Ring.TORCH);
            s.ringRides = service.wants(Ring.RIDES);
            s.ringPower = service.wants(Ring.POWER);
            s.ringBuds = service.wants(Ring.BUDS);
            s.ringCopied = service.wants(Ring.COPIED);
            s.ringMoved = service.ring.movedByHand();
            s.whatsAppLinked = notificationAccess(c);
            s.whatsAppCodes = service.sendsWhatsAppCodes() && s.whatsAppLinked;
            return s;
        }

        @Override public String toString() {
            return permitted + " " + running + " " + bluetoothOn + " " + paired + " " + connected + " " + smsCodes + " "
                    + whatsAppCodes + " " + whatsAppLinked + " " + screenshots + " " + notices + " " + guests + " " + remembersGuests + " " + direct + directPermitted + ring + sound + " " + copiesOut + copiesIn + mayRing
                    + ringCodes + ringTimers + ringMusic + ringFiles + ringMoves + ringRoutes + ringTorch + ringRides + ringPower + ringBuds + ringCopied + ringMoved + " " + code + devices;
        }
    }

    private Ui ui;
    private FrameLayout stage;
    private ScrollView scroll;
    private LinearLayout page, actions;
    private final List<Ui.RowView> rowViews = new ArrayList<>();
    private final List<Ui.TileView> tileViews = new ArrayList<>();
    /** The pages opened from the first one, the current one last. */
    private final ArrayList<String> path = new ArrayList<>();
    private String shown, screen, actionsShown;
    /** How far down each page was, for when the user comes back to it. */
    private final java.util.HashMap<String, Integer> places = new java.util.HashMap<>();
    private int depth;
    private android.graphics.Insets bars = android.graphics.Insets.NONE;
    private boolean permissionRefused, noticesRefused, smsRefused, photosRefused, directRefused, directAsked, resumed, soundRefused;
    /** Shown while linking for WhatsApp codes, or when it failed. */
    private String whatsAppNote;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null && saved.getStringArrayList("path") != null) path.addAll(saved.getStringArrayList("path"));
        ui = new Ui(this);
        stage = new FrameLayout(this);
        getWindow().setDecorFitsSystemWindows(false);
        stage.setOnApplyWindowInsetsListener((v, insets) -> {
            bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            if (scroll != null) padForBars();
            return insets;
        });
        setContentView(stage);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putStringArrayList("path", path);
    }

    private void padForBars() {
        stage.setPadding(0, bars.top, 0, 0); // nothing scrolls under the clock
        scroll.setPadding(bars.left, 0, bars.right, bars.bottom + ui.dp(16));
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        ClipService.onChange = this::show;
        if (ClipService.instance != null) {
            ClipService.instance.watchScreenshots();
            ClipService.instance.guests.opened();
        }
        // For those who allowed Bluetooth before the direct connection was part of it. Android gives the rest without a question.
        if (!Edition.wantsPlace(this) && PhoneLink.permitted(this) && !Direct.permitted(this) && !directRefused && !directAsked) {
            directAsked = true;
            requestPermissions(Edition.nearby(this), 5);
        }
        show();
    }

    @Override protected void onPause() {
        resumed = false;
        ClipService.onChange = () -> {};
        ClipService.pairingScreenOpen = false;
        if (ClipService.instance != null) ClipService.instance.ring.align(false);
        super.onPause();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (!path.isEmpty()) goBack();
        else super.onBackPressed();
    }

    /** An OnBackInvokedCallback, which Android 12 does not know, so the class must not mention it before it is used. */
    private Object back;
    private boolean catchesBack;

    /** Android no longer calls onBackPressed in apps made for its newest version. On the first page, Android itself closes Relay. */
    private void catchBack() {
        boolean on = !path.isEmpty();
        if (on == catchesBack || !Edition.play(this) || Old.TWELVE) return;
        catchesBack = on;
        if (back == null) back = (OnBackInvokedCallback) this::goBack;
        if (on) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, (OnBackInvokedCallback) back);
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((OnBackInvokedCallback) back);
    }

    private String place() {
        return path.isEmpty() ? "" : path.get(path.size() - 1);
    }

    private void go(String to) {
        path.add(to);
        show();
    }

    private void goBack() {
        if (!path.isEmpty()) path.remove(path.size() - 1);
        show();
    }

    // ---- Screens. The same screen is updated in place; a different one slides in.

    private void show() {
        catchBack();
        State s = State.read(this);
        boolean pairing = s.permitted && s.running && s.bluetoothOn && s.code == null && (!s.paired || place().equals("pair"));
        ClipService.pairingScreenOpen = pairing && resumed;
        if (ClipService.instance != null) ClipService.instance.ring.align(resumed && s.code == null && s.ring && place().equals("align"));
        String now = s + " " + path + permissionRefused + noticesRefused + smsRefused + photosRefused + directRefused + whatsAppNote;
        if (now.equals(shown)) return;
        shown = now;

        String place = place();
        if (s.code != null) {
            open("code " + s.code, 9, () -> showCode(s.code), List.of());
        } else if (place.equals("guide")) {
            open("guide", path.size(), this::showGuide, List.of());
        } else if (s.permitted && !s.running && place.equals("access")) {
            open("access", path.size(), this::showAccess, List.of());
        } else if (s.permitted && s.running && place.equals("pair")) {
            open("pair", path.size(), () -> showPairAgain(s), pairAgainRows(s));
        } else if (s.permitted && s.running && s.paired) {
            if (resumed && !pairing && Notices.prepare(this)) askForNotices();
            if (place.equals("needs")) {
                open("needs", path.size(), () -> showNeeds(s), List.of());
                return;
            }
            if (place.equals("align") && s.ring) {
                open("align", path.size(), this::showAlign, List.of());
                return;
            }
            Group group = group(place, s);
            if (group != null) {
                List<Ui.Row> rows = group.rows();
                open(place + " " + rows.size(), path.size(), () -> showGroup(group), rows);
            } else {
                boolean there = "home".equals(screen);
                open("home", 0, () -> showHome(s), List.of());
                List<Ui.Tile> tiles = tiles(s);
                if (there) for (int i = 0; i < tiles.size(); i++) tileViews.get(i).bind(tiles.get(i), true);
            }
        } else {
            path.clear();
            catchBack();
            open("setup", 0, () -> showSetup(s), setupRows(s));
            setupActions(s);
        }
    }

    private void open(String name, int newDepth, Runnable build, List<Ui.Row> rows) {
        if (name.equals(screen)) {
            TransitionManager.beginDelayedTransition(page, new ChangeBounds().setDuration(300).setInterpolator(Ui.EASE));
            for (int i = 0; i < rows.size(); i++) rowViews.get(i).bind(rows.get(i), true);
            return;
        }
        boolean samePage = screen != null && screen.split(" ")[0].equals(name.split(" ")[0]); // only with more or fewer rows
        int scrolled = scroll == null ? 0 : scroll.getScrollY();
        ScrollView old = scroll;
        boolean forward = newDepth >= depth;
        if (screen != null) places.put(screen, scrolled);
        Integer before = forward ? null : places.get(name);
        screen = name;
        depth = newDepth;
        rowViews.clear();
        tileViews.clear();
        actions = null;
        actionsShown = null;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(page);
        padForBars();
        build.run();
        stage.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        if (old == null) {
            enter();
            return;
        }
        if (samePage) {
            stage.removeView(old);
            scroll.post(() -> scroll.scrollTo(0, scrolled));
            return;
        }
        if (before != null) scroll.post(() -> scroll.scrollTo(0, before));
        float side = ui.dp(forward ? 64 : -64);
        old.animate().alpha(0).translationX(-side / 2).setDuration(120).setInterpolator(Ui.EASE).withEndAction(() -> stage.removeView(old));
        scroll.setAlpha(0);
        scroll.setTranslationX(side);
        scroll.animate().alpha(1).translationX(0).setStartDelay(50).setDuration(400).setInterpolator(Ui.EASE);
    }

    /** On opening the app, the parts of the page rise into place one just after the other. */
    private void enter() {
        for (int i = 0; i < page.getChildCount(); i++) {
            View v = page.getChildAt(i);
            v.setAlpha(0);
            v.setTranslationY(ui.dp(20));
            v.animate().alpha(1).translationY(0).setStartDelay(30L * i).setDuration(450).setInterpolator(Ui.EASE);
        }
    }

    // ---- The first page

    /** Which tile that is. */
    private static final int SCREENSHOTS = 5;

    private List<Ui.Tile> tiles(State s) {
        Device mac = s.devices.get(0);
        List<String> ring = new ArrayList<>();
        if (s.ringCodes) ring.add("codes");
        if (s.ringTimers && s.whatsAppLinked) ring.add("timers");
        if (s.ringMusic && s.whatsAppLinked) ring.add("Spotify");
        if (s.ringFiles) ring.add("files");
        if (s.ringRoutes && s.whatsAppLinked) ring.add("Maps");
        if (s.ringRides && s.whatsAppLinked) ring.add("deliveries");
        if (s.ringCopied) ring.add("copies");
        if (s.ringTorch) ring.add("flashlight");
        if (s.ringPower) ring.add("charging");
        if (s.ringBuds) ring.add("earbuds");
        if (ring.size() > 4) ring = List.of(ring.get(0), ring.get(1), ring.get(2) + " and " + (ring.size() - 3) + " more");
        String codes = s.smsCodes && s.whatsAppCodes ? "SMS and WhatsApp" : s.smsCodes ? "SMS" : s.whatsAppCodes ? "WhatsApp" : "Off";
        String copies = s.copiesOut && s.copiesIn ? "Both ways" : s.copiesOut ? "Phone to computer" : s.copiesIn ? "Computer to phone" : "Off";
        List<Ui.Tile> tiles = new ArrayList<>(List.of(
                new Ui.Tile(R.drawable.ic_mac, Ui.Hue.CYAN, mac.name(), macSays(s, mac)).strong(mac.connected()).onClick(v -> go("mac")),
                new Ui.Tile(R.drawable.ic_ring, Ui.Hue.ORANGE, "Hungry Void", !s.ring ? "Off" : ring.isEmpty() ? "Nothing chosen" : sentence(ring))
                        .toggle(s.ring, v -> toggleRing(v, s)).onClick(v -> go("camera")),
                new Ui.Tile(R.drawable.ic_files, Ui.Hue.GREEN, "Files", s.guests ? "Computers nearby" : "From your computer").onClick(v -> go("files")),
                new Ui.Tile(R.drawable.ic_codes, Ui.Hue.BLUE, "Login codes", codes).onClick(v -> go("codes")),
                new Ui.Tile(R.drawable.ic_clipboard, Ui.Hue.VIOLET, "Clipboard", copies).onClick(v -> go("clipboard")),
                new Ui.Tile(R.drawable.ic_screenshot, Ui.Hue.YELLOW, "Screenshots", photosRefused && !s.screenshots ? "Allow photos in Permissions first" : "Copy to your computer")
                        .toggle(s.screenshots, null).onClick(v -> {
                            tick(v, !s.screenshots);
                            toggleScreenshots();
                        }),
                new Ui.Tile(R.drawable.ic_add, null, "Pair another", null).onClick(v -> go("pair")),
                new Ui.Tile(R.drawable.ic_help, null, "Help", null).onClick(v -> go("help"))));
        if (Edition.play(this)) tiles.remove(SCREENSHOTS);
        return tiles;
    }

    private static String sentence(List<String> words) {
        String s = String.join(", ", words);
        return s.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + s.substring(1);
    }

    private static String macSays(State s, Device d) {
        return d.connected() ? "Connected" : s.bluetoothOn ? "Not nearby or asleep" : "Turn on Bluetooth to connect";
    }

    private void showHome(State s) {
        header("Relay", false);
        List<Ui.Shape> shapes = new ArrayList<>(List.of(Ui.Shape.WIDE, Ui.Shape.VOID, Ui.Shape.PLAIN, Ui.Shape.PLAIN, Ui.Shape.PLAIN, Ui.Shape.PLAIN,
                Ui.Shape.SMALL, Ui.Shape.SMALL));
        if (Edition.play(this)) shapes.remove(SCREENSHOTS);
        List<Ui.Tile> tiles = tiles(s);
        for (int i = 0; i < tiles.size(); i++) {
            Ui look = shapes.get(i) == Ui.Shape.VOID ? ui.dark() : ui;
            tileViews.add(look.new TileView(tiles.get(i), shapes.get(i)));
        }
        add(tileViews.get(0), 12);
        add(ui.beside(tileViews.get(1), ui.below(tileViews.get(2), tileViews.get(3))), 8);
        int last = tiles.size() - 1;
        add(last > SCREENSHOTS + 1 ? ui.beside(tileViews.get(4), tileViews.get(SCREENSHOTS)) : tileViews.get(4), 8);
        add(ui.beside(tileViews.get(last - 1), tileViews.get(last)), 8);
    }

    // ---- The groups behind the tiles

    /** Rows that belong together, under a label or none. */
    record Part(String label, List<Ui.Row> rows) {}

    record Group(String title, List<Part> parts, String note) {
        List<Ui.Row> rows() {
            List<Ui.Row> all = new ArrayList<>();
            for (Part p : parts) all.addAll(p.rows);
            return all;
        }
    }

    /** Null for any other page. */
    private Group group(String place, State s) {
        return switch (place) {
            case "mac" -> new Group("Your computer", List.of(new Part(null, deviceRows(s)), new Part(null, List.of(
                    choice(R.drawable.ic_ringing, Ui.Hue.ORANGE, "Ring this phone", "Find it, even on silent", s.mayRing, ClipService.MAY_RING))),
                    new Part(null, List.of(row(R.drawable.ic_add, Ui.Hue.ORANGE, "Pair with a different computer", null).onClick(v -> go("pair"))))), null);
            case "camera" -> new Group("Hungry Void", ringParts(s), "Tap the camera to open what it shows, or hold it for a card. Swipe the top bar right to hide it and left to bring it back.");
            case "files" -> new Group("Files", List.of(new Part(null, fileRows(s))), "Files and photos you share to Relay go to your computer’s Downloads.");
            case "codes" -> new Group("Login codes", List.of(new Part(null, codeRows(s))), "Relay copies only the code to your computer. It never keeps the message.");
            case "clipboard" -> new Group("Clipboard", List.of(new Part(null, List.of(
                    choice(R.drawable.ic_to_mac, Ui.Hue.BLUE, "Phone to computer", "Copy here, paste there", s.copiesOut, ClipService.COPIES_OUT),
                    choice(R.drawable.ic_from_mac, Ui.Hue.VIOLET, "Computer to phone", "Copy there, paste here", s.copiesIn, ClipService.COPIES_IN)))),
                    "To send one screenshot, choose Share, then Relay. It replaces what’s on your computer’s clipboard.");
            case "help" -> new Group("Help", List.of(new Part(null, List.of(
                    row(R.drawable.ic_help, Ui.Hue.BLUE, "How to connect", "Step by step, with pictures").onClick(v -> go("guide")),
                    row(R.drawable.ic_shield, Ui.Hue.GREEN, "Permissions", "What Android lets Relay use").onClick(v -> openAppSettings()),
                    row(R.drawable.ic_link, Ui.Hue.VIOLET, "Privacy policy", "What happens to your data").onClick(v -> openPrivacy()),
                    row(R.drawable.ic_info, Ui.Hue.ORANGE, "Version", version())))), null);
            default -> null;
        };
    }

    private void showGroup(Group g) {
        header(g.title, true);
        for (int i = 0; i < g.parts.size(); i++) {
            Part p = g.parts.get(i);
            if (p.label != null) label(p.label, 24);
            add(ui.group(p.rows, rowViews), i == 0 ? 16 : p.label != null ? 12 : 8);
        }
        if (g.note != null) footer(g.note);
    }

    private static Ui.Row row(int icon, Ui.Hue hue, String title, String summary) {
        return new Ui.Row(icon, hue, title, summary);
    }

    private Ui.Row quiet(int icon, String title, String summary) {
        return new Ui.Row(icon, ui.color(R.color.secondary_container), ui.color(R.color.on_secondary_container), title, summary);
    }

    /** A switch that needs nothing from Android. */
    private Ui.Row choice(int icon, Ui.Hue hue, String title, String summary, boolean on, String key) {
        return row(icon, hue, title, summary).toggle(on).onClick(v -> {
            tick(v, !on);
            if (ClipService.instance != null) ClipService.instance.setWants(key, !on);
            show();
        });
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private List<Ui.Row> deviceRows(State s) {
        List<Ui.Row> rows = new ArrayList<>();
        for (Device d : s.devices) {
            Ui.Row row = d.connected() ? row(R.drawable.ic_mac, Ui.Hue.CYAN, d.name(), macSays(s, d)) : quiet(R.drawable.ic_mac, d.name(), macSays(s, d));
            if (!s.bluetoothOn) row.onClick(v -> openBluetooth());
            rows.add(row);
        }
        return rows;
    }

    private List<Ui.Row> fileRows(State s) {
        List<Ui.Row> rows = new ArrayList<>();
        rows.add(row(R.drawable.ic_notice, Ui.Hue.ORANGE, "Received files", "Keep them in your notifications")
                .toggle(s.notices).onClick(v -> {
                    // Android asks once; after that only its own settings can change this.
                    boolean first = Notices.prepare(this);
                    if (Edition.play(this) && !Old.TWELVE && !s.notices && !noticesRefused) askForNotices();
                    else if (!first || Old.TWELVE) startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                }));
        rows.add(row(R.drawable.ic_direct, Ui.Hue.CYAN, "Fast without shared Wi-Fi",
                s.direct ? "Your phone and computer connect directly" : s.directPermitted ? "Turn on location to use this"
                        : directRefused ? (!Edition.wantsPlace(this) ? "Allow nearby devices in Permissions first" : "Allow precise location in Permissions first")
                        : !Edition.wantsPlace(this) ? "Connect your phone and computer directly" : "Android asks for location, which Relay never uses")
                .toggle(s.direct).onClick(v -> {
                    // Android takes a permission back only in its own settings.
                    if (s.direct || directRefused) openAppSettings();
                    else if (s.directPermitted) startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                    else requestPermissions(Edition.nearby(this), 5);
                }));
        rows.add(row(R.drawable.ic_mac_in, Ui.Hue.VIOLET, "Receive from other computers", "Computers nearby can ask to send files")
                .toggle(s.guests).onClick(v -> {
                    tick(v, !s.guests);
                    if (ClipService.instance != null) ClipService.instance.guests.setOn(!s.guests);
                    show();
                }));
        if (s.remembersGuests) rows.add(row(R.drawable.ic_forget, Ui.Hue.ORANGE, "Forget always accepted computers", "They have to ask again").onClick(v -> {
            if (ClipService.instance != null) ClipService.instance.guests.forgetAll();
            show();
        }));
        rows.add(row(R.drawable.ic_folder, Ui.Hue.GREEN, "Open Downloads", "Where received files are").onClick(v -> {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (ActivityNotFoundException e) {
                Log.w(PhoneLink.TAG, "no app shows downloads");
            }
        }));
        return rows;
    }

    private void toggleScreenshots() {
        ClipService s = ClipService.instance;
        if (s == null) return;
        boolean on = !s.sendsScreenshots();
        s.setSendsScreenshots(on);
        if (on && !s.sendsScreenshots()) {
            if (photosRefused) openAppSettings();
            else requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE}, 4);
        }
        show();
    }

    private List<Ui.Row> codeRows(State s) {
        // Linking needs the Mac, but only the first time.
        boolean canToggle = s.whatsAppCodes || s.whatsAppLinked || s.connected;
        List<Ui.Row> rows = new ArrayList<>(List.of(
                row(R.drawable.ic_sms, Ui.Hue.BLUE, "Text messages", smsRefused && !s.smsCodes ? "Allow SMS in Permissions first" : "Copy codes to your computer")
                        .toggle(s.smsCodes).onClick(v -> {
                            tick(v, !s.smsCodes);
                            toggleSms();
                        }),
                row(R.drawable.ic_whatsapp, Ui.Hue.GREEN, "WhatsApp",
                        whatsAppNote != null ? whatsAppNote : s.whatsAppCodes || s.whatsAppLinked ? "Copy codes to your computer"
                                : s.connected ? "Needs notification access. " + (s.ring ? "Only WhatsApp, Clock, Maps and delivery apps are read." : "Only WhatsApp is read.") : "Connect to your computer first")
                        .toggle(s.whatsAppCodes).enabled(canToggle).onClick(v -> {
                            tick(v, !s.whatsAppCodes);
                            toggleWhatsApp();
                        })));
        if (Edition.play(this)) rows.remove(0);
        return rows;
    }

    private List<Part> ringParts(State s) {
        String access = whatsAppNote != null ? whatsAppNote : "Needs notification access";
        return List.of(
                new Part(null, List.of(row(R.drawable.ic_ring, Ui.Hue.ORANGE, "Hungry Void", "Around the camera")
                        .toggle(s.ring).onClick(v -> toggleRing(v, s)))),
                new Part("What it shows", without(Ring.TIMES ? -1 : 1, List.of(
                        shows(R.drawable.ic_codes, Ui.Hue.BLUE, "Login codes", "For 30 seconds", s, s.ringCodes, Ring.CODES),
                        shows(R.drawable.ic_timer, Ui.Hue.YELLOW, "Timers", s.whatsAppLinked ? "From the Clock app" : access, s, s.ringTimers && s.whatsAppLinked, Ring.TIMERS),
                        shows(R.drawable.ic_music, Ui.Hue.GREEN, "Spotify", s.whatsAppLinked ? "While it plays" : access, s, s.ringMusic && s.whatsAppLinked, Ring.MUSIC),
                        shows(R.drawable.ic_files, Ui.Hue.CYAN, "Files", "While they are on their way", s, s.ringFiles, Ring.FILES),
                        shows(R.drawable.ic_maps, Ui.Hue.CYAN, "Google Maps", s.whatsAppLinked ? "While it gives directions" : access, s, s.ringRoutes && s.whatsAppLinked, Ring.ROUTES),
                        shows(R.drawable.ic_rides, Ui.Hue.ORANGE, "Deliveries and rides", s.whatsAppLinked ? "Pathao, Uber, foodpanda and Foodi" : access, s, s.ringRides && s.whatsAppLinked, Ring.RIDES),
                        shows(R.drawable.ic_link, Ui.Hue.VIOLET, "What you copy", "Links, numbers, addresses", s, s.ringCopied, Ring.COPIED),
                        shows(R.drawable.ic_torch, Ui.Hue.YELLOW, "Flashlight", "While it is on", s, s.ringTorch, Ring.TORCH),
                        shows(R.drawable.ic_power, Ui.Hue.GREEN, "Charging", "When you plug in", s, s.ringPower, Ring.POWER),
                        shows(R.drawable.ic_buds, Ui.Hue.VIOLET, "Earbuds", "When they connect", s, s.ringBuds, Ring.BUDS)))),
                new Part("Movement", List.of(row(R.drawable.ic_wave, Ui.Hue.VIOLET, "Move with the music",
                        s.sound ? "Follows the real sound" : soundRefused ? "Allow Microphone in Permissions first" : "Android asks for the microphone. Relay never listens to it.")
                        .toggle(s.sound && s.ringMoves).enabled(s.ring && s.ringMusic && s.whatsAppLinked).onClick(v -> {
                            if (s.sound) flip(v, Ring.MOVES, !s.ringMoves);
                            else if (soundRefused) openAppSettings();
                            else requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 6);
                        }))),
                new Part("Place", List.of(row(R.drawable.ic_align, Ui.Hue.BLUE, "Align with the camera", s.ringMoved ? "Moved by you" : "Placed automatically")
                        .enabled(s.ring).onClick(v -> go("align")))));
    }

    private static List<Ui.Row> without(int which, List<Ui.Row> all) {
        List<Ui.Row> rows = new ArrayList<>(all);
        if (which >= 0) rows.remove(which);
        return rows;
    }

    private Ui.Row shows(int icon, Ui.Hue hue, String title, String summary, State s, boolean on, String key) {
        boolean reads = List.of(Ring.TIMERS, Ring.MUSIC, Ring.ROUTES, Ring.RIDES).contains(key);
        return row(icon, hue, title, summary).toggle(on).enabled(s.ring).onClick(v -> {
            if (reads && !s.whatsAppLinked) allowNotifications(s);
            flip(v, key, !on);
        });
    }

    private void flip(View v, String key, boolean on) {
        tick(v, on);
        if (ClipService.instance != null) ClipService.instance.ring.setShows(key, on);
        show();
    }

    private void toggleRing(View v, State s) {
        tick(v, !s.ring);
        if (ClipService.instance == null) return;
        ClipService.instance.ring.setOn(!s.ring);
        // The first time, it says what notification access is for. After that, its switches ask.
        android.content.SharedPreferences prefs = ClipService.instance.prefs();
        if (!s.ring && !s.whatsAppLinked && !prefs.getBoolean("voidAsked", false)) {
            prefs.edit().putBoolean("voidAsked", true).apply();
            path.clear();
            path.add("camera");
            path.add("needs");
        }
        show();
    }

    private void showNeeds(State s) {
        header("Hungry Void is on", true);
        intro("Android asks for one more thing so it can show everything.");
        List<Ui.Row> rows = new ArrayList<>();
        rows.add(row(R.drawable.ic_notice, Ui.Hue.ORANGE, "Notifications", "To show Spotify, " + (Ring.TIMES ? "timers, " : "") + "directions, deliveries and rides. Relay reads only those apps and WhatsApp."));
        add(ui.group(rows, new ArrayList<>()), 24);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("Continue", true, v -> {
            path.remove("needs");
            allowNotifications(s);
            show();
        }), p);
        row.addView(ui.button("Not now", false, v -> goBack()));
        add(row, 24);
    }

    /** The first time, Android wants the Mac to be there. */
    private void allowNotifications(State s) {
        CompanionDeviceManager companions = getSystemService(CompanionDeviceManager.class);
        if (s.connected || companions != null && hasLink(companions)) setUpWhatsApp();
        else whatsAppNote = "Connect to your computer first";
    }

    private static void tick(View v, boolean on) {
        v.performHapticFeedback(Build.VERSION.SDK_INT < 34 ? HapticFeedbackConstants.CLOCK_TICK : on ? HapticFeedbackConstants.TOGGLE_ON : HapticFeedbackConstants.TOGGLE_OFF);
    }

    private void showSetup(State s) {
        header("Set up Relay", false);
        add(ui.group(setupRows(s), rowViews), 16);
        actions = new LinearLayout(this);
        add(actions, 24);
        addGuideRow(24);
    }

    private static int step(State s) {
        return !s.permitted ? 1 : !s.running ? 2 : 3;
    }

    private List<Ui.Row> setupRows(State s) {
        int step = step(s);
        return List.of(
                step(step, 1, R.drawable.ic_bluetooth, "Allow Bluetooth", "Android calls this “Nearby devices”", v -> allowBluetooth()),
                step(step, 2, R.drawable.ic_accessibility, "Turn on Relay",
                        "In Accessibility, choose Relay. This lets it run in the background and notice when you copy text.", v -> turnOn()),
                step(step, 3, R.drawable.ic_mac, "Connect to your computer", s.running && !s.bluetoothOn ? "Turn on Bluetooth first"
                        : "Open Relay on your computer and keep this screen open. A code will appear on both.", s.bluetoothOn ? null : v -> openBluetooth()));
    }

    private Ui.Row step(int current, int number, int icon, String title, String summary, View.OnClickListener action) {
        if (number < current) return row(R.drawable.ic_check, Ui.Hue.GREEN, title, "Done");
        if (number > current) return quiet(icon, title, summary).enabled(false);
        return row(icon, Ui.Hue.BLUE, title, summary).onClick(action);
    }

    private void setupActions(State s) {
        int step = step(s);
        String label = step == 1 ? permissionRefused ? "Open settings" : "Allow" : step == 2 ? "Open Accessibility" : null;
        if (actions == null || Objects.equals(label, actionsShown)) return;
        boolean first = actionsShown == null;
        actionsShown = label;
        actions.removeAllViews();
        if (label == null) return;
        View b = ui.button(label, true, v -> {
            if (step == 1) allowBluetooth();
            else turnOn();
        });
        actions.addView(b);
        if (first) return;
        b.setAlpha(0);
        b.animate().alpha(1).setDuration(300).setInterpolator(Ui.EASE);
    }

    /** Without a yes to showAccess, Relay does nothing even if it is on. */
    private void turnOn() {
        if (ClipService.agreed(this)) openAccessibility();
        else go("access");
    }

    /** What Google Play wants people to read, and agree to, before they turn on an accessibility service. Nothing else belongs here. */
    private void showAccess() {
        header("What Relay can see", true);
        intro("Relay uses Android’s Accessibility service (AccessibilityService API) to work while you use other apps.");
        add(ui.group(List.of(
                row(R.drawable.ic_clipboard, Ui.Hue.VIOLET, "What you copy", (Old.TWELVE ? "When you tap Copy or Cut, Relay reads the text and sends it to the computer you paired. It"
                        : "Relay notices when you copy text and sends it to the computer you paired. It") + " leaves out what apps mark as private, such as passwords."),
                row(R.drawable.ic_accessibility, Ui.Hue.CYAN, "Parts of the screen", "Which app is open, where the icons at the top are, and whether a text field is empty, to place Hungry Void and to fill in a login code when you ask for it. Relay doesn’t keep or send any of this."),
                row(R.drawable.ic_ring, Ui.Hue.ORANGE, "What it shows over other apps", "Hungry Void around the camera, cards for files, and a screen to stop the ringing when you look for your phone."),
                row(R.drawable.ic_shield, Ui.Hue.GREEN, "Who gets it", "Only the computer you paired, encrypted. Relay has no server, and its makers get nothing.")), new ArrayList<>()), 24);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("I agree", true, v -> {
            ClipService.agree(this);
            path.clear();
            if (ClipService.instance == null) openAccessibility();
            show();
        }), p);
        row.addView(ui.button("Not now", false, v -> goBack()));
        add(row, 24);
    }

    private void showPairAgain(State s) {
        header("Pair with a different computer", true);
        intro("Open Relay on the other computer and keep this screen open. A code will appear on both.");
        add(ui.group(pairAgainRows(s), rowViews), 32);
        addGuideRow(24);
    }

    private void addGuideRow(int gapAbove) {
        Ui.Row row = row(R.drawable.ic_help, Ui.Hue.BLUE, "How to connect", "Step by step, with pictures").onClick(v -> go("guide"));
        add(ui.group(List.of(row), new ArrayList<>()), gapAbove);
    }

    private void showGuide() {
        header("How to connect", true);
        int number = 0;
        for (String[] step : Scene.steps(this)) {
            LinearLayout card = ui.card();
            card.addView(new Scene(this, ui, step[1]), new LinearLayout.LayoutParams(-1, -2));
            TextView title = ui.text(++number + ". " + step[2], 16, "variable-title-medium", R.color.title);
            title.setPadding(0, ui.dp(20), 0, ui.dp(4));
            title.setAccessibilityHeading(true);
            card.addView(title);
            card.addView(ui.text(step[3], 14, "variable-body-medium", R.color.summary));
            add(card, number == 1 ? 16 : 8);
        }
    }

    private List<Ui.Row> pairAgainRows(State s) {
        if (!s.bluetoothOn) return List.of(quiet(R.drawable.ic_mac, "Bluetooth is off", "Turn it on to continue").onClick(v -> openBluetooth()));
        return List.of(row(R.drawable.ic_mac, Ui.Hue.CYAN, "Waiting for the other computer",
                s.devices.isEmpty() ? null : "This replaces " + s.devices.get(0).name()));
    }

    private void showCode(String code) {
        header("Compare codes", false);
        intro("Does your computer show the same code? If it does, confirm here and on your computer.");
        LinearLayout card = ui.card();
        TextView number = ui.text(code.substring(0, 3) + " " + code.substring(3), 48, "variable-display-medium-emphasized", R.color.title);
        number.setGravity(Gravity.CENTER);
        number.setFontFeatureSettings("tnum");
        card.addView(number, new LinearLayout.LayoutParams(-1, -2));
        add(card, 32);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("It matches", true, v -> confirm(true)), p);
        row.addView(ui.button("It’s different", false, v -> confirm(false)));
        add(row, 24);
    }

    private void confirm(boolean matches) {
        if (matches) path.clear();
        else path.remove("guide");
        if (ClipService.instance != null) ClipService.instance.confirmCode(matches);
    }

    // ---- Aligning the ring by hand, for a phone that says something wrong about its camera

    private void showAlign() {
        header("Align with the camera", true);
        intro("Relay puts the ring around the camera by itself. If it’s a little off on your phone, move it here until it sits evenly around the camera.");
        GridLayout cross = new GridLayout(this);
        cross.setColumnCount(3);
        put(cross, R.drawable.ic_up, "Up", 0, 1, 0, -STEP, 0);
        put(cross, R.drawable.ic_left, "Left", 1, 0, -STEP, 0, 0);
        put(cross, R.drawable.ic_reset, "Back to where Relay found the camera", 1, 1, 0, 0, 0);
        put(cross, R.drawable.ic_right, "Right", 1, 2, STEP, 0, 0);
        put(cross, R.drawable.ic_down, "Down", 2, 1, 0, STEP, 0);
        LinearLayout size = new LinearLayout(this);
        size.setOrientation(LinearLayout.VERTICAL);
        size.setGravity(Gravity.CENTER_HORIZONTAL);
        size.addView(mover(R.drawable.ic_add, "Bigger", 0, 0, STEP), new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
        TextView t = ui.text("Size", 14, "variable-body-medium", R.color.summary);
        t.setPadding(0, ui.dp(10), 0, ui.dp(10));
        size.addView(t, new LinearLayout.LayoutParams(-2, -2));
        size.addView(mover(R.drawable.ic_minus, "Smaller", 0, 0, -STEP), new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.addView(cross);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginStart(ui.dp(40));
        row.addView(size, p);
        add(row, 32);
        LinearLayout end = new LinearLayout(this);
        end.setGravity(Gravity.CENTER);
        end.addView(ui.button("Done", true, v -> goBack()));
        add(end, 32);
    }

    /** In dp, which is about one pixel. */
    private static final float STEP = 0.5f;

    private void put(GridLayout in, int icon, String says, int row, int column, float right, float down, float larger) {
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(GridLayout.spec(row), GridLayout.spec(column));
        p.width = p.height = ui.dp(56);
        p.setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        in.addView(mover(icon, says, right, down, larger), p);
    }

    private View mover(int icon, String says, float right, float down, float larger) {
        return ui.roundButton(icon, says, () -> {
            if (ClipService.instance != null) ClipService.instance.ring.moveBy(right, down, larger);
        });
    }

    // ---- Page parts

    private void header(String title, boolean back) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinimumHeight(ui.dp(56));
        h.setPadding(ui.dp(24), 0, ui.dp(24), 0);
        if (back) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
            p.setMarginEnd(ui.dp(20));
            h.addView(ui.backButton(v -> goBack()), p);
        }
        h.addView(ui.title(title));
        page.addView(h);
    }

    private void intro(String s) {
        LinearLayout.LayoutParams p = margins(9);
        p.leftMargin = p.rightMargin = ui.dp(24);
        page.addView(ui.body(s), p);
    }

    private void label(String s, int gapAbove) {
        TextView label = ui.text(s, 14, "variable-title-small", R.color.primary);
        label.setAccessibilityHeading(true);
        LinearLayout.LayoutParams p = margins(gapAbove);
        p.leftMargin = p.rightMargin = ui.dp(24);
        page.addView(label, p);
    }

    private void add(View v, int gapAbove) {
        page.addView(v, margins(gapAbove));
    }

    private void footer(String s) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.addView(ui.icon(R.drawable.ic_info, ui.color(R.color.summary)), new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        TextView t = ui.text(s, 14, "variable-body-medium", R.color.summary);
        t.setPadding(0, ui.dp(16), 0, 0);
        f.addView(t);
        LinearLayout.LayoutParams p = margins(24);
        p.leftMargin = p.rightMargin = ui.dp(24);
        page.addView(f, p);
    }

    private LinearLayout.LayoutParams margins(int above) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.leftMargin = p.rightMargin = ui.dp(16);
        p.topMargin = ui.dp(above);
        return p;
    }

    // ---- Setup steps

    private void allowBluetooth() {
        if (permissionRefused) openAppSettings();
        else requestPermissions(Edition.setup(this), 1);
    }

    private void askForNotices() {
        if (Edition.play(this) && !Old.TWELVE) requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 7);
    }

    private void openBluetooth() {
        startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
    }

    private void openAccessibility() {
        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private void openPrivacy() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SarcasticSphinx/relay/blob/main/PRIVACY.md")));
        } catch (ActivityNotFoundException e) {
            Log.w(PhoneLink.TAG, "no browser");
        }
    }

    private void openAppSettings() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == 2) {
            smsRefused = checkSelfPermission(Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED;
        } else if (request == 7) {
            noticesRefused = !Notices.allowed(this);
        } else if (request == 8) {
            // Allowed or not, the rest of what Hungry Void needs comes next.
            soundRefused = !Sound.permitted(this);
            State s = State.read(this);
            if (!s.whatsAppLinked) allowNotifications(s);
        } else if (request == 6) {
            soundRefused = !Sound.permitted(this);
            if (!soundRefused && ClipService.instance != null) ClipService.instance.ring.setShows(Ring.MOVES, true);
        } else if (request == 5) {
            directRefused = !Direct.permitted(this);
        } else if (request == 4) {
            photosRefused = !ClipService.photosAllowed(this);
            if (ClipService.instance != null) ClipService.instance.watchScreenshots();
        } else {
            permissionRefused = !PhoneLink.permitted(this);
            if (ClipService.instance != null) ClipService.instance.bluetooth.start();
        }
        show();
    }

    // ---- Login codes

    private void toggleSms() {
        ClipService s = ClipService.instance;
        if (s == null) return;
        boolean on = !s.sendsCodes();
        s.setSendsCodes(on);
        if (on && !s.sendsCodes()) {
            if (smsRefused) openAppSettings();
            else requestPermissions(new String[] {Manifest.permission.RECEIVE_SMS}, 2);
        }
        show();
    }

    private void toggleWhatsApp() {
        ClipService s = ClipService.instance;
        if (s == null) return;
        boolean on = !(s.sendsWhatsAppCodes() && notificationAccess(this));
        s.setSendsWhatsAppCodes(on);
        whatsAppNote = null;
        if (on) setUpWhatsApp();
        show();
    }

    // Android hides login codes from apps that read notifications, except those linked to a companion device. The link
    // has to exist before notification access is given.

    private static boolean notificationAccess(Context c) {
        return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(new ComponentName(c, CodeListener.class));
    }

    private static final String NOT_LINKED = "Your computer wasn’t linked. Keep it nearby, open Relay on it and try again.";

    private void setUpWhatsApp() {
        CompanionDeviceManager companions = getSystemService(CompanionDeviceManager.class);
        ClipService s = ClipService.instance;
        whatsAppNote = null;
        if (s == null || companions == null) return;
        if (hasLink(companions)) {
            if (!notificationAccess(this)) companions.requestNotificationAccess(new ComponentName(this, CodeListener.class));
            show();
            return;
        }
        whatsAppNote = "Looking for your computer…";
        show();
        s.link.setMacFindable(true);
        // Android's own search doesn't end when it finds nothing.
        giveUp = () -> {
            finishActivity(3);
            notLinked("nothing found");
        };
        AssociationRequest request = new AssociationRequest.Builder().setSingleDevice(true)
                .addDeviceFilter(new BluetoothLeDeviceFilter.Builder().setScanFilter(new ScanFilter.Builder()
                        .setServiceUuid(new ParcelUuid(UUID.fromString("7B1E0004-5C0A-4B7E-9D43-C11BB21D6E01"))).build()).build())
                .build();
        CompanionDeviceManager.Callback answer = new CompanionDeviceManager.Callback() {
            /** Later versions call this one, too. */
            @SuppressWarnings("deprecation")
            @Override public void onDeviceFound(IntentSender sender) {
                getWindow().getDecorView().removeCallbacks(giveUp);
                if (NOT_LINKED.equals(whatsAppNote)) return; // too late
                try {
                    startIntentSenderForResult(sender, 3, null, 0, 0, 0);
                    getWindow().getDecorView().postDelayed(giveUp, 45_000);
                } catch (IntentSender.SendIntentException e) {
                    onFailure(e.toString());
                }
            }

            @Override public void onAssociationCreated(AssociationInfo info) {
                linked();
            }

            @Override public void onFailure(CharSequence error) {
                notLinked(error);
            }
        };
        if (Old.TWELVE) {
            // It does not say either when it finds nothing.
            getWindow().getDecorView().postDelayed(giveUp, 30_000);
            companions.associate(request, answer, null);
        } else companions.associate(request, getMainExecutor(), answer);
    }

    private Runnable giveUp;

    private void linked() {
        Log.i(PhoneLink.TAG, "linked with the Mac");
        getWindow().getDecorView().removeCallbacks(giveUp);
        if (ClipService.instance != null) ClipService.instance.link.setMacFindable(false);
        setUpWhatsApp();
    }

    private void notLinked(CharSequence why) {
        Log.w(PhoneLink.TAG, "linking failed: " + why);
        getWindow().getDecorView().removeCallbacks(giveUp);
        if (ClipService.instance != null) ClipService.instance.link.setMacFindable(false);
        whatsAppNote = NOT_LINKED;
        show();
    }

    /** Only this tells on Android 12 how the linking went. */
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (!Old.TWELVE || request != 3 || giveUp == null) return;
        if (result == RESULT_OK) linked();
        else notLinked("not chosen");
    }

    @SuppressWarnings("deprecation")
    private static boolean hasLink(CompanionDeviceManager companions) {
        return Old.TWELVE ? !companions.getAssociations().isEmpty() : !companions.getMyAssociations().isEmpty();
    }
}
