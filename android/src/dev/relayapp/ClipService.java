package dev.relayapp;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.InputMethod;
import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Runs all the time without a notification: Android itself starts an enabled accessibility service at boot and keeps
 * it alive. Android's "copied" pop-up tells it that something was copied.
 */
public class ClipService extends AccessibilityService implements Link.Host, PhoneLink.Listener {
    private static final String TAG = PhoneLink.TAG;
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String[] POPUP_IDS = {"clipboard_ui", "clipboard_preview"};
    /** Android updates this hidden view once per copy, also when it reuses a pop-up that is already showing. */
    private static final String ANNOUNCEMENT = SYSTEM_UI + ":id/clipboard_announcement_live_region";

    /** Set while the service is running; the app's screen runs in the same process. */
    static ClipService instance;
    static Runnable onChange = () -> {};
    static boolean pairingScreenOpen;

    final Link link = new Link(this);
    final Files files = new Files(this);
    Guests guests;
    final Direct direct = new Direct(this);
    Ring ring;
    /** Null where it can’t work, see Packs.fit(). */
    Keyless keyless;
    PhoneLink bluetooth;
    String code;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Integer> checkedWindows = new HashMap<>();
    private ClipboardManager clipboard;
    private WindowManager windows;
    private SharedPreferences prefs;
    private Ringer ringer;
    private int battery = -1;
    private boolean charging;
    private int popupWindow = -1;
    private boolean firstAnnouncement;
    private long closeUntil;
    private long remoteCopyAt = -10000;
    /** On a copy that Relay made itself. */
    private static final String OWN = "dev.relayapp.own";
    private View reader;
    private final Runnable lookAgain = this::lookForPopup;
    private final Runnable readTimeout = this::closeReader;
    private final Runnable popupReused = this::popupReused;
    private final Runnable closePopup = this::closePopup;

    @Override protected void onServiceConnected() {
        clipboard = getSystemService(ClipboardManager.class);
        windows = getSystemService(WindowManager.class);
        prefs = getSharedPreferences("relay", MODE_PRIVATE);
        bluetooth = new PhoneLink(this, this);
        files.start();
        ring = new Ring(this);
        registerReceiver(bluetoothChanged, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        ringer = new Ringer(this, prefs, this::macName, this::statusChanged);
        registerReceiver(batteryChanged, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        IntentFilter screen = new IntentFilter(Intent.ACTION_USER_PRESENT);
        screen.addAction(Intent.ACTION_SCREEN_ON);
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenChanged, screen);
        // Android 12 needs a permission that only Relay has, to keep other apps out.
        if (Old.TWELVE) registerReceiver(notice, new IntentFilter(Notices.CANCEL), "dev.relayapp.OWN", null);
        else registerReceiver(notice, new IntentFilter(Notices.CANCEL), RECEIVER_NOT_EXPORTED);
        // Only the phone itself holds BROADCAST_SMS, so other apps cannot send fake messages here.
        if (!Edition.play(this)) registerReceiver(textMessage, new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
                Manifest.permission.BROADCAST_SMS, null);
        instance = this;
        guests = new Guests(this);
        bluetooth.start();
        guests.update();
        watchTaps();
        watchScreenshots();
        if (Packs.fit()) {
            keyless = new Keyless(this);
            keyless.apply(); // only now, because Android asks onCreateInputMethod() for it in the middle of this, and only once
        }
        stateChanged();
        worker.execute(() -> Targets.update(this));
    }

    @Override public void onDestroy() {
        if (instance == this) {
            instance = null;
            unregisterReceiver(bluetoothChanged);
            unregisterReceiver(batteryChanged);
            if (!Edition.play(this)) unregisterReceiver(textMessage);
            unregisterReceiver(screenChanged);
            unregisterReceiver(notice);
            ringer.stop();
            if (screenshots != null) getContentResolver().unregisterContentObserver(screenshots);
            screenshots = null;
            worker.shutdown();
            guests.stop();
            direct.end();
            files.stop();
            if (keyless != null) keyless.end();
            ring.stop();
            bluetooth.stop();
            closeReader();
            stateChanged();
        }
        super.onDestroy();
    }

    @Override public void onInterrupt() {}

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (ring != null) ring.update(); // turned sideways or back
        if (keyless != null) keyless.update();
    }

