package dev.clipbridge;

import android.app.KeyguardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import android.webkit.MimeTypeMap;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sends files to the paired Mac and saves the Mac's in Downloads, without asking. Files go straight over the shared
 * network; small ones go over Bluetooth when there is none. The Mac's wait until this phone is unlocked. Everything
 * here runs on the main thread except the work.
 */
final class Files {
    private static final String TAG = PhoneLink.TAG;
    static final int MAX_BLUETOOTH = 3 << 20;
    private static final byte RECEIVED = 1, FAILED = 2, NO_NETWORK = 3, LOCKED = 4, FULL = 5;
    /** Left free on the phone after a file has arrived. */
    private static final long SPARE = 200 << 20;

    /** One file on its way, in either direction. */
    private static final class Item {
        byte[] id, key;
        String name;
        long size, started = System.currentTimeMillis();
        ParcelFileDescriptor source;
        /** Over Bluetooth: what is left to send. */
        ByteBuffer parts;
        /** Receiving. */
        Uri row;
        OutputStream out;
        long got;
        boolean busy, over, showing;
        volatile boolean full;
        /** Receiving: where the Mac listens, once it has said so. */
        int port;
        String[] addresses;
    }

    private final ClipService service;
    private volatile Popup popup;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sending = Executors.newSingleThreadExecutor(), receiving = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private Item outgoing, incoming;
    private final Runnable noAnswer = () -> {
        if (outgoing != null && !outgoing.busy) finishSending(outgoing, "Your Mac didn’t answer. Try again.");
    };

    Files(ClipService service) {
        this.service = service;
    }

    // ---- Phone to Mac

