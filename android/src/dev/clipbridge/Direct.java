package dev.clipbridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.util.function.IntConsumer;

/**
 * A fast network of this phone's own, for when it shares none with the Mac: Wi-Fi Direct, which a Mac joins like any other
 * Wi-Fi. The phone stays connected to its usual Wi-Fi. Used on the main thread.
 */
final class Direct {
    private static final String TAG = PhoneLink.TAG;
    static final byte MADE = 0, NOT_ALLOWED = 1, WIFI_OFF = 2, FAILED = 3;
    /** It ends by itself when no file has moved for this long, in ms. */
    private static final long IDLE = 30_000;

    interface Answer {
        /** The name and password only with MADE. */
        void is(byte result, String name, String password);
    }

    private final ClipService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable idle = this::endIfIdle;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private String name, password;
    private boolean up, making;
    private long used;

    Direct(ClipService service) {
        this.service = service;
    }

    /** Android ties making a network to the location permission, and to location being on. Relay never asks where the phone is. */
    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean allowed(Context c) {
        return permitted(c) && c.getSystemService(LocationManager.class).isLocationEnabled();
    }

    boolean isUp() {
        return up;
    }

    void make(Answer answer) {
        used = SystemClock.elapsedRealtime();
        if (up) {
            answer.is(MADE, name, password);
            return;
        }
        manager = service.getSystemService(WifiP2pManager.class);
        boolean wifi = service.getSystemService(WifiManager.class).isWifiEnabled();
        if (making || manager == null || !allowed(service) || !wifi) {
            answer.is(!allowed(service) ? NOT_ALLOWED : !wifi ? WIFI_OFF : FAILED, null, null);
            return;
        }
        SharedPreferences prefs = service.prefs();
        // Always the same, so that the Mac has one more known network and not hundreds.
        name = prefs.getString("directName", null);
        password = prefs.getString("directPassword", null);
        if (name == null || password == null) {
            name = "DIRECT-" + random(2) + "-Relay";
            password = random(24);
            prefs.edit().putString("directName", name).putString("directPassword", password).apply();
        }
        making = true;
        long from = used;
        Answer once = (result, n, p) -> {
            if (!making) return;
            making = false;
            up = result == MADE;
            Log.i(TAG, "own network: " + (up ? "made" : "failed") + " after " + (SystemClock.elapsedRealtime() - from) + " ms");
            if (up) main.postDelayed(idle, IDLE);
            else close();
            answer.is(result, n, p);
        };
        try {
            channel = manager.initialize(service, Looper.getMainLooper(), () -> up = false);
            manager.requestGroupInfo(channel, old -> {
                if (old == null) create(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, once);
                // Left from an earlier run. Another app's network stays as it is.
                else if (name.equals(old.getNetworkName())) manager.removeGroup(channel, then(() -> create(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, once), r -> once.is(FAILED, null, null)));
                else once.is(FAILED, null, null);
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "own network: " + e);
            once.is(FAILED, null, null);
        }
    }

    private void create(int band, Answer answer) {
        IntConsumer failed = reason -> {
            Log.w(TAG, "own network, band " + band + ": reason " + reason);
            if (band == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) create(WifiP2pConfig.GROUP_OWNER_BAND_AUTO, answer);
            else answer.is(FAILED, null, null);
        };
        try {
            WifiP2pConfig c = new WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(password)
                    .setGroupOperatingBand(band).enablePersistentMode(false).build();
            manager.createGroup(channel, c, then(() -> look(SystemClock.elapsedRealtime() + 8000, failed, answer), failed));
        } catch (RuntimeException e) {
            Log.w(TAG, "own network: " + e);
            answer.is(FAILED, null, null);
        }
    }

    /** Waits until the network is really there. */
    private void look(long until, IntConsumer failed, Answer answer) {
        if (channel == null) return;
        manager.requestGroupInfo(channel, g -> {
            if (g != null && g.isGroupOwner() && name.equals(g.getNetworkName())) {
                Log.i(TAG, "own network on " + g.getFrequency() + " MHz");
                answer.is(MADE, name, password);
            } else if (SystemClock.elapsedRealtime() > until) failed.accept(-1);
            else main.postDelayed(() -> look(until, failed, answer), 150);
        });
    }

    private static WifiP2pManager.ActionListener then(Runnable ok, IntConsumer failed) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                ok.run();
            }

            @Override public void onFailure(int reason) {
                failed.accept(reason);
            }
        };
    }

    private void endIfIdle() {
        long now = SystemClock.elapsedRealtime();
        if (service.files.isBusy()) used = now;
        if (now - used >= IDLE) end();
        else main.postDelayed(idle, IDLE / 3);
    }

    void end() {
        main.removeCallbacks(idle);
        if (!up) return;
        up = false;
        manager.removeGroup(channel, then(this::close, r -> close()));
        Log.i(TAG, "own network ends");
    }

    private void close() {
        if (channel != null) channel.close();
        channel = null;
    }

    private static String random(int length) {
        String from = "abcdefghjkmnpqrstuvwxyz23456789";
        StringBuilder s = new StringBuilder();
        while (s.length() < length) for (byte b : Crypto.random(16)) {
            int i = b & 31;
            if (i < from.length() && s.length() < length) s.append(from.charAt(i));
        }
        return s.toString();
    }
}
