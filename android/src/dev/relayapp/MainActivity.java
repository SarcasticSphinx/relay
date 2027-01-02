package dev.relayapp;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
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
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A page of tiles, on which Hungry Void comes first and a computer whenever the user wants one. Each opens a group of settings, which looks like a page of Pixel Settings. */
public class MainActivity extends Activity {
    /** A paired device. There can be one Mac at a time for now; the screen shows however many are in the list. */
    record Device(String name, boolean connected) {}

    /** Everything the screen depends on. */
    static final class State {
        boolean permitted, running, stopped, bluetoothOn, looking, paired, connected, smsCodes, whatsAppCodes, whatsAppLinked, screenshots, notices, guests, remembersGuests, direct, directPermitted, ring, sound,
                copiesOut, copiesIn, mayRing, ringCodes, ringTimers, ringMusic, ringFiles, ringMoves, ringRoutes, ringTorch, ringRides, ringPower, ringBuds, ringCopied, ringMoved, ringVoice,
                keyless, keylessReady, keylessFailed, roman, spoken, brief, near;
        /** Whether this phone can have it, see Packs.fit(). */
        final boolean hasKeyless = Packs.fit();
        int keylessPercent, learned;
        String details = "";
        String speak = "auto", sign = "ch";
        String code;
        final List<Device> devices = new ArrayList<>();

        static State read(Context c) {
            State s = new State();
            ClipService service = ClipService.instance;
            s.permitted = PhoneLink.permitted(c);
            s.running = service != null && ClipService.agreed(c);
            s.paired = ClipService.paired(c);
            s.stopped = service == null && ClipService.switchedOn(c);
            if (!s.running) return s;
            s.bluetoothOn = service.bluetooth.bluetoothOn();
            s.connected = service.link.isSecure();
            s.looking = service.bluetooth.looking();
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
            s.ringVoice = service.wants(Ring.VOICE);
            if (service.keyless != null) {
                android.content.SharedPreferences prefs = service.prefs();
                s.keyless = service.keyless.isOn();
                s.keylessReady = Packs.ready(c);
                s.keylessFailed = service.keyless.packs.failed();
                s.keylessPercent = service.keyless.packs.percent();
                s.speak = prefs.getString(Keyless.SPEAK, "auto");
                s.roman = prefs.getBoolean(Keyless.ROMAN, false);
                s.sign = prefs.getString(Keyless.SIGN, "ch");
                s.spoken = prefs.getBoolean(Keyless.SPOKEN, true);
                s.brief = prefs.getBoolean(Keyless.BRIEF, false);
                s.near = prefs.getBoolean(Keyless.NEAR, true);
                s.learned = c.getSharedPreferences("learned", MODE_PRIVATE).getAll().size() + names(c).size();
                s.details = new java.util.TreeMap<>(c.getSharedPreferences("details", MODE_PRIVATE).getAll()).toString();
            }
            s.whatsAppLinked = notificationAccess(c);
            s.whatsAppCodes = service.sendsWhatsAppCodes() && s.whatsAppLinked;
            return s;
        }

        @Override public String toString() {
            return permitted + " " + running + stopped + looking + " " + bluetoothOn + " " + paired + " " + connected + " " + smsCodes + " "
                    + whatsAppCodes + " " + whatsAppLinked + " " + screenshots + " " + notices + " " + guests + " " + remembersGuests + " " + direct + directPermitted + ring + sound + " " + copiesOut + copiesIn + mayRing
                    + ringCodes + ringTimers + ringMusic + ringFiles + ringMoves + ringRoutes + ringTorch + ringRides + ringPower + ringBuds + ringCopied + ringMoved + ringVoice + " " + code + devices
                    + " " + keyless + keylessReady + keylessFailed + keylessPercent + roman + spoken + brief + near + learned + details.hashCode() + speak + sign;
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
    /** The phone has a bar with buttons at the bottom, and not just a line that shows where to swipe. */
    private boolean buttons;
    private boolean permissionRefused, noticesRefused, smsRefused, photosRefused, directRefused, directAsked, resumed, soundRefused;
    /** Shown while linking for WhatsApp codes, or when it failed. */
    private String whatsAppNote;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null && saved.getStringArrayList("path") != null) path.addAll(saved.getStringArrayList("path"));
        startsVoid = saved != null && saved.getBoolean("startsVoid");
        startsKeyless = saved != null && saved.getBoolean("startsKeyless");
        ui = new Ui(this);
        stage = new FrameLayout(this);
        getWindow().setDecorFitsSystemWindows(false);
        stage.setOnApplyWindowInsetsListener((v, insets) -> {
            bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            buttons = insets.getInsets(WindowInsets.Type.tappableElement()).bottom > 0;
            keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            if (scroll != null) padForBars();
            return insets;
        });
        setContentView(stage);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putStringArrayList("path", path);
        out.putBoolean("startsVoid", startsVoid);
        out.putBoolean("startsKeyless", startsKeyless);
    }

    /** How much of the screen the keyboard takes. */
    private int keyboard;

    private void padForBars() {
        // Nothing scrolls under the clock, or under buttons, where it could be neither read nor tapped.
        stage.setPadding(0, bars.top, 0, Math.max(keyboard, buttons ? bars.bottom : 0));
        scroll.setPadding(bars.left, 0, bars.right, (buttons ? 0 : bars.bottom) + ui.dp(16));
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        resumedAt = SystemClock.uptimeMillis();
        ClipService.onChange = this::show;
        if (ClipService.instance != null) {
            ClipService.instance.watchScreenshots();
            ClipService.instance.guests.opened();
            ClipService.instance.bluetooth.look();
        }
        // For those who allowed Bluetooth before the direct connection was part of it. Android gives the rest without a question.
        if (!Edition.wantsPlace(this) && PhoneLink.permitted(this) && !Direct.permitted(this) && !directRefused && !directAsked) {
            directAsked = true;
            requestPermissions(Edition.nearby(this), 5);
        }
        show();
    }

