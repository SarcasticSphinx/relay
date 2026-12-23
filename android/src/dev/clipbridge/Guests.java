package dev.clipbridge;

import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Files from Macs this phone is not paired with. Shows this phone to Macs on the same network, only while it is unlocked,
 * and asks the user before anything arrives. The rest is on the main thread, each connection on its own.
 */
final class Guests {
    private static final String TAG = PhoneLink.TAG, TYPE = "_relay-phone._tcp";
    /** How long the user has to answer, and how long a Mac has to wait after a no, in ms. */
    private static final long PATIENCE = 60_000, REST = 30_000;

    private final ClipService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WifiManager.MulticastLock multicast;
    private final Map<InetAddress, Long> declined = new HashMap<>();
    /** What is announced now; null while nothing is. */
    private String shown;
    private ServerSocket door;
    private NsdManager.RegistrationListener listener;
    private int inside;

    Guests(ClipService service) {
        this.service = service;
        multicast = service.getSystemService(WifiManager.class).createMulticastLock("relay:nearby");
        multicast.setReferenceCounted(false);
    }

    boolean isOn() {
        return service.prefs().getBoolean("guests", true);
    }

    void setOn(boolean on) {
        service.prefs().edit().putBoolean("guests", on).apply();
        update();
    }

    /** Macs whose files come without a question. */
    boolean remembers() {
        return !Nearby.kept(service.prefs(), Nearby.SENDERS).isEmpty();
    }

    void forgetAll() {
        service.prefs().edit().remove(Nearby.SENDERS).apply();
    }

    // ---- Being found

    /** Call when something this depends on may have changed. */
    void update() {
        byte[] key = service.loadKey();
        String tag = key == null ? "" : Nearby.ownTag(key), name = service.deviceName();
        String now = isOn() && service.files.unlocked() ? name + "\n" + tag : null;
        if (now == null ? shown == null : now.equals(shown)) return;
        stop();
        if (now == null) return;
        NsdServiceInfo info = new NsdServiceInfo();
        try {
            door = new ServerSocket(0, 8);
            info.setServiceName(shorten(name));
            info.setServiceType(TYPE);
            info.setPort(door.getLocalPort());
            info.setAttribute("id", ownId());
            if (!tag.isEmpty()) info.setAttribute("p", tag);
            listener = new Shown();
            service.getSystemService(NsdManager.class).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "can't be shown to Macs: " + e);
            listener = null;
            stop();
            return;
        }
        shown = now;
        multicast.acquire(); // otherwise the phone may not hear Macs looking for it
        ServerSocket at = door;
        new Thread(() -> welcome(at)).start();
    }

    /** Nobody new can come. Those already here stay. */
    void stop() {
        shown = null;
        multicast.release();
        if (listener != null) try {
            service.getSystemService(NsdManager.class).unregisterService(listener);
        } catch (IllegalArgumentException ignored) { // it never started
        }
        listener = null;
        try {
            if (door != null) door.close();
        } catch (IOException ignored) {
        }
        door = null;
    }

    private static final class Shown implements NsdManager.RegistrationListener {
        @Override public void onServiceRegistered(NsdServiceInfo s) {
            Log.i(TAG, "shown to Macs nearby");
        }

        @Override public void onRegistrationFailed(NsdServiceInfo s, int error) {
            Log.w(TAG, "can't be shown to Macs: " + error);
        }

        @Override public void onServiceUnregistered(NsdServiceInfo s) {}
        @Override public void onUnregistrationFailed(NsdServiceInfo s, int error) {}
    }

    /** The longest name the network allows is 63 bytes. */
    private static String shorten(String s) {
        while (s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 63) s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s;
    }

    /** Random; lets a Mac recognize this phone again under another name or address. */
    private String ownId() {
        SharedPreferences p = service.prefs();
        String id = p.getString("nearbyId", null);
        if (id == null) p.edit().putString("nearbyId", id = HexFormat.of().formatHex(Crypto.random(8))).apply();
        return id;
    }

    // ---- Visitors

    private void welcome(ServerSocket door) {
        while (true) {
            Socket s;
            try {
                s = door.accept();
            } catch (IOException e) {
                return;
            }
            boolean room;
            synchronized (this) {
                room = inside < 4;
                if (room) inside++;
            }
            if (!room) close(s);
            else new Thread(() -> {
                try {
                    if (!meet(s)) close(s);
                } finally {
                    synchronized (this) {
                        inside--;
                    }
                }
            }).start();
        }
    }

    /** True once `Files` has the connection. */
    private boolean meet(Socket s) {
        InetAddress from = s.getInetAddress();
        // Only from the network this phone was found on, not from the internet.
        if (!Files.nextTo(from.getHostAddress())) return false;
        GuestWire w = null;
        try {
            SharedPreferences prefs = service.prefs();
            w = new GuestWire(s, id -> Nearby.keptKey(prefs, Nearby.SENDERS, HexFormat.of().formatHex(id)));
            GuestWire mac = w;
            int answer = !Files.hasRoom(w.size) ? NearbySession.FULL : w.code != null ? ask(w, from)
                    : onMain(() -> !service.files.unlocked() ? NearbySession.LOCKED : service.files.expect(mac) ? NearbySession.ACCEPT : NearbySession.BUSY);
            Log.i(TAG, "another Mac, " + w.count + " files, " + w.size / 1024 + " KB, " + (w.code == null ? "known" : "new") + ", answer " + answer);
            if (answer == 0) return false; // the Mac is gone
            w.answer(answer);
            if (answer > NearbySession.ALWAYS) return false;
            List<NearbySession.Item> files = w.files();
            if (answer == NearbySession.ALWAYS) Nearby.keep(prefs, Nearby.SENDERS, HexFormat.of().formatHex(NearbySession.id(w.keep)), w.mac, w.keep);
            main.post(() -> service.files.receive(mac, files, from.getHostAddress()));
            return true;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            Log.i(TAG, "another Mac: " + e);
            if (w != null) {
                GuestWire gone = w;
                main.post(() -> service.files.forget(gone));
            }
            return false;
        }
    }

    /** Shows the question and waits; 0 when the Mac's user gave up. Not again right after a no. */
    private int ask(GuestWire w, InetAddress from) {
        synchronized (declined) {
            Long no = declined.get(from);
            if (no != null && SystemClock.elapsedRealtime() - no < REST) return NearbySession.BUSY;
        }
        CompletableFuture<Integer> answer = new CompletableFuture<>();
        main.post(() -> service.files.ask(w, answer::complete));
        long end = SystemClock.elapsedRealtime() + PATIENCE;
        while (!answer.isDone()) {
            boolean gone = w.gone(150);
            if (!gone && SystemClock.elapsedRealtime() < end) continue;
            main.post(() -> service.files.forget(w));
            return gone ? 0 : NearbySession.DECLINE;
        }
        int a = answer.join();
        if (a == NearbySession.DECLINE) synchronized (declined) {
            declined.put(from, SystemClock.elapsedRealtime());
        }
        return a;
    }

    private int onMain(java.util.function.IntSupplier what) {
        CompletableFuture<Integer> result = new CompletableFuture<>();
        main.post(() -> result.complete(what.getAsInt()));
        return result.join();
    }

    private static void close(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
