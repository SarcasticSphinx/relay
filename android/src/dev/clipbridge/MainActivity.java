package dev.clipbridge;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.bluetooth.le.ScanFilter;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.net.Uri;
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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Setup, then the connection status and the login code switches. Looks like a page of Pixel Settings. */
public class MainActivity extends Activity {
    /** A paired device. There can be one Mac at a time for now; the screen shows however many are in the list. */
    record Device(String name, boolean connected) {}

    /** Everything the screen depends on. */
    static final class State {
        boolean permitted, running, bluetoothOn, paired, connected, smsCodes, whatsAppCodes, whatsAppLinked, screenshots, notices, guests, remembersGuests, direct, directPermitted, ring, sound;
        String code;
        final List<Device> devices = new ArrayList<>();

        static State read(Context c) {
            State s = new State();
            ClipService service = ClipService.instance;
            s.permitted = PhoneLink.permitted(c);
            s.running = service != null;
            if (service == null) return s;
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
            s.whatsAppLinked = notificationAccess(c);
            s.whatsAppCodes = service.sendsWhatsAppCodes() && s.whatsAppLinked;
            return s;
        }

        @Override public String toString() {
            return permitted + " " + running + " " + bluetoothOn + " " + paired + " " + connected + " " + smsCodes + " "
                    + whatsAppCodes + " " + whatsAppLinked + " " + screenshots + " " + notices + " " + guests + " " + remembersGuests + " " + direct + directPermitted + ring + sound + " " + code + devices;
        }
    }