    /** Android starts the service together with the app, but a moment later. */
    private static final long PATIENCE = 2500;
    private long resumedAt;
    private final Runnable lookAgain = this::show;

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
        State s = State.read(this);
        if (s.running && s.ring && startsVoid) voidStarted(s);
        if (s.running && startsKeyless) {
            startsKeyless = false;
            path.clear();
            path.addAll(List.of("keyless", "speak"));
        }
        catchBack();
        if (s.stopped) {
            long left = resumedAt + PATIENCE - SystemClock.uptimeMillis();
            stage.removeCallbacks(lookAgain);
            if (left > 0) {
                stage.postDelayed(lookAgain, left + 10);
                return;
            }
        }
        boolean pairing = s.permitted && s.running && s.bluetoothOn && s.code == null && place().equals(s.paired ? "pair" : "connect");
        ClipService.pairingScreenOpen = pairing && resumed;
        if (ClipService.instance != null) ClipService.instance.ring.align(resumed && s.code == null && s.ring && place().equals("align"));
        String now = s + " " + path + permissionRefused + noticesRefused + smsRefused + photosRefused + directRefused + soundRefused + whatsAppNote;
        if (now.equals(shown)) return;
        shown = now;

        String place = place();
        if (s.code != null) {
            open("code " + s.code, 9, () -> showCode(s.code), List.of());
        } else if (place.equals("guide")) {
            open("guide", path.size(), this::showGuide, List.of());
        } else if (s.stopped) {
            open("stopped", path.size(), this::showStopped, List.of());
        } else if (place.equals("alive")) {
            open("alive", path.size(), this::showAlive, List.of());
        } else if (!s.running && place.equals("access")) {
            open("access", path.size(), this::showAccess, List.of());
        } else if (s.paired ? !s.permitted || !s.running : place.equals("connect")) {
            // A computer needs all of it. Without one, this is a page like any other.
            open("setup " + s.paired, s.paired ? 0 : path.size(), () -> showSetup(s), setupRows(s));
            setupActions(s);
        } else if (s.permitted && s.running && place.equals("pair")) {
            open("pair", path.size(), () -> showPairAgain(s), pairAgainRows(s));
        } else {
            if (s.paired && resumed && !pairing && Notices.prepare(this)) askForNotices();
            if (place.equals("needs") && s.running) {
                open("needs", path.size(), () -> showNeeds(s), List.of());
                return;
            }
            if (place.equals("speak") && s.running && s.hasKeyless) {
                open("speak", path.size(), this::showSpeak, List.of());
                return;
            }
            if (place.startsWith("edit ") && s.running && s.hasKeyless) {
                open(place, path.size(), () -> showEdit(place.substring(5)), List.of());
                return;
            }
            if (place.equals("align") && s.ring) {
                open("align", path.size(), this::showAlign, List.of());
                return;
            }
            Group group = s.running || place.equals("help") ? group(place, s) : null;
            if (group != null) {
                List<Ui.Row> rows = group.rows();
                open(place + " " + rows.size(), path.size(), () -> showGroup(group), rows);
            } else {
                String name = "home" + (s.paired ? "" : " alone");
                boolean there = name.equals(screen);
                open(name, 0, () -> showHome(s), List.of());
                List<Ui.Tile> tiles = s.paired ? tiles(s) : ownTiles(s);
                if (there) for (int i = 0; i < tiles.size(); i++) tileViews.get(i).bind(tiles.get(i), true);
                if (there && !s.paired) tileViews.get(tiles.size() - 1).setVisibility(s.ring ? View.VISIBLE : View.GONE);
            }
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

    /** What Hungry Void shows now, in a few words. */
    private static String voidSays(State s) {
        List<String> ring = new ArrayList<>();
        if (s.ringCodes && (s.paired || s.whatsAppCodes)) ring.add("codes");
        if (s.ringTimers && s.whatsAppLinked) ring.add("timers");
        if (s.ringMusic && s.whatsAppLinked) ring.add("Spotify");
        if (s.ringFiles && s.paired) ring.add("files");
        if (s.ringRoutes && s.whatsAppLinked) ring.add("Maps");
        if (s.ringRides && s.whatsAppLinked) ring.add("deliveries");
        if (s.ringCopied) ring.add("copies");
        if (s.ringTorch) ring.add("flashlight");
        if (s.ringPower) ring.add("charging");
        if (s.ringBuds) ring.add("earbuds");
        if (ring.size() > 4) ring = List.of(ring.get(0), ring.get(1), ring.get(2) + " and " + (ring.size() - 3) + " more");
        return !s.ring ? "Off" : ring.isEmpty() ? "Nothing chosen" : sentence(ring);
    }

    /** Without a computer: Hungry Void, and the way to one. */
    private List<Ui.Tile> ownTiles(State s) {
        List<Ui.Tile> tiles = new ArrayList<>(List.of(
                new Ui.Tile(R.drawable.ic_ring, Ui.Hue.ORANGE, "Hungry Void", s.ring ? voidSays(s) : "Music, directions, charging and more, around your camera")
                        .toggle(s.ring, v -> toggleRing(v, s)).onClick(v -> {
                            if (s.ring) go("camera");
                            else toggleRing(v, s);
                        }),
                new Ui.Tile(R.drawable.ic_mac, Ui.Hue.CYAN, "Connect a computer", "Optional. For copies, files and login codes.").onClick(v -> go("connect")),
                new Ui.Tile(R.drawable.ic_help, null, "Help", null).onClick(v -> go("help")),
                new Ui.Tile(R.drawable.ic_align, null, "Fit the ring", null).onClick(v -> go("align"))));
        if (s.hasKeyless) tiles.add(1, keylessTile(s));
        return tiles;
    }

    private Ui.Tile keylessTile(State s) {
        return new Ui.Tile(R.drawable.ic_keyless, Ui.Hue.GREEN, "Keyless", keylessSays(s)).toggle(s.keyless, v -> toggleKeyless(v, s)).onClick(v -> {
            if (s.keyless) go("keyless");
            else toggleKeyless(v, s);
        });
    }

    private static String keylessSays(State s) {
        return !s.keyless ? "Speak instead of typing" : s.keylessReady ? "The ring under your keyboard"
                : s.keylessFailed ? "Its language pack didn’t arrive" : "Getting ready, " + s.keylessPercent + "%";
    }

    private List<Ui.Tile> tiles(State s) {
        Device mac = s.devices.get(0);
        String codes = s.smsCodes && s.whatsAppCodes ? "SMS and WhatsApp" : s.smsCodes ? "SMS" : s.whatsAppCodes ? "WhatsApp" : "Off";
        String copies = s.copiesOut && s.copiesIn ? "Both ways" : s.copiesOut ? "Phone to computer" : s.copiesIn ? "Computer to phone" : "Off";
        List<Ui.Tile> tiles = new ArrayList<>(List.of(
                new Ui.Tile(R.drawable.ic_mac, Ui.Hue.CYAN, mac.name(), macSays(s, mac)).strong(mac.connected()).onClick(v -> go("mac")),
                new Ui.Tile(R.drawable.ic_ring, Ui.Hue.ORANGE, "Hungry Void", voidSays(s))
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
        if (Edition.play(this)) tiles.remove(5);
        if (s.hasKeyless) tiles.add(4, keylessTile(s));
        return tiles;
    }

    private static String sentence(List<String> words) {
        String s = String.join(", ", words);
        return s.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + s.substring(1);
    }

    private static String macSays(State s, Device d) {
        return d.connected() ? "Connected" : s.looking ? "Looking for it…" : s.bluetoothOn ? "Not nearby or asleep" : "Turn on Bluetooth to connect";
    }

    private void showHome(State s) {
        header("Relay", false);
        if (!s.paired) {
            List<Ui.Tile> tiles = ownTiles(s);
            tileViews.add(ui.dark().new TileView(tiles.get(0), Ui.Shape.VOID));
            tileViews.add(ui.new TileView(tiles.get(1), Ui.Shape.WIDE));
            int last = tiles.size() - 1;
            for (int i = 2; i < last - 1; i++) tileViews.add(ui.new TileView(tiles.get(i), Ui.Shape.WIDE));
            for (int i = last - 1; i <= last; i++) tileViews.add(ui.new TileView(tiles.get(i), Ui.Shape.SMALL));
            for (int i = 0; i < last - 1; i++) add(tileViews.get(i), i == 0 ? 12 : 8);
            add(ui.beside(tileViews.get(last - 1), tileViews.get(last)), 8);
            tileViews.get(last).setVisibility(s.ring ? View.VISIBLE : View.GONE);
            return;
        }
        List<Ui.Tile> tiles = tiles(s);
        // Between the first four and the last two there are one to three. The odd one is as wide as the page.
        int last = tiles.size() - 1, middle = last - 5;
        for (int i = 0; i <= last; i++) {
            Ui.Shape shape = i == 0 || i == 4 && middle == 3 ? Ui.Shape.WIDE : i == 1 ? Ui.Shape.VOID : i >= last - 1 ? Ui.Shape.SMALL : Ui.Shape.PLAIN;
            tileViews.add((shape == Ui.Shape.VOID ? ui.dark() : ui).new TileView(tiles.get(i), shape));
        }
        add(tileViews.get(0), 12);
        add(ui.beside(tileViews.get(1), ui.below(tileViews.get(2), tileViews.get(3))), 8);
        if (middle != 2) add(tileViews.get(4), 8);
        if (middle > 1) add(ui.beside(tileViews.get(last - 3), tileViews.get(last - 2)), 8);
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
            case "keyless" -> s.hasKeyless ? new Group("Keyless", keylessParts(s), "What you say is heard on this phone. Relay doesn’t keep it or send it anywhere.") : null;
            case "language" -> new Group("Language", List.of(new Part(null, choices(s.speak, Keyless.SPEAK, "auto", "Bangla and English", "It notices which one you speak", "bn", "Bangla", null, "en", "English", null))), null);
            case "spelling" -> new Group("Spelling", List.of(new Part(null, choices(s.sign, Keyless.SIGN, "ch", "korchi, hocche, accha", null, "s", "korsi, hosse, assa", null, "c", "korci, hocce, acca", null))), null);
            case "words" -> new Group("Words it has learned", List.of(new Part(null, learnedRows())), "Put a word right soon after speaking, and Keyless learns how you say it. The other word stays where you say that one. It also learns names you type yourself. All of it stays on this phone.");
            case "details" -> new Group("Your details", List.of(new Part(null, detailRows())), "Say “my email” or “আমার ফোন নাম্বার” on its own, and Keyless types what you saved here. It knows your name by its sound. Everything here stays on this phone.");
            case "files" -> new Group("Files", List.of(new Part(null, fileRows(s))), "Files and photos you share to Relay go to your computer’s Downloads.");
            case "codes" -> new Group("Login codes", List.of(new Part(null, codeRows(s))), "Relay copies only the code to your computer. It never keeps the message.");
            case "clipboard" -> new Group("Clipboard", List.of(new Part(null, List.of(
                    choice(R.drawable.ic_to_mac, Ui.Hue.BLUE, "Phone to computer", "Copy here, paste there", s.copiesOut, ClipService.COPIES_OUT),
                    choice(R.drawable.ic_from_mac, Ui.Hue.VIOLET, "Computer to phone", "Copy there, paste here", s.copiesIn, ClipService.COPIES_IN)))),
                    "To send one screenshot, choose Share, then Relay. It replaces what’s on your computer’s clipboard.");
            case "help" -> new Group("Help", List.of(new Part(null, List.of(
                    row(R.drawable.ic_help, Ui.Hue.BLUE, "How to connect", "Step by step, with pictures").onClick(v -> go("guide")),
                    row(R.drawable.ic_power, Ui.Hue.YELLOW, "Keep Relay running", "If your phone stops it").onClick(v -> go("alive")),
                    row(R.drawable.ic_shield, Ui.Hue.GREEN, "Permissions", "What Android lets Relay use").onClick(v -> openAppSettings()),
                    row(R.drawable.ic_link, Ui.Hue.VIOLET, "Privacy policy", "What happens to your data").onClick(v -> openPrivacy()),
                    row(R.drawable.ic_info, Ui.Hue.ORANGE, "Version", version())))), null);
            default -> null;
        };
    }

    // ---- Keyless

    private List<Part> keylessParts(State s) {
        List<Part> parts = new ArrayList<>();
        boolean failed = s.keyless && !s.keylessReady && s.keylessFailed;
        List<Ui.Row> first = new ArrayList<>(List.of(row(R.drawable.ic_keyless, Ui.Hue.GREEN, "Keyless", keylessSays(s)).toggle(s.keyless).onClick(v -> toggleKeyless(v, s))));
        if (failed) first.add(row(R.drawable.ic_reset, Ui.Hue.BLUE, "Try again", "It takes about " + Packs.FETCHED + " MB, once").onClick(v -> {
            if (ClipService.instance != null) ClipService.instance.keyless.packs.fetch();
        }));
        if (!s.keyless && s.keylessReady) first.add(row(R.drawable.ic_forget, Ui.Hue.ORANGE, "Remove the language pack", "Frees " + Packs.KEPT + " MB").onClick(v -> {
            if (ClipService.instance != null) ClipService.instance.keyless.removePacks();
        }));
        parts.add(new Part(null, first));
        List<Ui.Row> how = new ArrayList<>();
        how.add(row(R.drawable.ic_sms, Ui.Hue.BLUE, "Language", s.speak.equals("auto") ? "Bangla and English" : s.speak.equals("bn") ? "Bangla" : "English").enabled(s.keyless).onClick(v -> go("language")));
        if (!s.speak.equals("en")) {
            how.add(style(R.drawable.ic_codes, Ui.Hue.VIOLET, "Bangla in English letters", s.roman ? "ami valo achi" : "আমি ভালো আছি", s, s.roman, Keyless.ROMAN));
            if (s.roman) {
                how.add(row(R.drawable.ic_clipboard, Ui.Hue.CYAN, "Spelling", s.sign.equals("s") ? "korsi, hosse, assa" : s.sign.equals("c") ? "korci, hocce, acca" : "korchi, hocche, accha")
                        .enabled(s.keyless).onClick(v -> go("spelling")));
                how.add(style(R.drawable.ic_wave, Ui.Hue.ORANGE, "Everyday words", s.spoken ? "hoise, bolse" : "hoyeche, boleche", s, s.spoken, Keyless.SPOKEN));
                how.add(style(R.drawable.ic_direct, Ui.Hue.YELLOW, "Short words", s.brief ? "amr, onk, vlo" : "amar, onek, valo", s, s.brief, Keyless.BRIEF));
            }
        }
        how.add(style(R.drawable.ic_shield, Ui.Hue.GREEN, "Ignore quieter voices", "People in the background", s, s.near, Keyless.NEAR));
        parts.add(new Part("How it works", how));
        List<Ui.Row> you = new ArrayList<>(List.of(row(R.drawable.ic_person, Ui.Hue.CYAN, "Your details", "Say “my email” to type it").enabled(s.keyless).onClick(v -> go("details"))));
        if (s.learned > 0) you.add(row(R.drawable.ic_check, Ui.Hue.GREEN, "Words it has learned", String.valueOf(s.learned)).onClick(v -> go("words")));
        parts.add(new Part("Just for you", you));
        return parts;
    }

    private Ui.Row style(int icon, Ui.Hue hue, String title, String summary, State s, boolean on, String key) {
        return row(icon, hue, title, summary).toggle(on).enabled(s.keyless).onClick(v -> {
            tick(v, !on);
            ClipService service = ClipService.instance;
            if (service == null) return;
            service.prefs().edit().putBoolean(key, !on).apply();
            service.keyless.styleChanged();
            show();
        });
    }

    /** One of a few. Each has its value, a title and a summary. */
    private List<Ui.Row> choices(String now, String key, String... all) {
        List<Ui.Row> rows = new ArrayList<>();
        for (int i = 0; i < all.length; i += 3) {
            String value = all[i];
            Ui.Row row = value.equals(now) ? row(R.drawable.ic_check, Ui.Hue.GREEN, all[i + 1], all[i + 2]) : quiet(R.drawable.ic_keyless, all[i + 1], all[i + 2]);
            rows.add(row.onClick(v -> {
                ClipService service = ClipService.instance;
                if (service == null) return;
                tick(v, true);
                service.prefs().edit().putString(key, value).apply();
                service.keyless.styleChanged();
                show();
            }));
        }
        return rows;
    }

    private List<Ui.Row> learnedRows() {
        List<Ui.Row> rows = new ArrayList<>();
        android.content.SharedPreferences words = getSharedPreferences("learned", MODE_PRIVATE);
        java.util.Set<String> written = new java.util.HashSet<>();
        for (Object o : words.getAll().values()) written.add(o.toString().split("\t")[0]);
        for (java.util.Map.Entry<String, ?> e : new java.util.TreeMap<>(words.getAll()).entrySet())
            rows.add(row(R.drawable.ic_close, Ui.Hue.ORANGE, String.valueOf(e.getValue()).split("\t")[0], "Heard as “" + e.getKey() + "”. Tap to forget it.").onClick(v -> {
                words.edit().remove(e.getKey()).apply();
                if (words.getAll().isEmpty() && names(this).isEmpty()) goBack();
                else show();
            }));
        for (String name : names(this)) if (!written.contains(name))
            rows.add(row(R.drawable.ic_close, Ui.Hue.ORANGE, name, "A name you use. Tap to forget it.").onClick(v -> {
                getSharedPreferences("names", MODE_PRIVATE).edit().remove(name).apply();
                if (words.getAll().isEmpty() && names(this).isEmpty()) goBack();
                else show();
            }));
        return rows;
    }

    /** The names that Keyless is sure of. */
    private static List<String> names(Context c) {
        List<String> sure = new ArrayList<>();
        for (java.util.Map.Entry<String, ?> e : new java.util.TreeMap<>(c.getSharedPreferences("names", MODE_PRIVATE).getAll()).entrySet()) if ((Integer) e.getValue() >= Names.OFTEN) sure.add(e.getKey());
        return sure;
    }

    private static final String[][] DETAILS = {{Details.EMAIL, "Email", "“My email”"}, {Details.PHONE, "Phone number", "“My phone number”"}, {Details.NAME, "Full name", "“My full name”"}, {Details.ADDRESS, "Address", "“My address”"}};

    private List<Ui.Row> detailRows() {
        List<Ui.Row> rows = new ArrayList<>();
        java.util.Map<String, ?> all = new java.util.TreeMap<>(getSharedPreferences("details", MODE_PRIVATE).getAll());
        int[] icons = {R.drawable.ic_link, R.drawable.ic_ringing, R.drawable.ic_person, R.drawable.ic_maps};
        Ui.Hue[] hues = {Ui.Hue.BLUE, Ui.Hue.GREEN, Ui.Hue.VIOLET, Ui.Hue.ORANGE};
        for (int i = 0; i < DETAILS.length; i++) {
            String key = DETAILS[i][0];
            Object is = all.remove(key);
            rows.add(row(icons[i], hues[i], DETAILS[i][1], is == null ? "Say " + DETAILS[i][2] : is.toString()).onClick(v -> go("edit " + key)));
        }
        for (java.util.Map.Entry<String, ?> e : all.entrySet()) rows.add(row(R.drawable.ic_sms, Ui.Hue.YELLOW, e.getKey(), e.getValue().toString()).onClick(v -> go("edit " + e.getKey())));
        rows.add(row(R.drawable.ic_add, Ui.Hue.CYAN, "Add your own", "Anything you type often").onClick(v -> go("edit ")));
        return rows;
    }

    /** One of the details; without a key it is a new one, and the user chooses what to say for it. */
    private void showEdit(String key) {
        android.content.SharedPreferences details = getSharedPreferences("details", MODE_PRIVATE);
        String[] known = null;
        for (String[] d : DETAILS) if (d[0].equals(key)) known = d;
        header(known != null ? known[1] : key.isEmpty() ? "Add your own" : key, true);
        intro(known != null ? "Keyless types this when you say " + known[2] + " on its own." : key.isEmpty() ? "Choose a few words to say, and what Keyless types for them." : "Keyless types this when you say “" + key + "” on its own.");
        int text = android.text.InputType.TYPE_CLASS_TEXT, type = switch (key) {
            case Details.EMAIL -> text | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
            case Details.PHONE -> android.text.InputType.TYPE_CLASS_PHONE;
            case Details.NAME -> text | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS;
            default -> text | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
        };
        android.widget.EditText say = key.isEmpty() ? ui.field("", "What you say, like “office address”", text) : null, is = ui.field(details.getString(key, ""), "What it types", type);
        if (say != null) add(say, 24);
        add(is, say == null ? 24 : 8);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("Save", true, v -> {
            String as = say == null ? key : say.getText().toString().strip().replaceAll("\\s+", " "), now = is.getText().toString().strip();
            // Too short a word would be heard everywhere.
            if (say != null && (as.length() < 4 || now.isEmpty())) {
                android.widget.Toast.makeText(this, as.length() < 4 ? "Choose something longer to say" : "Write what it should type", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (now.isEmpty()) details.edit().remove(as).apply();
            else details.edit().putString(as, now).apply();
            closeKeyboard(v);
            goBack();
        }), p);
        if (details.contains(key)) row.addView(ui.button("Remove", false, v -> {
            details.edit().remove(key).apply();
            closeKeyboard(v);
            goBack();
        }));
        add(row, 16);
    }

    private void closeKeyboard(View v) {
        getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private void toggleKeyless(View v, State s) {
        if (!s.running) {
            startsKeyless = true;
            turnOn();
            return;
        }
        Keyless k = ClipService.instance.keyless;
        if (s.keyless) {
            tick(v, false);
            k.setOn(false);
        } else if (!ClipService.instance.prefs().getBoolean(Keyless.AGREED, false) || !Keyless.mayHear(this)) {
            if (!place().equals("keyless")) path.add("keyless");
            path.add("speak");
        } else {
            tick(v, true);
            k.setOn(true);
        }
        show();
    }

    /** The user turned it on, and Relay with it. */
    private boolean startsKeyless;

    /** What Keyless hears and sees, before Android asks for the microphone. */
    private void showSpeak() {
        header("Speak instead of typing", true);
        intro("Tap the small ring under your keyboard, speak, and tap it again. Your words go into the text field. Keyless understands Bangla and English.");
        add(ui.group(List.of(
                row(R.drawable.ic_keyless, Ui.Hue.GREEN, "Microphone", "Relay listens only from your tap on the ring until you stop. The sound is turned into text on this phone. It is never saved or sent, and is gone from memory after about two minutes."),
                row(R.drawable.ic_accessibility, Ui.Hue.CYAN, "The text field you use", "Keyless types into it through Accessibility. For up to two minutes after, it looks whether you put a word right and which names you type, to learn them. It never does this in password fields."),
                row(R.drawable.ic_from_mac, Ui.Hue.VIOLET, "Language pack", "About " + Packs.FETCHED + " MB, downloaded once from GitHub. After that, Keyless needs no internet.")), new ArrayList<>()), 24);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("Turn on", true, v -> {
            if (ClipService.instance == null) return;
            ClipService.instance.prefs().edit().putBoolean(Keyless.AGREED, true).apply();
            if (Keyless.mayHear(this)) keylessAllowed();
            else if (soundRefused) openAppSettings();
            else requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 9);
        }), p);
        row.addView(ui.button("Not now", false, v -> {
            path.remove("speak");
            goBack();
        }));
        add(row, 24);
    }

    private void keylessAllowed() {
        path.remove("speak");
        if (ClipService.instance != null) ClipService.instance.keyless.setOn(true);
        show();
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
        List<Ui.Row> shown = new ArrayList<>(List.of(
                        s.paired ? shows(R.drawable.ic_codes, Ui.Hue.BLUE, "Login codes", "For 30 seconds", s, s.ringCodes, Ring.CODES) : ownCodes(s, access),
                        shows(R.drawable.ic_timer, Ui.Hue.YELLOW, "Timers", s.whatsAppLinked ? "From the Clock app" : access, s, s.ringTimers && s.whatsAppLinked, Ring.TIMERS),
                        shows(R.drawable.ic_music, Ui.Hue.GREEN, "Spotify", s.whatsAppLinked ? "While it plays" : access, s, s.ringMusic && s.whatsAppLinked, Ring.MUSIC),
                        shows(R.drawable.ic_files, Ui.Hue.CYAN, "Files", "While they are on their way", s, s.ringFiles, Ring.FILES),
                        shows(R.drawable.ic_maps, Ui.Hue.CYAN, "Google Maps", s.whatsAppLinked ? "While it gives directions" : access, s, s.ringRoutes && s.whatsAppLinked, Ring.ROUTES),
                        shows(R.drawable.ic_rides, Ui.Hue.ORANGE, "Deliveries and rides", s.whatsAppLinked ? "Pathao, Uber, foodpanda and Foodi" : access, s, s.ringRides && s.whatsAppLinked, Ring.RIDES),
                        shows(R.drawable.ic_link, Ui.Hue.VIOLET, "What you copy", "Links, numbers, addresses", s, s.ringCopied, Ring.COPIED),
                        shows(R.drawable.ic_torch, Ui.Hue.YELLOW, "Flashlight", "While it is on", s, s.ringTorch, Ring.TORCH),
                        shows(R.drawable.ic_power, Ui.Hue.GREEN, "Charging", "When you plug in", s, s.ringPower, Ring.POWER),
                        shows(R.drawable.ic_buds, Ui.Hue.VIOLET, "Earbuds", "When they connect", s, s.ringBuds, Ring.BUDS)));
        // From the last one, so that the numbers stay right.
        if (!s.paired) shown.remove(3);
        if (!Ring.TIMES) shown.remove(1);
        if (!s.paired && HIDES_CODES) shown.remove(0);
        if (s.hasKeyless) shown.add(shows(R.drawable.ic_keyless, Ui.Hue.GREEN, "Your voice", "While you speak with Keyless", s, s.ringVoice, Ring.VOICE));
        return List.of(
                new Part(null, List.of(row(R.drawable.ic_ring, Ui.Hue.ORANGE, "Hungry Void", "Around the camera")
                        .toggle(s.ring).onClick(v -> toggleRing(v, s)),
                        row(R.drawable.ic_align, Ui.Hue.BLUE, "Fit the ring to your camera", s.ringMoved ? "Moved by you" : "Placed automatically")
                        .enabled(s.ring).onClick(v -> go("align")))),
                new Part("What it shows", shown),
                new Part("Movement", List.of(row(R.drawable.ic_wave, Ui.Hue.VIOLET, "Move with the music",
                        s.sound ? "Follows the real sound" : soundRefused ? "Allow Microphone in Permissions first" : "Android asks for the microphone, but this doesn’t listen to it.")
                        .toggle(s.sound && s.ringMoves).enabled(s.ring && s.ringMusic && s.whatsAppLinked).onClick(v -> {
                            if (s.sound) flip(v, Ring.MOVES, !s.ringMoves);
                            else if (soundRefused) openAppSettings();
                            else requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 6);
                        }))));
    }

    /** Since Android 15, only apps that are linked with a computer or the like can read login codes in notifications. */
    private static final boolean HIDES_CODES = Build.VERSION.SDK_INT >= 35;

    /** Login codes without a computer to copy them to. */
    private Ui.Row ownCodes(State s, String access) {
        boolean on = s.whatsAppCodes && s.ringCodes;
        return row(R.drawable.ic_codes, Ui.Hue.BLUE, "Login codes", s.whatsAppLinked ? "From WhatsApp, for 30 seconds" : access).toggle(on).enabled(s.ring).onClick(v -> {
            if (ClipService.instance != null) ClipService.instance.setSendsWhatsAppCodes(!on);
            if (!on && !s.whatsAppLinked) allowNotifications(s);
            flip(v, Ring.CODES, !on);
        });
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
        if (!s.running) {
            startsVoid = true;
            turnOn();
            return;
        }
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

    /** The user turned it on, and Relay with it. */
    private boolean startsVoid;

    private void voidStarted(State s) {
        startsVoid = false;
        ClipService.instance.prefs().edit().putBoolean("voidAsked", true).apply();
        path.clear();
        path.add("camera");
        if (!s.whatsAppLinked) path.add("needs");
    }

    private void showNeeds(State s) {
        header("Hungry Void is on", true);
        intro("Android asks for one more thing so it can show everything.");
        List<Ui.Row> rows = new ArrayList<>();
        rows.add(row(R.drawable.ic_notice, Ui.Hue.ORANGE, "Notifications", "To show Spotify, " + (Ring.TIMES ? "timers, " : "") + "directions, deliveries and rides. Relay reads only those apps" + (s.paired ? " and WhatsApp." : ", and WhatsApp if you turn on login codes.")));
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
        if (!XIAOMI) return;
        label("So that your phone doesn’t stop it", 32);
        add(ui.group(aliveRows(), new ArrayList<>()), 12);
    }

    /** With a computer nearby, Android links the two first, so that login codes can be read, too. */
    private void allowNotifications(State s) {
        CompanionDeviceManager companions = getSystemService(CompanionDeviceManager.class);
        if (s.connected || companions != null && hasLink(companions)) {
            setUpWhatsApp();
            return;
        }
        // Without a computer, Android has no question for it, only a page in its settings.
        ComponentName reader = new ComponentName(this, CodeListener.class);
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, reader.flattenToString()));
        } catch (ActivityNotFoundException | SecurityException e) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    private static void tick(View v, boolean on) {
        v.performHapticFeedback(Build.VERSION.SDK_INT < 34 ? HapticFeedbackConstants.CLOCK_TICK : on ? HapticFeedbackConstants.TOGGLE_ON : HapticFeedbackConstants.TOGGLE_OFF);
    }