    /** Android asks only while Keyless is on. */
    @Override public InputMethod onCreateInputMethod() {
        return keyless == null ? super.onCreateInputMethod() : keyless.typing();
    }

    private final BroadcastReceiver bluetoothChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0);
            if (s == BluetoothAdapter.STATE_ON) bluetooth.start();
            if (s == BluetoothAdapter.STATE_TURNING_OFF || s == BluetoothAdapter.STATE_OFF) bluetooth.stop();
            guests.bluetoothChanged();
            stateChanged();
        }
    };

    /** Files from the Mac wait for the phone to be unlocked, and start once the lock screen has moved away. Other Macs see it only then. */
    private final BroadcastReceiver screenChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                files.hide();
                if (keyless != null) keyless.hide();
                ring.hide();
                guests.update();
            } else main.postDelayed(() -> {
                if (instance != ClipService.this) return;
                files.startReceiving();
                ring.update();
                guests.update();
            }, 350);
        }
    };

    /** The Cancel button in Relay's own notifications. */
    private final BroadcastReceiver notice = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            files.cancel(i.getStringExtra(Notices.FILE));
        }
    };

    // ---- Battery, ringing and login codes

    private final BroadcastReceiver batteryChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            battery = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, scale);
            charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            statusChanged();
            ring.power(charging, battery);
        }
    };

    private void statusChanged() {
        if (battery >= 0) link.setStatus(battery, charging, ringer.ringing());
    }

    @Override public void ring(boolean on) {
        if (on && !wants(MAY_RING)) Log.i(TAG, "not ringing: switched off in Relay");
        else if (on) ringer.start();
        else ringer.stop();
    }

    /** Android delivers messages only after the user allowed it. Neither the message nor the code is stored or logged. */
    private final BroadcastReceiver textMessage = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!sendsCodes() || prefs.getString("key", null) == null) return;
            StringBuilder body = new StringBuilder();
            String from = null;
            for (SmsMessage part : Telephony.Sms.Intents.getMessagesFromIntent(i)) {
                if (part != null && part.getMessageBody() != null) body.append(part.getMessageBody());
                if (part != null && from == null) from = part.getDisplayOriginatingAddress();
            }
            String code = LoginCode.find(body.toString());
            Log.i(TAG, "text message: " + (code == null ? "no login code" : "login code found"));
            if (code == null) return;
            link.sendCode(code);
            ring.code(code, from);
        }
    };

    /** Where a login code would go: the empty text field in use. Null if there is none, or if something is written in it. */
    AccessibilityNodeInfo codeField() {
        AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        return n != null && n.isEditable() && empty(n) ? n : null;
    }

    private static boolean empty(AccessibilityNodeInfo n) {
        return n.isShowingHintText() || n.getText() == null || n.getText().length() == 0;
    }

    /** Types a code into the field in use, or one character into each of a row of small ones. */
    boolean fillIn(String code) {
        AccessibilityNodeInfo n = codeField();
        if (n == null) return false;
        AccessibilityNodeInfo around = n.getParent();
        for (int up = 0; up < 3 && around != null; up++, around = around.getParent()) {
            List<AccessibilityNodeInfo> fields = new ArrayList<>();
            fields(around, fields);
            if (fields.size() < code.length()) continue;
            if (fields.size() > code.length() || !sideBySide(fields)) break;
            boolean all = true;
            for (int i = 0; i < fields.size(); i++) all &= type(fields.get(i), code.substring(i, i + 1));
            return all;
        }
        if (n.getMaxTextLength() > 0 && n.getMaxTextLength() < code.length()) return false;
        return type(n, code);
    }

    /** Small boxes in one row, and not, for example, the fields of a form. */
    private static boolean sideBySide(List<AccessibilityNodeInfo> fields) {
        Rect first = new Rect(), r = new Rect();
        fields.get(0).getBoundsInScreen(first);
        for (AccessibilityNodeInfo f : fields) {
            f.getBoundsInScreen(r);
            if (Math.abs(r.top - first.top) > first.height() / 2 || r.width() > 2 * r.height()) return false;
        }
        return true;
    }

    private static void fields(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> found) {
        if (n.isEditable() && empty(n)) found.add(n);
        for (int i = 0; i < n.getChildCount() && found.size() < 12; i++) if (n.getChild(i) != null) fields(n.getChild(i), found);
    }

    private static boolean type(AccessibilityNodeInfo n, String s) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s);
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }

    /** Marked as sensitive, so that keyboards do not show it and Relay does not send it to the Mac a second time. */
    void copyCode(String code) {
        ClipData c = ClipData.newPlainText("Relay", code);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        c.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(c);
    }

    /** What Keyless could not type. It stays on this phone. */
    void copyWords(String words) {
        ClipData c = ClipData.newPlainText("Relay", words);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(OWN, true);
        c.getDescription().setExtras(extras);
        remoteCopyAt = SystemClock.elapsedRealtime();
        clipboard.setPrimaryClip(c);
        closeUntil = remoteCopyAt + 1500;
    }

    /** Whether the user is in this app at the moment. */
    boolean inFront(String app) {
        AccessibilityNodeInfo root = app == null ? null : getRootInActiveWindow();
        return root != null && app.contentEquals(String.valueOf(root.getPackageName()));
    }

    /** Whether the notifications or the quick settings are over the screen. */
    boolean notificationsOpen() {
        for (AccessibilityWindowInfo w : getWindows()) {
            Rect r = new Rect();
            w.getBoundsInScreen(r);
            if (w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM || r.top != 0 || r.height() < r.width() / 2) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null && SYSTEM_UI.contentEquals(String.valueOf(root.getPackageName()))) return true;
        }
        return false;
    }

    /** Where the clock and the icons after it end at the top of the screen, and where the ones on the right start; null if it is not known. */
    int[] barRoom() {
        for (AccessibilityWindowInfo w : getWindows()) {
            Rect r = new Rect();
            w.getBoundsInScreen(r);
            if (w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM || r.top != 0 || r.height() > r.width() / 4) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null || !SYSTEM_UI.contentEquals(String.valueOf(root.getPackageName()))) continue;
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(SYSTEM_UI + ":id/status_bar");
            if (found.isEmpty()) continue;
            // It has one part on each side of the camera.
            int[] room = {r.left, r.right};
            for (int i = 0; i < found.get(0).getChildCount(); i++) {
                AccessibilityNodeInfo part = found.get(0).getChild(i);
                if (part == null) continue;
                Rect b = new Rect();
                part.getBoundsInScreen(b);
                if (b.isEmpty() || b.width() > r.width() / 2) continue;
                if (b.centerX() < r.centerX()) room[0] = Math.max(room[0], b.right);
                else room[1] = Math.min(room[1], b.left);
            }
            return room;
        }
        return null;
    }

    // ---- What the user agreed to before turning this on (see MainActivity.showAccess)

    static boolean agreed(Context c) {
        return c.getSharedPreferences("relay", MODE_PRIVATE).getBoolean("agreed", false);
    }

    static void agree(Context c) {
        c.getSharedPreferences("relay", MODE_PRIVATE).edit().putBoolean("agreed", true).apply();
    }

    // ---- Switches that are on until the user turns them off

    static final String COPIES_OUT = "copiesOut", COPIES_IN = "copiesIn", MAY_RING = "mayRing";

    boolean wants(String what) {
        return prefs.getBoolean(what, true);
    }

    void setWants(String what, boolean on) {
        prefs.edit().putBoolean(what, on).apply();
    }

    boolean sendsCodes() {
        return prefs.getBoolean("codes", false)
                && checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    void setSendsCodes(boolean on) {
        prefs.edit().putBoolean("codes", on).apply();
    }

    @Override public String deviceName() {
        String name = android.provider.Settings.Global.getString(getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
        return name == null || name.isBlank() ? android.os.Build.MODEL : name;
    }

    @Override public void macName(String name) {
        if (name.equals(macName())) return;
        prefs.edit().putString("macName", name).apply();
        Targets.update(this);
        stateChanged();
    }

    /** Hungry Void works without one. */
    static boolean paired(Context c) {
        return c.getSharedPreferences("relay", MODE_PRIVATE).getString("key", null) != null;
    }

    /** Whether it is switched on in Android's settings. It may still not run, if the phone ended it. */
    static boolean switchedOn(Context c) {
        String all = android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        ComponentName own = new ComponentName(c, ClipService.class);
        if (all != null) for (String s : all.split(":")) if (own.equals(ComponentName.unflattenFromString(s))) return true;
        return false;
    }

    /** The paired Mac's name; kept so it also shows while the Mac is away. */
    String macName() {
        return prefs.getString("macName", "Your computer");
    }

    boolean sendsWhatsAppCodes() {
        return prefs.getBoolean("whatsapp", false);
    }

    void setSendsWhatsAppCodes(boolean on) {
        prefs.edit().putBoolean("whatsapp", on).apply();
    }

    // ---- Noticing a copy on the phone

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (keyless != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) keyless.update();
        if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            if (getPackageName().contentEquals(String.valueOf(e.getPackageName()))) return;
            if (!saysCopy(e.getContentDescription()) && e.getText().stream().noneMatch(this::saysCopy)) return;
            main.removeCallbacks(tappedCopy);
            main.postDelayed(tappedCopy, 200); // some apps take a moment
            return;
        }
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (popupWindow == -1 || e.getWindowId() != popupWindow
                    || (e.getContentChangeTypes() & AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION) == 0) return;
            AccessibilityNodeInfo source = e.getSource();
            if (source == null || !ANNOUNCEMENT.equals(source.getViewIdResourceName())) return;
            main.removeCallbacks(popupReused);
            main.postDelayed(popupReused, 60);
            return;
        }
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                && (e.getWindowChanges() & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED)) == 0)
            return;
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !SYSTEM_UI.contentEquals(String.valueOf(e.getPackageName())))
            return;
        lookForPopup();
    }

    /** Android 12 shows no pop-up for a copy, so there it is the tap on a button for that. */
    private void watchTaps() {
        AccessibilityServiceInfo info = getServiceInfo();
        if (!Old.TWELVE || info == null) return;
        info.eventTypes |= AccessibilityEvent.TYPE_VIEW_CLICKED;
        setServiceInfo(info);
    }

    private final Runnable tappedCopy = this::copied;
    /** When what was read last had been copied. */
    private long readCopy;

    private boolean saysCopy(CharSequence label) {
        if (label == null || label.length() > 40) return false;
        String s = label.toString().trim().toLowerCase(Locale.ROOT), copy = getString(android.R.string.copy).toLowerCase(Locale.ROOT);
        return s.equals(getString(android.R.string.cut).toLowerCase(Locale.ROOT)) || s.equals("cut") || s.contains(copy) || s.matches("(.*\\W)?copy(\\W.*)?");
    }

    private void lookForPopup() {
        List<AccessibilityWindowInfo> all = getWindows();
        Map<Integer, Integer> present = new HashMap<>();
        boolean retry = false, popupVisible = false;
        for (AccessibilityWindowInfo w : all) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
            int id = w.getId(), tries = checkedWindows.getOrDefault(id, 0);
            if (id == popupWindow) popupVisible = true;
            if (id != popupWindow && tries < 3) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null && isPopup(root)) {
                    popupWindow = id;
                    popupVisible = true;
                    popupAppeared(root);
                }
                tries++;
                retry |= tries < 3;
            }
            present.put(id, tries);
        }
        if (!popupVisible && popupWindow != -1) {
            popupWindow = -1;
            main.removeCallbacks(closePopup);
            watchPopupContent(false);
        }
        checkedWindows.clear();
        checkedWindows.putAll(present);
        if (retry) {
            main.removeCallbacks(lookAgain);
            main.postDelayed(lookAgain, 120);
        }
    }

    private static boolean isPopup(AccessibilityNodeInfo root) {
        if (!SYSTEM_UI.contentEquals(String.valueOf(root.getPackageName()))) return false;
        return !find(root, POPUP_IDS[0]).isEmpty() || !find(root, POPUP_IDS[1]).isEmpty();
    }

    private static List<AccessibilityNodeInfo> find(AccessibilityNodeInfo root, String id) {
        return root.findAccessibilityNodeInfosByViewId(SYSTEM_UI + ":id/" + id);
    }

    private void popupAppeared(AccessibilityNodeInfo root) {
        firstAnnouncement = true;
        watchPopupContent(true);
        copied();
    }

    private void popupReused() {
        // The first announcement belongs to the copy that opened the pop-up, which is already handled.
        if (firstAnnouncement) firstAnnouncement = false;
        else copied();
    }

    private void copied() {
        if (SystemClock.elapsedRealtime() - remoteCopyAt < 1500) closePopup(); // our own copy from the Mac
        else {
            boolean sends = wants(COPIES_OUT) && prefs.getString("key", null) != null;
            if (!wants(COPIES_OUT)) link.keptCopy();
            if (sends || ring.wantsCopies()) look(sends, true);
        }
    }

    /** Android tells the user each time an app reads the clipboard, but not when its own preview is enough. */
    private void look(boolean sends, boolean again) {
        String text = previewed();
        if (text != null) {
            Log.i(TAG, "saw copy: " + (text.isEmpty() ? "no text" : text.length() + " characters"));
            take(text, sends);
        } else if (again && popupWindow != -1) main.postDelayed(() -> look(sends, false), 150);
        else readClipboard(sends);
    }

    private void take(String text, boolean sends) {
        if (sends) link.localCopy(text);
        ring.copied(text, false);
    }

    /** As much as the pop-up shows of a copy. */
    private static final int PREVIEW = 500;

    /** The whole text in the pop-up; empty if it is a picture or a secret, and null if the pop-up does not tell. */
    private String previewed() {
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getId() != popupWindow) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) return null;
            for (AccessibilityNodeInfo n : find(root, "text_preview")) {
                if (!n.refresh() || !n.isVisibleToUser() || n.getText() == null) continue;
                String s = n.getText().toString();
                return s.isEmpty() || s.length() >= PREVIEW || s.equals(copiedWord()) ? null : s;
            }
            for (String id : new String[] {"hidden_preview", "image_preview"})
                for (AccessibilityNodeInfo n : find(root, id)) if (n.isVisibleToUser()) return "";
        }
        return null;
    }

    /** What the pop-up says instead of something that it cannot show. */
    private String copiedWord() {
        try {
            android.content.res.Resources r = getPackageManager().getResourcesForApplication(SYSTEM_UI);
            int id = r.getIdentifier("clipboard_overlay_text_copied", "string", SYSTEM_UI);
            return id == 0 ? "Copied" : r.getString(id);
        } catch (PackageManager.NameNotFoundException | android.content.res.Resources.NotFoundException e) {
            return "Copied";
        }
    }

    /** Listens for changes inside windows only while the pop-up is showing. */
    private void watchPopupContent(boolean on) {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        if (on) info.eventTypes |= AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        else info.eventTypes &= ~AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        setServiceInfo(info);
    }

    /**
     * Hides the pop-up for text from the Mac, using Android's "close pop-ups" broadcast. Android accepts that from an
     * accessibility service only if the app targets Android 11 or older, hence targetSdkVersion 30 in the manifest. Relay from
     * Google Play can't, so it taps the pop-up's own button for that. Android 17 has none, and no other way was found: there, the
     * pop-up goes away by itself after a few seconds.
     */
    @SuppressWarnings("deprecation")
    private void closePopup() {
        main.removeCallbacks(closePopup);
        if (popupWindow != -1 && Edition.play(this)) {
            for (AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo root = w.getId() == popupWindow ? w.getRoot() : null;
                if (root == null) continue;
                for (AccessibilityNodeInfo n : find(root, "dismiss_button")) if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.i(TAG, "tapped the pop-up away");
                    return;
                }
            }
        } else if (popupWindow != -1) {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (!w.isFocused() || w.getId() == popupWindow) continue;
                AccessibilityNodeInfo root = w.getRoot();
                // The broadcast would also close the notification shade or power menu, so leave those alone.
                if (root != null && SYSTEM_UI.contentEquals(String.valueOf(root.getPackageName()))) return;
            }
            try {
                sendBroadcast(new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
                Log.i(TAG, "asked Android to hide the pop-up");
            } catch (SecurityException e) {
                Log.w(TAG, "not allowed to hide the pop-up");
                return;
            }
        }
        if (SystemClock.elapsedRealtime() < closeUntil) main.postDelayed(closePopup, 150);
    }

    // ---- Reading it. Android only lets the focused app read, so an invisible 1-pixel window takes focus for a moment.

    /** Hungry Void looks at it on this phone; only with `sends` does it go to the Mac. */
    private void readClipboard(boolean sends) {
        if (reader != null) return;
        reader = new View(this) {
            @Override public void onWindowFocusChanged(boolean focused) {
                if (!focused || reader != this) return;
                String text = currentText();
                main.post(readTimeout);
                Log.i(TAG, "read copy: " + (text == null ? "no text" : text.length() + " characters"));
                take(text, sends);
            }
        };
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        windows.addView(reader, p);
        main.postDelayed(readTimeout, 700);
    }

    private void closeReader() {
        main.removeCallbacks(readTimeout);
        if (reader == null) return;
        View v = reader;
        reader = null;
        windows.removeViewImmediate(v);
    }

    private String currentText() {
        if (Old.TWELVE) {
            // Android tells the user about reading it, so not for nothing. Something older was not copied by this tap.
            ClipDescription d = clipboard.getPrimaryClipDescription();
            if (d == null || d.getTimestamp() == readCopy || Math.abs(System.currentTimeMillis() - d.getTimestamp()) > 5000) return null;
            readCopy = d.getTimestamp();
        }
        ClipData c = clipboard.getPrimaryClip();
        if (c == null || c.getItemCount() == 0) return null;
        PersistableBundle extras = c.getDescription().getExtras();
        if (extras != null && (extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) || extras.getBoolean(OWN))) return null;
        CharSequence t = c.getItemAt(0).getText();
        return t == null ? null : t.toString();
    }

    // ---- Pictures. Shared ones and new screenshots go to the Mac, the Mac's go on this phone's clipboard.

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ContentObserver screenshots;
    private long newestScreenshot;
    private final Runnable lookForScreenshot = () -> worker.execute(this::sendNewScreenshot);

    /** Reads a picture and sends it; `done` runs on the main thread with whether that worked.
     * With `file`, only once that is over. */
    void sendPicture(Uri uri, Files.Item file, Consumer<Boolean> done) {
        long from = System.currentTimeMillis();
        if (file == null) bluetooth.hurry();
        worker.execute(() -> {
            byte[] picture = Pictures.shrink(getContentResolver(), uri);
            main.post(() -> {
                Runnable share = () -> {
                    // Unless something else was copied since.
                    if (file == null || link.age() > System.currentTimeMillis() - from) link.share(null, picture);
                };
                if (picture != null && file != null && !file.over) file.then = share;
                else if (picture != null && (file == null || !file.cancelled)) share.run();
                done.accept(picture != null);
            });
        });
    }

    static boolean photosAllowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    boolean sendsScreenshots() {
        return prefs.getBoolean("screenshots", false) && photosAllowed(this);
    }

    void setSendsScreenshots(boolean on) {
        prefs.edit().putBoolean("screenshots", on).apply();
        watchScreenshots();
    }

    /** Listens for new pictures only while the switch is on. */
    void watchScreenshots() {
        boolean on = sendsScreenshots();
        if (on == (screenshots != null)) return;
        if (!on) {
            getContentResolver().unregisterContentObserver(screenshots);
            screenshots = null;
            return;
        }
        newestScreenshot = Long.MAX_VALUE; // until the ones that already exist are known
        worker.execute(() -> newestScreenshot = Pictures.newestScreenshot(getContentResolver(), 0));
        screenshots = new ContentObserver(main) {
            @Override public void onChange(boolean self) {
                main.removeCallbacks(lookForScreenshot);
                main.postDelayed(lookForScreenshot, 250);
            }
        };
        getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, screenshots);
    }

    private void sendNewScreenshot() {
        if (!sendsScreenshots() || prefs.getString("key", null) == null) return;
        long id = Pictures.newestScreenshot(getContentResolver(), newestScreenshot);
        if (id <= newestScreenshot) return;
        newestScreenshot = id;
        main.post(() -> bluetooth.hurry());
        byte[] picture = Pictures.shrink(getContentResolver(), ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
        Log.i(TAG, "new screenshot: " + (picture == null ? "could not be read" : picture.length / 1024 + " KB"));
        if (picture != null) main.post(() -> link.localPicture(picture));
    }

    @Override public void applyPicture(byte[] picture) {
        if (!wants(COPIES_IN)) return;
        worker.execute(() -> {
            Uri uri = Pictures.save(this, picture);
            main.post(() -> {
                if (uri == null) return;
                setFromMac(ClipData.newUri(getContentResolver(), "Relay", uri));
                Log.i(TAG, "set picture from the Mac: " + picture.length / 1024 + " KB");
            });
        });
    }

    /** Nothing on the phone shows that something shared is on the computer's clipboard, so say so, if that is soon. */
    void tellWhenCopied() {
        tellUntil = SystemClock.elapsedRealtime() + 30_000;
    }

    private long tellUntil;

    @Override public void copyDelivered() {
        if (SystemClock.elapsedRealtime() < tellUntil) android.widget.Toast.makeText(this, "Copied to " + macName() + ". Paste it there.", android.widget.Toast.LENGTH_LONG).show();
        tellUntil = 0;
    }

    @Override public void pictureDelivered(int bytes, long millis) {
        Log.i(TAG, "picture delivered: " + bytes / 1024 + " KB in " + millis + " ms");
    }

    // ---- Link.Host and PhoneLink.Listener

    @Override public void onRoom() {
        link.sendMore();
    }

    @Override public void onFileMessage(byte type, byte[] body) {
        files.onMessage(type, body);
    }

    /** Opens files that another app shares; `done` runs on the main thread with those that could be opened. */
    void openFiles(List<Uri> uris, Consumer<List<Files.Item>> done) {
        worker.execute(() -> {
            List<Files.Item> all = new ArrayList<>();
            for (Uri u : uris) {
                Files.Item f = files.open(u);
                if (f != null) all.add(f);
            }
            main.post(() -> done.accept(all));
        });
    }

    SharedPreferences prefs() {
        return prefs;
    }

    @Override public void onMessage(byte[] message) {
        link.onMessage(message);
    }

    @Override public void onCalm() {
        stateChanged();
    }

    @Override public void onDisconnected() {
        link.disconnected();
        files.disconnected();
    }

    @Override public void send(byte[] message) {
        bluetooth.send(message);
    }

    @Override public void applyClip(String text) {
        if (!wants(COPIES_IN)) return;
        setFromMac(ClipData.newPlainText("Relay", text));
        Log.i(TAG, "set copy from the Mac: " + text.length() + " characters");
        // Not what was copied long ago, while the phone was away.
        if (link.age() < 15_000) ring.copied(text, true);
    }

    private void setFromMac(ClipData c) {
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE, true);
        c.getDescription().setExtras(extras);
        remoteCopyAt = SystemClock.elapsedRealtime();
        clipboard.setPrimaryClip(c);
        closeUntil = remoteCopyAt + 1500;
    }

    @Override public byte[] loadKey() {
        String k = prefs.getString("key", null);
        return k == null ? null : Base64.decode(k, Base64.NO_WRAP);
    }

    @Override public void saveKey(byte[] key) {
        prefs.edit().putString("key", Base64.encodeToString(key, Base64.NO_WRAP)).remove("macName").commit();
        Targets.update(this);
        guests.update();
    }

    void confirmCode(boolean matches) {
        link.confirmPairing(matches);
    }

    @Override public boolean pairingAllowed() {
        return pairingScreenOpen;
    }

    @Override public void showCode(String code) {
        this.code = code;
        onChange.run();
    }

    @Override public void stateChanged() {
        onChange.run();
    }
}