    /** Opens the file now, while the sharing app still allows it. Call from a background thread. */
    boolean add(Uri uri) {
        ContentResolver from = service.getContentResolver();
        Item f = new Item();
        String name = null;
        try (Cursor c = from.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "file name: " + e.getClass().getSimpleName());
        }
        try {
            f.source = from.openFileDescriptor(uri, "r");
            if (f.source == null) return false;
            f.size = f.source.getStatSize();
            if (f.size < 0) copyFirst(f); // some apps hand over a stream of unknown length
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "file: " + e.getClass().getSimpleName());
            return false;
        }
        f.name = FileWire.safeName(name == null ? uri.getLastPathSegment() : name);
        if (f.name.indexOf('.') < 0) {
            String ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(from.getType(uri));
            if (ending != null) f.name += "." + ending;
        }
        f.id = Crypto.random(4);
        f.key = Crypto.random(32);
        main.post(() -> {
            queue.add(f);
            next();
        });
        return true;
    }

    private void copyFirst(Item f) throws IOException {
        File copy = File.createTempFile("share", null, service.getCacheDir());
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(f.source); OutputStream out = new FileOutputStream(copy)) {
            in.transferTo(out);
        } finally {
            f.source = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY);
            copy.delete(); // stays readable until closed
        }
        f.size = f.source.getStatSize();
    }

    private void next() {
        if (outgoing != null || queue.isEmpty()) return;
        Item f = outgoing = queue.remove();
        f.started = System.currentTimeMillis();
        byte[] name = f.name.getBytes(StandardCharsets.UTF_8);
        if (!service.link.sendFileMessage(Link.IN_FILE, ByteBuffer.allocate(44 + name.length).put(f.id).putLong(f.size).put(f.key).put(name).array())) {
            finishSending(f, service.macName() + " isn’t nearby. Try again when it’s connected.");
            return;
        }
        show(f, "To " + service.macName());
        main.postDelayed(noAnswer, 60000); // the Mac may first ask its user about the Downloads folder
    }

    private void send(Item f, int port, String[] addresses) {
        f.busy = true;
        sending.execute(() -> {
            boolean connected = false;
            try (Awake awake = new Awake(); Socket s = connect(addresses, port)) {
                connected = s != null;
                if (s != null) FileWire.put(s, f.id, f.key, new FileInputStream(f.source.getFileDescriptor()), f.size, n -> moved(f, n));
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "sending file: " + e);
                main.post(() -> finishSending(f, "Couldn’t send " + f.name + ". Try again."));
                return;
            }
            if (connected) {
                main.post(() -> finishSending(f, null));
                return;
            }
            if (f.size > MAX_BLUETOOTH) {
                main.post(() -> finishSending(f, "Connect your phone and Mac to the same Wi-Fi to send " + f.name));
                return;
            }
            try {
                byte[] all = new FileInputStream(f.source.getFileDescriptor()).readAllBytes();
                main.post(() -> {
                    f.size = all.length;
                    f.parts = ByteBuffer.wrap(all);
                    sendMore();
                });
            } catch (IOException e) {
                main.post(() -> finishSending(f, "Couldn’t send " + f.name + ". Try again."));
            }
        });
    }

    /** Over Bluetooth: the next part. Called whenever there is room. */
    void sendMore() {
        Item f = outgoing;
        if (f == null || f.parts == null || f.over) return;
        int n = Math.min(Link.PART_BYTES, f.parts.remaining());
        if (n == 0 && f.size > 0 || f.got < 0) return;
        if (n == 0) f.got = -1; // an empty file is one empty part
        byte[] part = Arrays.copyOf(f.id, 4 + n);
        f.parts.get(part, 4, n);
        moved(f, f.parts.position());
        if (!service.link.sendFileMessage(Link.IN_FILE_PART, part)) finishSending(f, "Couldn’t send " + f.name + ". Try again.");
    }

    private void finishSending(Item f, String problem) {
        if (f.over) return;
        f.over = true;
        main.removeCallbacks(noAnswer);
        try {
            f.source.close();
        } catch (IOException ignored) {
        }
        long ms = System.currentTimeMillis() - f.started;
        Log.i(TAG, "file to the Mac: " + (problem == null ? "sent" : "not sent") + ", " + f.size / 1024 + " KB in " + ms + " ms"
                + (f.parts == null ? "" : " over Bluetooth"));
        if (problem != null) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, FAILED));
        if (problem == null) popup().finish(f, "Sent to " + service.macName());
        else problem(problem);
        if (outgoing == f) outgoing = null;
        next();
    }

    // ---- Mac to phone

    private void offered(ByteBuffer b) {
        Item f = new Item();
        b.get(f.id = new byte[4]);
        f.size = b.getLong();
        b.get(f.key = new byte[32]);
        byte[] name = new byte[b.remaining()];
        b.get(name);
        f.name = FileWire.safeName(new String(name, StandardCharsets.UTF_8));
        if (f.size < 0) return;
        if (incoming != null) finishReceiving(incoming, false);
        incoming = f;
        if (!unlocked()) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, LOCKED));
    }

    /** Starts the Mac's file, or leaves it for when the phone is unlocked. */
    void startReceiving() {
        Item f = incoming;
        if (f != null && !f.busy && f.port > 0 && unlocked()) receive(f, f.port, f.addresses);
    }

    private boolean unlocked() {
        return service.getSystemService(PowerManager.class).isInteractive()
                && !service.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private void receive(Item f, int port, String[] addresses) {
        f.busy = true;
        f.started = System.currentTimeMillis();
        show(f, "From " + service.macName());
        receiving.execute(() -> {
            try (Awake awake = new Awake(); Socket s = connect(addresses, port)) {
                if (s == null) {
                    main.post(() -> {
                        f.busy = false;
                        f.port = 0;
                        service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, NO_NETWORK));
                    });
                    return;
                }
                f.full = new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes() - SPARE < f.size;
                if (f.full) throw new IOException("not enough space");
                open(f);
                FileWire.get(s, f.id, f.key, f.out, f.size, () -> publish(f), n -> moved(f, n));
                main.post(() -> finishReceiving(f, true));
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "receiving file: " + e);
                main.post(() -> finishReceiving(f, false));
            }
        });
    }

    private void part(Item f, byte[] bytes) {
        receiving.execute(() -> {
            try {
                if (f.over) return;
                if (f.out == null) open(f);
                f.got += bytes.length;
                if (f.got > f.size) throw new IOException("wrong size");
                f.out.write(bytes);
                moved(f, f.got);
                if (f.got < f.size) return;
                publish(f);
                main.post(() -> {
                    service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, RECEIVED));
                    finishReceiving(f, true);
                });
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "receiving file: " + e);
                main.post(() -> finishReceiving(f, false));
            }
        });
    }

    /** Android shows a file in Downloads only once it is complete, and picks another name if this one is taken. */
    private void open(Item f) throws IOException {
        ContentValues v = new ContentValues();
        int dot = f.name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.name.substring(dot + 1).toLowerCase(Locale.ROOT));
        v.put(MediaStore.Downloads.DISPLAY_NAME, f.name);
        v.put(MediaStore.Downloads.MIME_TYPE, type == null ? "application/octet-stream" : type);
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        f.row = service.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        f.out = f.row == null ? null : service.getContentResolver().openOutputStream(f.row);
        if (f.out == null) throw new IOException("can't save in Downloads");
    }

    private void publish(Item f) throws IOException {
        f.out.close();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.IS_PENDING, 0);
        if (service.getContentResolver().update(f.row, v, null, null) != 1) throw new IOException("can't save in Downloads");
        f.row = null;
    }

    private void finishReceiving(Item f, boolean ok) {
        if (f.over) return;
        f.over = true;
        if (incoming == f) incoming = null;
        Log.i(TAG, "file from the Mac: " + (ok ? "saved" : "failed") + ", " + f.size / 1024 + " KB in " + (System.currentTimeMillis() - f.started) + " ms"
                + (f.got > 0 ? " over Bluetooth" : ""));
        if (ok) {
            popup().finish(f, "Saved to Downloads");
            return;
        }
        if (f.showing) problem(f.full ? "There isn’t enough space on this phone for " + f.name : "Couldn’t receive " + f.name + ". Try again.");
        service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, f.full ? FULL : FAILED));
        receiving.execute(() -> {
            try {
                if (f.out != null) f.out.close();
            } catch (IOException ignored) {
            }
            if (f.row != null) service.getContentResolver().delete(f.row, null, null);
        });
    }

    // ---- Messages from the Mac

    void onMessage(byte type, byte[] body) {
        ByteBuffer b = ByteBuffer.wrap(body);
        if (type == Link.IN_FILE) {
            if (body.length >= 44) offered(b);
            return;
        }
        byte[] id = Arrays.copyOf(body, 4);
        Item out = outgoing != null && Arrays.equals(outgoing.id, id) ? outgoing : null;
        Item in = incoming != null && Arrays.equals(incoming.id, id) ? incoming : null;
        b.position(4);
        if (type == Link.IN_WHERE) {
            int port = b.getShort() & 0xffff;
            String[] addresses = new String(body, 6, body.length - 6, StandardCharsets.UTF_8).split(",");
            if (out != null && !out.busy) send(out, port, addresses);
            else if (in != null && !in.busy) {
                in.port = port;
                in.addresses = addresses;
                startReceiving();
            }
        } else if (type == Link.IN_FILE_PART) {
            if (in != null) part(in, Arrays.copyOfRange(body, 4, body.length));
        } else if (type == Link.IN_FILE_RESULT) {
            byte r = b.get();
            if (out != null && (r == FAILED || r == FULL || out.parts != null))
                finishSending(out, r == RECEIVED ? null : r == FULL ? "There isn’t enough space on your Mac for " + out.name : "Your Mac couldn’t save " + out.name);
            if (in != null && r == FAILED && !in.busy) finishReceiving(in, false);
        }
    }

    /** Bluetooth is gone. A direct transfer that has started carries on without it. */
    void disconnected() {
        if (outgoing != null && (!outgoing.busy || outgoing.parts != null)) finishSending(outgoing, "Couldn’t send " + outgoing.name + ". Try again.");
        if (incoming != null && !incoming.busy) finishReceiving(incoming, false);
    }

    void stop() {
        hide();
        sending.shutdownNow();
        receiving.shutdownNow();
    }

    private static byte[] result(Item f, byte r) {
        return Crypto.concat(f.id, new byte[] {r});
    }

    // ---- The card at the top of the screen. A locked phone shows nothing.

    private Popup popup() {
        if (popup == null) popup = new Popup(service);
        return popup;
    }

    private void show(Item f, String where) {
        if (!unlocked()) return;
        f.showing = true;
        popup().start(f, f.name, where, f.size);
    }

    /** Called from the threads that do the work. */
    private void moved(Item f, long bytes) {
        Popup p = popup;
        if (p != null) p.progress(f, bytes);
    }

    private void problem(String s) {
        if (unlocked()) popup().problem(s);
    }

    /** The screen went off. */
    void hide() {
        if (popup != null) popup.close();
    }

    // ---- Reaching the Mac

    /** Null when no address of the Mac answers, for example on different networks. */
    private Socket connect(String[] addresses, int port) {
        List<Network> networks = new ArrayList<>();
        ConnectivityManager cm = service.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) networks.add(n);
        }
        for (String a : addresses) {
            if (!a.matches("[0-9.]{7,15}")) continue;
            for (Network n : networks) {
                Socket s = attempt(a, port, n);
                if (s != null) return s;
            }
            // The Mac may be using this phone's own hotspot, which is not one of the networks above.
            if (nextTo(a)) {
                Socket s = attempt(a, port, null);
                if (s != null) return s;
            }
        }
        return null;
    }

    private static Socket attempt(String address, int port, Network network) {
        Socket s = null;
        try {
            s = network == null ? new Socket() : network.getSocketFactory().createSocket();
            s.connect(new InetSocketAddress(InetAddress.getByName(address), port), 2500);
            s.setSoTimeout(30000);
            s.setTcpNoDelay(true);
            return s;
        } catch (IOException e) {
            Log.i(TAG, "no direct connection: " + e.getClass().getSimpleName());
            try {
                if (s != null) s.close();
            } catch (IOException ignored) {
            }
            return null;
        }
    }

    private static boolean nextTo(String address) {
        try {
            int other = ByteBuffer.wrap(InetAddress.getByName(address).getAddress()).getInt();
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InterfaceAddress a : i.getInterfaceAddresses()) {
                    int bits = a.getNetworkPrefixLength();
                    if (!(a.getAddress() instanceof Inet4Address) || bits < 8 || bits > 30) continue;
                    if ((ByteBuffer.wrap(a.getAddress().getAddress()).getInt() ^ other) >>> (32 - bits) == 0) return true;
                }
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    /** Keeps the phone and its Wi-Fi awake during a transfer. */
    private final class Awake implements AutoCloseable {
        private final PowerManager.WakeLock cpu = service.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relay:file");
        private final WifiManager.WifiLock wifi = service.getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "relay:file");

        Awake() {
            cpu.acquire(30 * 60 * 1000);
            wifi.acquire();
        }

        @Override public void close() {
            if (cpu.isHeld()) cpu.release();
            wifi.release();
        }
    }
}