    private void showSetup(State s) {
        header(s.paired ? "Turn Relay back on" : "Connect a computer", !s.paired);
        add(ui.group(setupRows(s), rowViews), 16);
        actions = new LinearLayout(this);
        add(actions, 24);
        if (!s.paired) addGuideRow(24);
    }

    private static int step(State s) {
        return !s.permitted ? 1 : !s.running ? 2 : 3;
    }

    private List<Ui.Row> setupRows(State s) {
        int step = step(s);
        List<Ui.Row> rows = List.of(
                step(step, 1, s.permitted, R.drawable.ic_bluetooth, "Allow Bluetooth", "Android calls this “Nearby devices”", v -> allowBluetooth()),
                step(step, 2, s.running, R.drawable.ic_accessibility, "Turn on Relay",
                        "In Accessibility, choose Relay. This lets it show Hungry Void, and with a computer, collect the text you copy and send it there, even when Relay is closed.", v -> turnOn()),
                step(step, 3, false, R.drawable.ic_mac, "Connect to your computer", s.running && !s.bluetoothOn ? "Turn on Bluetooth first"
                        : "Open Relay on your computer and keep this screen open. A code will appear on both.", s.bluetoothOn ? null : v -> openBluetooth()));
        return s.paired ? rows.subList(0, 2) : rows;
    }

