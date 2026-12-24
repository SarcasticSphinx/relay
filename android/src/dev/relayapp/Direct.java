package dev.relayapp;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntConsumer;

/**
 * A fast network of this phone's own, for when it shares none with the Mac: Wi-Fi Direct, which a Mac joins like any other
 * Wi-Fi. The phone stays connected to its usual Wi-Fi. Used on the main thread.
 */
final class Direct {
    private static final String TAG = PhoneLink.TAG;
    static final byte MADE = 0, NOT_ALLOWED = 1, WIFI_OFF = 2, FAILED = 3, HOTSPOT = 4;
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
    /** Android's name for the network's side of this phone. */
    private volatile String face;
    private boolean up, making;
    /** Another Mac than the paired one uses it. */
    private boolean visited;
    private long used;
    /** How the last try ended. */
    byte last = MADE;

    Direct(ClipService service) {
        this.service = service;
    }

    /**
     * Android ties making a network to the location permission, and to location being on, unless an app is made for a newer Android and
     * says that it doesn't want to know the place. Relay never asks where the phone is.
     */
    static boolean permitted(Context c) {
        for (String p : Edition.nearby(c)) if (!Edition.has(c, p) && !p.equals(Manifest.permission.ACCESS_COARSE_LOCATION)) return false;
        return true;
    }

    static boolean allowed(Context c) {
        return permitted(c) && (!Edition.wantsPlace(c) || c.getSystemService(LocationManager.class).isLocationEnabled());
    }

    /** True if one of these is in the phone's own network. Android always uses the same range for it. A Mac there also has an
     * address of the other kind, sooner. */
    boolean has(String... addresses) {
        for (String a : addresses) if (up && (a.startsWith("192.168.49.") || a.startsWith("fe80:"))) return true;
        return false;
    }

    /** An address that starts with fe80 only means something together with the network it is in. */
    InetAddress find(String address) throws IOException {
        InetAddress a = InetAddress.getByName(address);
        NetworkInterface i = address.startsWith("fe80:") && face != null ? NetworkInterface.getByName(face) : null;
        return i == null ? a : Inet6Address.getByAddress(null, a.getAddress(), i);
    }

    /** For the paired Mac, or for another one, which must not be able to come back later. */
    void make(boolean visitor, Answer tell) {
        Answer answer = (result, n, p) -> {
            last = result;
            tell.is(result, n, p);
        };
        used = SystemClock.elapsedRealtime();
        if (up && !visitor && !visited) {
            answer.is(MADE, name, password);
            return;
        }
        if (up) end();
        manager = service.getSystemService(WifiP2pManager.class);
        boolean wifi = service.getSystemService(WifiManager.class).isWifiEnabled();
        // Other devices may be using this phone's hotspot, which a network of its own could end.
        boolean hotspot = hotspotOn();
        if (making || manager == null || hotspot || !allowed(service) || !wifi) {
            answer.is(hotspot ? HOTSPOT : !allowed(service) ? NOT_ALLOWED : !wifi ? WIFI_OFF : FAILED, null, null);
            return;
        }
        SharedPreferences prefs = service.prefs();
        // Always the same names, because a Mac keeps one password for each.
        String kind = visitor ? "visitor" : "direct";
        name = prefs.getString(kind + "Name", null);
        password = visitor ? random(24) : prefs.getString("directPassword", null);
        if (name == null || password == null) {
            name = "DIRECT-" + random(2) + (visitor ? "-Relay-Files" : "-Relay");
            if (!visitor) password = random(24);
            SharedPreferences.Editor e = prefs.edit().putString(kind + "Name", name);
            (visitor ? e : e.putString("directPassword", password)).apply();
        }
        visited = visitor;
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
                else if (old.isGroupOwner() && old.getNetworkName() != null && old.getNetworkName().matches("DIRECT-..-Relay(-Files)?")) manager.removeGroup(channel, then(() -> create(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, once), r -> once.is(FAILED, null, null)));
                else once.is(FAILED, null, null);
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "own network: " + e);
            once.is(FAILED, null, null);
        }
    }

    /** Files never go over Bluetooth, so what the user can do when the two share no network, after the last try. */
    String advice() {
        return advice(last);
    }

    String advice(byte result) {
        return switch (result) {
            case NOT_ALLOWED -> permitted(service) ? "To move files without a shared Wi-Fi, turn on location in Android’s settings"
                    : "To move files without a shared Wi-Fi, turn on “Fast without shared Wi-Fi” under Files in Relay";
            case WIFI_OFF -> "Turn on Wi-Fi to move files. It doesn’t have to be connected.";
            case HOTSPOT -> "Connect the computer to this phone’s hotspot to move files, or turn the hotspot off";
            default -> "The two couldn’t connect. Join the same Wi-Fi on both and try again.";
        };
    }

    /** Android has no official way to ask. */
    private boolean hotspotOn() {
        try {
            WifiManager wifi = service.getSystemService(WifiManager.class);
            return Boolean.TRUE.equals(WifiManager.class.getMethod("isWifiApEnabled").invoke(wifi));
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "hotspot: " + e);
            return false;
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
                face = g.getInterface();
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

    /** What another Mac has to know, for its session. Waits, so not on the main thread. */
    byte[] forVisitor() {
        CompletableFuture<byte[]> word = new CompletableFuture<>();
        main.post(() -> make(true, (result, n, p) -> word.complete(Crypto.concat(new byte[] {result},
                n == null ? new byte[0] : (n + "\n" + p).getBytes(StandardCharsets.UTF_8)))));
        try {
            return word.get(20, TimeUnit.SECONDS);
        } catch (ExecutionException | InterruptedException | TimeoutException e) {
            return new byte[] {FAILED};
        }
    }

    /** Another Mac is done with it. */
    void endVisit() {
        if (visited) end();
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
