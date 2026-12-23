package dev.clipbridge;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Tries Relay's own connection with a Windows PC. Keeps nothing: closing the app forgets the PC. */
public final class TestActivity extends Activity implements PhoneLink.Listener, Link.Host {
    private static final int BLUE = 0xff1f5eff, SPEED_BYTES = 1 << 20;

    private final Link link = new Link(this);
    private PhoneLink bluetooth;
    private byte[] key;
    private TextView state, detail, code, got, yes, no, send, speed;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setBackgroundColor(0xff111318);
        page.setPadding(dp(28), dp(48), dp(28), dp(48));
        state = text(page, 26, Color.WHITE);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        detail = text(page, 16, 0xffb8bcc8);
        code = text(page, 48, Color.WHITE);
        yes = button(page, "Same code", BLUE, () -> link.confirmPairing(true));
        no = button(page, "Different", 0xff2b2e36, () -> link.confirmPairing(false));
        send = button(page, "Send what I copied", BLUE, this::sendCopied);
        speed = button(page, "Speed test (1 MB)", 0xff2b2e36, this::speedTest);
        got = text(page, 16, 0xffb8bcc8);
        setContentView(page);
        showCode(null);
        bluetooth = new PhoneLink(this, this);
        if (PhoneLink.permitted(this)) begin();
        else requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE}, 1);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        begin();
    }

    private void begin() {
        bluetooth.start();
        stateChanged();
    }

    @Override protected void onResume() {
        super.onResume();
        if (PhoneLink.permitted(this)) begin(); // Bluetooth may have been turned on meanwhile
    }

    @Override protected void onDestroy() {
        bluetooth.stop();
        super.onDestroy();
    }

    private void sendCopied() {
        ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence copied = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(this);
        if (copied == null || copied.length() == 0) {
            got.setText("Copy some text first.");
            return;
        }
        link.share(copied.toString(), null);
        got.setText("Sent " + copied.length() + " characters. Paste them on the PC.");
    }

    private void speedTest() {
        got.setText("Sending 1 MB…");
        bluetooth.hurry();
        link.share(null, Crypto.random(SPEED_BYTES));
    }

    // From the connection

    @Override public void onMessage(byte[] message) { link.onMessage(message); }
    @Override public void onDisconnected() { link.disconnected(); }
    @Override public void onRoom() { if (link.sendMore()) bluetooth.hurry(); }

    // From the protocol

    @Override public void send(byte[] message) { bluetooth.send(message); }
    @Override public byte[] loadKey() { return key; }
    @Override public void saveKey(byte[] k) { key = k; }
    @Override public boolean pairingAllowed() { return true; }
    @Override public String deviceName() { return Build.MODEL; }
    @Override public void macName(String name) { detail.setText("Encrypted, with " + name); }
    @Override public void applyPicture(byte[] picture) {}
    @Override public void onFileMessage(byte type, byte[] body) {}
    @Override public void ring(boolean on) {}

    @Override public void applyClip(String text) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Relay Test", text));
        got.setText("From the PC, ready to paste:\n\n" + (text.length() > 300 ? text.substring(0, 300) + "…" : text));
    }

    @Override public void pictureDelivered(int bytes, long millis) {
        got.setText(String.format(java.util.Locale.ROOT, "1 MB arrived in %.1f seconds (%d KB/s).", millis / 1000.0, bytes / Math.max(1, millis)));
    }

    @Override public void showCode(String c) {
        code.setText(c == null ? "" : c.substring(0, 3) + " " + c.substring(3));
        for (View v : new View[] {code, yes, no}) v.setVisibility(c == null ? View.GONE : View.VISIBLE);
        if (c != null) {
            state.setText("Same code on the PC?");
            detail.setText("Answer on both.");
        } else if (bluetooth != null) stateChanged();
    }

    @Override public void stateChanged() {
        boolean on = link.isSecure();
        send.setVisibility(on ? View.VISIBLE : View.GONE);
        speed.setVisibility(on ? View.VISIBLE : View.GONE);
        if (code.getVisibility() == View.VISIBLE) return;
        state.setText(on ? "Connected" : "Waiting for the PC");
        if (on) return;
        detail.setText(!PhoneLink.permitted(this) ? "Allow Nearby devices for Relay Test in Settings."
                : !bluetooth.bluetoothOn() ? "Turn on Bluetooth, then come back here." : "Start RelayTest.exe there and keep this open.");
    }

    // Looks

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private TextView text(LinearLayout page, int size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(14);
        page.addView(t, p);
        return t;
    }

    private TextView button(LinearLayout page, String label, int color, Runnable action) {
        TextView t = text(page, 17, Color.WHITE);
        t.setText(label);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(color);
        pill.setCornerRadius(dp(28));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), pill, null));
        t.getLayoutParams().height = dp(56);
        t.setOnClickListener(v -> action.run());
        return t;
    }
}