    /** The second can be done before the first, for Hungry Void. */
    private Ui.Row step(int current, int number, boolean done, int icon, String title, String summary, View.OnClickListener action) {
        if (done) return row(R.drawable.ic_check, Ui.Hue.GREEN, title, "Done");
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
        if (!ClipService.agreed(this)) {
            go("access");
            return;
        }
        // It is on as soon as Relay is, also if Android has closed this page by then.
        if (startsVoid) getSharedPreferences("relay", MODE_PRIVATE).edit().putBoolean("ring", true).apply();
        openAccessibility();
    }

    /** What Google Play wants people to read, and agree to, before they turn on an accessibility service. Nothing else belongs here. */
    private void showAccess() {
        header("How Relay uses Accessibility", true);
        // Google wants it said in this way: the app collects this, for that, and when. It has to name what the form in Play Console names.
        intro("If you pair a computer, Relay collects the text you copy in any app and sends it to that computer, so that you can paste it there. "
                + "It does this even when Relay is closed or not in use. For this, it uses Android’s AccessibilityService API.");
        add(ui.group(List.of(
                row(R.drawable.ic_clipboard, Ui.Hue.VIOLET, "What Relay collects: text you copy", (Old.TWELVE ? "When you tap Copy or Cut, Relay reads the text. " : "") + "This is user-generated content: messages, notes, links, addresses, numbers and anything else you copy. If it is a link, number or address, Relay also offers to open it. Relay leaves out what apps mark as private, but not every app marks passwords."),
                row(R.drawable.ic_shield, Ui.Hue.GREEN, "Who gets it", "Nobody, unless you pair a computer. Then only that computer, encrypted. Relay has no server, and its makers get nothing. You can stop the sending under Clipboard."),
                row(R.drawable.ic_accessibility, Ui.Hue.CYAN, "What Relay only looks at", "Which app is open, where the icons at the top are, and whether a text field is empty, to place Hungry Void and to fill in a login code when you ask for it. Relay doesn’t keep or send any of this."),
                row(R.drawable.ic_ring, Ui.Hue.ORANGE, "What it shows over other apps", "Hungry Void around the camera, cards for files, and a screen to stop the ringing when you look for your phone.")), new ArrayList<>()), 24);
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        row.addView(ui.button("I agree", true, v -> {
            ClipService.agree(this);
            path.remove("access");
            if (ClipService.instance == null) turnOn();
            else if (startsVoid) ClipService.instance.ring.setOn(true);
            show();
        }), p);
        row.addView(ui.button("Not now", false, v -> {
            startsVoid = startsKeyless = false;
            goBack();
        }));
        add(row, 24);
    }