    private Ui ui;
    private FrameLayout stage;
    private ScrollView scroll;
    private LinearLayout page, actions;
    private final List<Ui.RowView> rowViews = new ArrayList<>();
    private String shown, screen, actionsShown;
    private int depth;
    private android.graphics.Insets bars = android.graphics.Insets.NONE;
    private boolean pairAgain, guide, permissionRefused, smsRefused, photosRefused, directRefused, resumed, soundRefused;
    /** Shown while linking for WhatsApp codes, or when it failed. */
    private String whatsAppNote;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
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
        show();
    }

    @Override protected void onPause() {
        resumed = false;
        ClipService.onChange = () -> {};
        ClipService.pairingScreenOpen = false;
        super.onPause();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (guide || pairAgain) goBack();
        else super.onBackPressed();
    }

    private void goBack() {
        if (guide) guide = false;
        else pairAgain = false;
        show();
    }

    // ---- Screens. The same screen is updated in place; a different one slides in.

    private void show() {
        State s = State.read(this);
        boolean pairing = s.permitted && s.running && s.bluetoothOn && s.code == null && (!s.paired || pairAgain);
        ClipService.pairingScreenOpen = pairing && resumed;
        String now = s + " " + pairAgain + guide + permissionRefused + smsRefused + photosRefused + directRefused + whatsAppNote;
        if (now.equals(shown)) return;
        shown = now;

        if (s.code != null) {
            open("code " + s.code, 3, () -> showCode(s.code), List.of());
        } else if (guide) {
            open("guide", 2, this::showGuide, List.of());
        } else if (s.permitted && s.running && pairAgain) {
            open("pair", 1, () -> showPairAgain(s), pairAgainRows(s));
        } else if (s.permitted && s.running && s.paired) {
            if (resumed && !pairing) Notices.prepare(this);
            List<Ui.Row> rows = new ArrayList<>(deviceRows(s));
            rows.addAll(fileRows(s));
            rows.addAll(screenshotRows(s));
            rows.addAll(codeRows(s));
            rows.addAll(ringRows(s));
            open("status " + s.devices.size() + s.remembersGuests, 0, () -> showStatus(s), rows);
        } else {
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
        ScrollView old = scroll;
        boolean forward = newDepth >= depth;
        screen = name;
        depth = newDepth;
        rowViews.clear();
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

    private void showStatus(State s) {
        header("Relay", false);
        label("Devices", 16);
        add(ui.group(deviceRows(s), rowViews), 12);
        label("Files", 24);
        add(ui.group(fileRows(s), rowViews), 12);
        label("Screenshots", 24);
        add(ui.group(screenshotRows(s), rowViews), 12);
        label("Login codes", 24);
        add(ui.group(codeRows(s), rowViews), 12);
        label("Camera", 24);
        add(ui.group(ringRows(s), rowViews), 12);
        label("Help", 24);
        addGuideRow(12);
        footer("To send one screenshot, choose Share, then Relay. It replaces what’s on your Mac’s clipboard. Files and photos you share go to your Mac’s Downloads.");
    }

    private List<Ui.Row> deviceRows(State s) {
        List<Ui.Row> rows = new ArrayList<>();
        for (Device d : s.devices) {
            Ui.Row row = d.connected() ? new Ui.Row(R.drawable.ic_mac, Ui.CYAN, Ui.ON_CYAN, d.name(), "Connected")
                    : quiet(R.drawable.ic_mac, d.name(), s.bluetoothOn ? "Not nearby or asleep" : "Turn on Bluetooth to connect");
            if (!s.bluetoothOn) row.onClick(v -> openBluetooth());
            rows.add(row);
        }
        rows.add(new Ui.Row(R.drawable.ic_add, Ui.ORANGE, Ui.ON_ORANGE, "Pair with a different Mac", null).onClick(v -> {
            pairAgain = true;
            show();
        }));
        return rows;
    }

    private List<Ui.Row> fileRows(State s) {
        List<Ui.Row> rows = new ArrayList<>();
        rows.add(new Ui.Row(R.drawable.ic_files, Ui.GREEN, Ui.ON_GREEN, "Received files", "Keep them in your notifications")
                .toggle(s.notices).onClick(v -> {
                    // Android asks once; after that only its own settings can change this.
                    if (!Notices.prepare(this)) startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
                }));
        rows.add(new Ui.Row(R.drawable.ic_direct, Ui.CYAN, Ui.ON_CYAN, "Fast without shared Wi-Fi",
                s.direct ? "Your phone and Mac connect directly" : s.directPermitted ? "Turn on location to use this"
                        : directRefused ? "Allow precise location in Permissions first" : "Android asks for location, which Relay never uses")
                .toggle(s.direct).onClick(v -> {
                    // Android takes a permission back only in its own settings.
                    if (s.direct || directRefused) openAppSettings();
                    else if (s.directPermitted) startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                    else requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 5);
                }));
        rows.add(new Ui.Row(R.drawable.ic_mac, Ui.PURPLE, Ui.ON_PURPLE, "Receive from other Macs", "Macs nearby can ask to send files")
                .toggle(s.guests).onClick(v -> {
                    tick(v, !s.guests);
                    if (ClipService.instance != null) ClipService.instance.guests.setOn(!s.guests);
                    show();
                }));
        if (s.remembersGuests) rows.add(quiet(R.drawable.ic_close, "Forget always accepted Macs", "They have to ask again").onClick(v -> {
            if (ClipService.instance != null) ClipService.instance.guests.forgetAll();
            show();
        }));
        return rows;
    }

    private List<Ui.Row> screenshotRows(State s) {
        return List.of(new Ui.Row(R.drawable.ic_screenshot, Ui.PURPLE, Ui.ON_PURPLE, "New screenshots",
                photosRefused && !s.screenshots ? "Allow photos in Permissions first" : "Copy each one to your Mac")
                .toggle(s.screenshots).onClick(v -> {
                    tick(v, !s.screenshots);
                    toggleScreenshots();
                }));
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
        return List.of(
                new Ui.Row(R.drawable.ic_sms, Ui.BLUE, Ui.ON_BLUE, "Text messages",
                        smsRefused && !s.smsCodes ? "Allow SMS in Permissions first" : "Copy codes to your Mac")
                        .toggle(s.smsCodes).onClick(v -> {
                            tick(v, !s.smsCodes);
                            toggleSms();
                        }),
                new Ui.Row(R.drawable.ic_whatsapp, Ui.WHATSAPP, 0xFFFFFFFF, "WhatsApp",
                        whatsAppNote != null ? whatsAppNote : s.whatsAppCodes || s.whatsAppLinked ? "Copy codes to your Mac"
                                : s.connected ? "Needs notification access. " + (s.ring ? "Only WhatsApp and Clock are read." : "Only WhatsApp is read.") : "Connect to your Mac first")
                        .toggle(s.whatsAppCodes).enabled(canToggle).onClick(v -> {
                            tick(v, !s.whatsAppCodes);
                            toggleWhatsApp();
                        }));
    }

    private List<Ui.Row> ringRows(State s) {
        List<Ui.Row> rows = new ArrayList<>();
        rows.add(new Ui.Row(R.drawable.ic_ring, Ui.ORANGE, Ui.ON_ORANGE, "Around the camera",
                s.ring && !s.whatsAppLinked ? "Spotify and timers need notification access" : "Codes, timers, Spotify and files")
                .toggle(s.ring).onClick(v -> {
                    tick(v, !s.ring);
                    ClipService service = ClipService.instance;
                    if (service == null) return;
                    service.ring.setOn(!s.ring);
                    if (!s.ring && !s.whatsAppLinked && s.connected) setUpWhatsApp(); // asks for the notification access
                    show();
                }));
        // Only until it is allowed; from then on, Android's settings are the place to take it back.
        if (s.ring && !s.sound) rows.add(new Ui.Row(R.drawable.ic_ring_play, Ui.ORANGE, Ui.ON_ORANGE, "Move with the music",
                soundRefused ? "Allow Microphone in Android’s settings" : "Android asks for the microphone. Relay never listens to it.")
                .onClick(v -> {
                    if (soundRefused) openAppSettings();
                    else requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 6);
                }));
        return rows;
    }

    private static void tick(View v, boolean on) {
        v.performHapticFeedback(on ? HapticFeedbackConstants.TOGGLE_ON : HapticFeedbackConstants.TOGGLE_OFF);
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
                        "In Accessibility, choose Relay. This lets it run in the background and notice when you copy text.", v -> openAccessibility()),
                step(step, 3, R.drawable.ic_mac, "Pair with your Mac", s.running && !s.bluetoothOn ? "Turn on Bluetooth first"
                        : "Open Relay on your Mac and keep this screen open. A code will appear on both.", s.bluetoothOn ? null : v -> openBluetooth()));
    }

    private Ui.Row step(int current, int number, int icon, String title, String summary, View.OnClickListener action) {
        if (number < current) return new Ui.Row(R.drawable.ic_check, Ui.GREEN, Ui.ON_GREEN, title, "Done");
        if (number > current) return quiet(icon, title, summary).enabled(false);
        return new Ui.Row(icon, Ui.BLUE, Ui.ON_BLUE, title, summary).onClick(action);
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
            else openAccessibility();
        });
        actions.addView(b);
        if (first) return;
        b.setAlpha(0);
        b.animate().alpha(1).setDuration(300).setInterpolator(Ui.EASE);
    }

    private void showPairAgain(State s) {
        header("Pair with a different Mac", true);
        intro("Open Relay on the other Mac and keep this screen open. A code will appear on both.");
        add(ui.group(pairAgainRows(s), rowViews), 32);
        addGuideRow(24);
    }

    private void addGuideRow(int gapAbove) {
        Ui.Row row = quiet(R.drawable.ic_help, "How to connect", "Step by step, with pictures").onClick(v -> {
            guide = true;
            show();
        });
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
        return List.of(new Ui.Row(R.drawable.ic_mac, Ui.BLUE, Ui.ON_BLUE, "Waiting for the other Mac",
                s.devices.isEmpty() ? null : "This replaces " + s.devices.get(0).name()));
    }

    private Ui.Row quiet(int icon, String title, String summary) {
        return new Ui.Row(icon, ui.color(R.color.secondary_container), ui.color(R.color.on_secondary_container), title, summary);
    }

    private void showCode(String code) {
        header("Compare codes", false);
        intro("Does your Mac show the same code? If it does, confirm here and on your Mac.");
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
        if (matches) pairAgain = false;
        guide = false;
        if (ClipService.instance != null) ClipService.instance.confirmCode(matches);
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
        else requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE}, 1);
    }

    private void openBluetooth() {
        startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
    }

    private void openAccessibility() {
        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private void openAppSettings() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == 2) {
            smsRefused = checkSelfPermission(Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED;
        } else if (request == 6) {
            soundRefused = !Sound.permitted(this);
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

    private void setUpWhatsApp() {
        CompanionDeviceManager companions = getSystemService(CompanionDeviceManager.class);
        ClipService s = ClipService.instance;
        whatsAppNote = null;
        if (s == null || companions == null) return;
        if (!companions.getMyAssociations().isEmpty()) {
            if (!notificationAccess(this)) companions.requestNotificationAccess(new ComponentName(this, CodeListener.class));
            show();
            return;
        }
        whatsAppNote = "Looking for your Mac…";
        show();
        s.link.setMacFindable(true);
        AssociationRequest request = new AssociationRequest.Builder().setSingleDevice(true)
                .addDeviceFilter(new BluetoothLeDeviceFilter.Builder().setScanFilter(new ScanFilter.Builder()
                        .setServiceUuid(new ParcelUuid(UUID.fromString("7B1E0004-5C0A-4B7E-9D43-C11BB21D6E01"))).build()).build())
                .build();
        companions.associate(request, getMainExecutor(), new CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(IntentSender sender) {
                try {
                    startIntentSenderForResult(sender, 3, null, 0, 0, 0);
                } catch (IntentSender.SendIntentException e) {
                    onFailure(e.toString());
                }
            }

            @Override public void onAssociationCreated(AssociationInfo info) {
                Log.i(PhoneLink.TAG, "linked with the Mac");
                if (ClipService.instance != null) ClipService.instance.link.setMacFindable(false);
                setUpWhatsApp();
            }

            @Override public void onFailure(CharSequence error) {
                Log.w(PhoneLink.TAG, "linking failed: " + error);
                if (ClipService.instance != null) ClipService.instance.link.setMacFindable(false);
                whatsAppNote = "Your Mac wasn’t linked. Keep it nearby and try again.";
                show();
            }
        });
    }
}