    // ---- When the phone ended Relay. Android then says that it is malfunctioning, and some phones never start it again.

    private static final boolean XIAOMI = List.of("xiaomi", "redmi", "poco").contains(Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT));

    private void showStopped() {
        header("Your phone stopped Relay", false);
        intro("Hungry Void and the connection to a computer are paused. Android may say that Relay is malfunctioning.");
        if (XIAOMI) {
            label("First, let it start by itself", 24);
            add(ui.group(aliveRows(), new ArrayList<>()), 12);
        }
        label(XIAOMI ? "Then start it again" : "Start it again", 24);
        // Android can also wait for Relay forever, if it was closed while it was starting. Then only a restart helps.
        add(ui.group(List.of(row(R.drawable.ic_accessibility, Ui.Hue.BLUE, "Turn it off and on", "In Accessibility, choose Relay, turn it off, and then on again.")
                .onClick(v -> openAccessibility()),
                row(R.drawable.ic_reset, Ui.Hue.VIOLET, "Still stopped?", "Restart your phone")), new ArrayList<>()), 12);
        if (!XIAOMI) {
            label("So that it doesn’t happen again", 24);
            add(ui.group(aliveRows(), new ArrayList<>()), 12);
        }
        String why = whyStopped();
        if (why != null) footer(why);
    }

    private void showAlive() {
        header("Keep Relay running", true);
        intro("Some phones stop apps in the background to save battery. Then Hungry Void disappears, and Android may say that Relay is malfunctioning.");
        add(ui.group(aliveRows(), new ArrayList<>()), 24);
        String why = whyStopped();
        if (why != null) footer(why);
    }

    private List<Ui.Row> aliveRows() {
        Ui.Row battery = row(R.drawable.ic_power, Ui.Hue.GREEN, "Don’t limit its battery",
                XIAOMI ? "In Battery saver, choose “No restrictions”" : "In Battery, choose “Unrestricted”").onClick(v -> openAppSettings());
        return !XIAOMI ? List.of(battery) : List.of(row(R.drawable.ic_reset, Ui.Hue.ORANGE, "Let it start by itself", "Turn on Autostart for Relay").onClick(v -> openAutostart()), battery);
    }

    /** Only Xiaomi's phones have this page, and not all of them the same one. */
    private void openAutostart() {
        try {
            startActivity(new Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        } catch (ActivityNotFoundException | SecurityException e) {
            openAppSettings();
        }
    }

    /** What Android says about the last time that Relay ended, or null if that was nothing unusual. */
    private String whyStopped() {
        List<ApplicationExitInfo> all = getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1);
        if (all.isEmpty()) return null;
        ApplicationExitInfo last = all.get(0);
        String why = switch (last.getReason()) {
            case ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "Relay made a mistake";
            case ApplicationExitInfo.REASON_ANR -> "Relay didn’t answer";
            case ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone needed the memory";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission was taken away";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Relay used too much";
            case ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "it was closed or updated";
            default -> "the phone ended it";
        };
        java.util.Date at = new java.util.Date(last.getTimestamp());
        return "Relay last stopped on " + android.text.format.DateFormat.getMediumDateFormat(this).format(at) + " at " + android.text.format.DateFormat.getTimeFormat(this).format(at)
                + ": " + why + " (" + last.getReason() + "." + last.getStatus() + ").";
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
        catchBack();
        if (ClipService.instance != null) ClipService.instance.confirmCode(matches);
    }

    // ---- Aligning the ring by hand, for a phone that says something wrong about its camera

    private void showAlign() {
        header("Fit the ring to your camera", true);
        intro("Look at your camera, at the top. The white around it should be equally wide on every side.");
        add(new Pad(), 24);
        LinearLayout size = new LinearLayout(this);
        size.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = ui.text("Size of the ring", 16, "variable-title-medium", R.color.title);
        size.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56));
        p.setMarginEnd(ui.dp(8));
        size.addView(mover(R.drawable.ic_minus, "Smaller", 0, 0, -1), p);
        size.addView(mover(R.drawable.ic_add, "Bigger", 0, 0, 1), new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
        size.setPadding(ui.dp(8), 0, 0, 0);
        add(size, 16);
        LinearLayout end = new LinearLayout(this);
        p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(ui.dp(8));
        end.addView(ui.button("Done", true, v -> goBack()), p);
        end.addView(ui.button("Start over", false, v -> move(0, 0, 0)));
        add(end, 24);
    }

    /**
     * The ring follows a finger here, but much more slowly, and away from the camera, so that the finger is not in the way.
     * The arrows at its sides move it by a single pixel.
     */
    private final class Pad extends FrameLayout {
        private static final float SLOWER = 8;
        private float x, y;
        private int finger;

        Pad() {
            super(MainActivity.this);
            setBackground(ui.card().getBackground());
            TextView t = ui.text("Slide here to move the ring", 14, "variable-body-medium", R.color.summary);
            t.setGravity(Gravity.CENTER);
            addView(t, new LayoutParams(ui.dp(140), -2, Gravity.CENTER));
            arrow(R.drawable.ic_up, "Up", 0, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            arrow(R.drawable.ic_left, "Left", -1, 0, Gravity.START | Gravity.CENTER_VERTICAL);
            arrow(R.drawable.ic_right, "Right", 1, 0, Gravity.END | Gravity.CENTER_VERTICAL);
            arrow(R.drawable.ic_down, "Down", 0, 1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
        }

        private void arrow(int icon, String says, float right, float down, int where) {
            LayoutParams p = new LayoutParams(ui.dp(56), ui.dp(56), where);
            p.setMargins(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
            addView(mover(icon, says, right, down, 0), p);
        }

        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(ui.dp(264), MeasureSpec.EXACTLY));
        }

        /** A finger that slides from an arrow means the ring as well. */
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) start(e);
            return e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.hypot(e.getX() - x, e.getY() - y) > ui.dp(10);
        }

        private void start(MotionEvent e) {
            x = e.getX();
            y = e.getY();
            finger = e.getPointerId(0);
            getParent().requestDisallowInterceptTouchEvent(true); // the page stays where it is
        }

        @SuppressWarnings("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) start(e);
            int i = e.findPointerIndex(finger);
            // Not for a finger that rests, because no movement at all means to start over.
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && i >= 0 && (e.getX(i) != x || e.getY(i) != y)) {
                move((e.getX(i) - x) / SLOWER, (e.getY(i) - y) / SLOWER, 0);
                x = e.getX(i);
                y = e.getY(i);
            }
            return true;
        }
    }

    private View mover(int icon, String says, float right, float down, float larger) {
        return ui.roundButton(icon, says, () -> move(right, down, larger));
    }

    /** By this many pixels; all zeros put it back where Relay found the camera. */
    private void move(float right, float down, float larger) {
        float dp = getResources().getDisplayMetrics().density;
        if (ClipService.instance != null) ClipService.instance.ring.moveBy(right / dp, down / dp, larger / dp);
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
        } else if (request == 9) {
            soundRefused = !Sound.permitted(this);
            if (!soundRefused) {
                keylessAllowed();
                return;
            }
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
        if (hasLink(companions) || !HIDES_CODES && notificationAccess(this)) {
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
        CodeListener.again(this);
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
