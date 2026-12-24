package dev.clipbridge;

import android.app.KeyguardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.util.Size;
import android.webkit.MimeTypeMap;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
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
import java.util.function.IntConsumer;

/**
 * Sends files to the paired Mac, or one nearby that has accepted them, and saves in Downloads what comes from the paired
 * Mac, without asking, or from another one the user has accepted. Files go straight over the network. Without
 * a shared one, this phone makes one for the Mac (see Direct), and what is left goes over Bluetooth. The paired Mac's wait until this phone is unlocked. Everything here runs on the
 * main thread except the work.
 */
final class Files {
    private static final String TAG = PhoneLink.TAG;
    /** Smaller files are there sooner over Bluetooth than a network of their own would be. */
    private static final int SMALL = 128 << 10;
    private static final byte RECEIVED = 1, FAILED = 2, NO_NETWORK = 3, LOCKED = 4, FULL = 5, CANCELLED = 6, WAITING = 7;
    /** Left free on the phone after a file has arrived. */
    private static final long SPARE = 200 << 20;

    /** One file on its way, in either direction. */
    static final class Item {
        byte[] id, key;
        String name;
        long size, started = System.currentTimeMillis();
        ParcelFileDescriptor source;
        /** Sending over Bluetooth: how much has gone. */
        boolean slow;
        long at;
        /** Receiving. */
        Uri row;
        OutputStream out;
        long got;
        boolean busy, showing;
        volatile boolean over, full, cancelled;
        /** Its card was put away. */
        boolean aside;
        /** Its card was put away, and it went on around the camera. */
        boolean ring;
        /** It has been on the screen for long enough, and goes on where nobody sees it. Until when it may be there. */
        boolean late;
        long until;
        /** Moves it directly; null over Bluetooth. */
        volatile FileWire wire;
        volatile long moved;
        /** For the speed: how much had moved when, as of the last notification. */
        long markBytes, markAt;
        double speed;
        /** Once received: where it is, and a small version of a picture. */
        Uri saved;
        Bitmap picture;
        /** Receiving: where the Mac listens, once it has said so. */
        int port;
        volatile String[] addresses;
        /** What the card shows: false while the connection is lost. */
        boolean lost;
        /** Null for the paired Mac. */
        Batch batch;
    }

    /** Files to or from a Mac this phone is not paired with, once their receiver has accepted them. */
    static final class Batch {
        final String mac;
        private final String[] addresses;
        private final int port;
        private final NearbySession wire;
        /** Null if the two talk over a network. */
        private final Mux air;
        /** Since when the phone's own network has not worked, and whether to do without it. */
        private long failing;
        private boolean slow;
        /** One word after the other, because the Mac counts them. */
        private final ExecutorService talk = Executors.newSingleThreadExecutor();
        private int left;

        private interface Word {
            void say() throws IOException, GeneralSecurityException;
        }

        Batch(String mac, String[] addresses, int port, NearbySession wire, Mux air) {
            this.air = air;
            slow = addresses.length == 0;
            this.mac = mac;
            this.addresses = addresses;
            this.port = port;
            this.wire = wire;
        }

        private void say(Word w) {
            if (!talk.isShutdown()) talk.execute(() -> {
                try {
                    w.say();
                } catch (IOException | GeneralSecurityException ignored) {
                    // The files have connections of their own.
                }
            });
        }

        /** With `early`, the Mac hears that this phone's user stopped. */
        void end(boolean early) {
            if (early) say(wire::cancel);
            say(wire::close);
            talk.shutdown();
        }
    }

    private final ClipService service;
    private volatile Popup popup;
    private final Notices notices;
    /** Until then, the next file of a batch whose card was put away goes straight to the notifications. */
    private long asideUntil;
    private static final long LIFE = 60_000;
    private long lateUntil;
    /** Tells about the last file of a batch whose card was put away. */
    private Runnable lastly;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sending = Executors.newSingleThreadExecutor(), receiving = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private Item outgoing, incoming;
    /** Another Mac the user has accepted, until its last file is here, and the files that are still to come. */
    private GuestWire guest;
    private final ArrayDeque<Item> guestFiles = new ArrayDeque<>();
    /** The paired Mac's file, while another one's arrive. */
    private Item later;
    /** While the card asks about another Mac: which one, and who wants to know. */
    private GuestWire asking;
    private IntConsumer onAnswer;
    private final Runnable noAnswer = () -> {
        if (outgoing != null && !outgoing.busy) finishSending(outgoing, "Your computer didn’t answer. Try again.");
    };
    /** The Mac could not join a network of this phone's own, or doesn't know how to. */
    private final Runnable noDirect = () -> {
        if (outgoing != null && !outgoing.busy) overBluetooth(outgoing);
    };

    Files(ClipService service) {
        this.service = service;
        notices = new Notices(service);
    }

    /** Removes what is left of a file if Relay was closed while receiving it. */
    void start() {
        if (incoming != null) return;
        receiving.execute(() -> {
            Bundle query = new Bundle();
            query.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY);
            query.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.Downloads.OWNER_PACKAGE_NAME + " = ?");
            query.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[] {service.getPackageName()});
            ContentResolver files = service.getContentResolver();
            try (Cursor c = files.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[] {MediaStore.Downloads._ID}, query, null)) {
                while (c != null && c.moveToNext()) files.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)), null, null);
            } catch (RuntimeException e) {
                Log.w(TAG, "unfinished files: " + e.getClass().getSimpleName());
            }
        });
    }

    // ---- Phone to Mac

    /** Opens a file now, while the sharing app still allows it; null if it doesn't. Call from a background thread. */
    Item open(Uri uri) {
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
            if (f.source == null) return null;
            f.size = f.source.getStatSize();
            if (f.size < 0 || !seekable(f.source)) copyFirst(f); // some apps hand over a stream
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "file: " + e.getClass().getSimpleName());
            close(f);
            return null;
        }
        f.name = FileWire.safeName(name == null ? uri.getLastPathSegment() : name);
        if (f.name.indexOf('.') < 0) {
            String ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(from.getType(uri));
            if (ending != null) f.name += "." + ending;
        }
        f.id = Crypto.random(4);
        f.key = Crypto.random(32);
        return f;
    }

    /** `batch` is null for the paired Mac. */
    void send(List<Item> files, Batch batch) {
        if (batch != null) {
            batch.left = files.size();
            new Thread(() -> {
                if (batch.wire.stopped()) main.post(() -> {
                    if (outgoing != null && outgoing.batch == batch) finishSending(outgoing, batch.mac + " stopped the transfer");
                });
            }).start();
        }
        for (Item f : files) {
            f.batch = batch;
            queue.add(f);
        }
        next();
    }

    /** True while files for a Mac are on their way. */
    boolean isSending() {
        return outgoing != null;
    }

    /** True while any file is on its way, or a question about some is open. */
    boolean isBusy() {
        return outgoing != null || incoming != null || guest != null || asking != null;
    }

    static void close(Item f) {
        try {
            if (f.source != null) f.source.close();
        } catch (IOException ignored) {
        }
    }

    private static boolean seekable(ParcelFileDescriptor f) {
        try {
            Os.lseek(f.getFileDescriptor(), 0, OsConstants.SEEK_SET);
            return true;
        } catch (ErrnoException e) {
            return false;
        }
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
        if (f.batch != null) {
            show(f);
            send(f, f.batch.port, f.batch.addresses);
            return;
        }
        byte[] name = f.name.getBytes(StandardCharsets.UTF_8);
        if (!service.link.sendFileMessage(Link.IN_FILE, ByteBuffer.allocate(44 + name.length).put(f.id).putLong(f.size).put(f.key).put(name).array())) {
            finishSending(f, service.macName() + " isn’t nearby. Try again when it’s connected.");
            return;
        }
        show(f);
        main.postDelayed(noAnswer, 60000); // the Mac may first ask its user about the Downloads folder
    }

    private void send(Item f, int port, String[] addresses) {
        main.removeCallbacks(noAnswer);
        f.busy = true;
        f.port = port;
        f.addresses = addresses;
        f.wire = new FileWire(f.id, f.key, f.size, () -> reach(f), n -> moved(f, n));
        if (f.batch != null) f.wire.eager = 30_000; // the two have just talked, and there is no Bluetooth to fall back on
        else if (service.direct.has(f.addresses)) f.wire.eager = 8_000; // the Mac has only just joined
        sending.execute(() -> {
            boolean connected;
            try (Awake awake = new Awake(); FileInputStream in = new FileInputStream(f.source.getFileDescriptor())) {
                if (f.over) return;
                connected = f.wire.put(in.getChannel());
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "sending file: " + e);
                String retry = f.wire.met() || f.over ? "Try again." : "Update Relay on both devices.";
                main.post(() -> finishSending(f, "Couldn’t send " + f.name + ". " + retry));
                return;
            }
            f.wire = null;
            if (connected) {
                main.post(() -> finishSending(f, null));
                return;
            }
            if (f.batch != null) {
                main.post(() -> finishSending(f, "Couldn’t reach " + f.batch.mac + ". Try again."));
                return;
            }
            main.post(() -> {
                if (f.over) return;
                f.busy = false;
                if (f.size <= SMALL) {
                    overBluetooth(f);
                    return;
                }
                // The Mac now asks this phone for a network and then says again where it listens.
                service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, NO_NETWORK));
                main.postDelayed(noDirect, 50_000);
            });
        });
    }

    private void overBluetooth(Item f) {
        if (f.over || f.slow) return;
        main.removeCallbacks(noDirect);
        f.busy = f.slow = true;
        sendMore();
    }

    /** Over Bluetooth: the next part. Called whenever there is room. */
    void sendMore() {
        Item f = outgoing;
        if (f == null || !f.slow || f.over) return;
        if (f.at > f.moved) moved(f, f.at); // there is room because it has left
        int n = (int) Math.min(Link.PART_BYTES, f.size - f.at);
        if (n == 0 && f.size > 0 || f.at < 0) return;
        byte[] part = Arrays.copyOf(f.id, 4 + n);
        try {
            for (int got = 0, more; got < n; got += more) {
                more = Os.pread(f.source.getFileDescriptor(), part, 4 + got, n - got, f.at + got);
                if (more <= 0) throw new IOException("the file is shorter than it was");
            }
        } catch (IOException | ErrnoException e) {
            finishSending(f, "Couldn’t send " + f.name + ". Try again.");
            return;
        }
        f.at += n;
        if (n == 0) f.at = -1; // an empty file is one empty part
        if (!service.link.sendFileMessage(Link.IN_FILE_PART, part)) finishSending(f, "Couldn’t send " + f.name + ". Try again.");
    }

    private void finishSending(Item f, String problem) {
        if (f.over) return;
        f.over = true;
        main.removeCallbacks(noAnswer);
        main.removeCallbacks(noDirect);
        stop(f);
        // Not before the work on it has ended, or its number could already belong to another file.
        sending.execute(() -> close(f));
        long ms = System.currentTimeMillis() - f.started;
        Log.i(TAG, "file to the Mac: " + (problem == null ? "sent" : "not sent") + ", " + f.size / 1024 + " KB in " + ms + " ms"
                + (f.slow ? " over Bluetooth" : ""));
        if (problem != null && f.batch == null) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, f.cancelled ? CANCELLED : FAILED));
        if (problem == null && f.ring) service.ring.fileDone(f, null, null);
        else if (problem == null) popup().finish(f, "Sent to " + mac(f), null, null);
        else if (!f.cancelled) problem(problem);
        if (problem != null) service.ring.fileGone(f);
        notMoving(f);
        if (outgoing == f) outgoing = null;
        if (f.batch != null) {
            if (problem != null) queue.removeIf(other -> {
                if (other.batch != f.batch) return false;
                close(other);
                return true;
            });
            if (problem != null || --f.batch.left == 0) end(f.batch, problem != null);
        }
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
        reply(NearbySession.BUSY); // the user's own files come first
        if (guest != null) {
            later = f;
            service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, WAITING));
            return;
        }
        if (incoming != null) finishReceiving(incoming, false);
        incoming = f;
        if (!unlocked()) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, LOCKED));
    }

    /** Starts the Mac's file, or leaves it for when the phone is unlocked. */
    void startReceiving() {
        Item f = incoming;
        if (f != null && !f.busy && f.port > 0 && unlocked()) receive(f);
    }

    boolean unlocked() {
        return service.getSystemService(PowerManager.class).isInteractive()
                && !service.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private void receive(Item f) {
        f.busy = true;
        f.started = System.currentTimeMillis();
        f.wire = new FileWire(f.id, f.key, f.size, () -> reach(f), n -> moved(f, n));
        if (f.batch != null) f.wire.eager = 30_000; // the two have just talked, and there is no Bluetooth to fall back on
        else if (service.direct.has(f.addresses)) f.wire.eager = 8_000; // the Mac has only just joined
        show(f);
        receiving.execute(() -> {
            try (Awake awake = new Awake()) {
                f.full = !hasRoom(f.size);
                if (f.full) throw new IOException("not enough space");
                if (f.over) return;
                open(f);
                if (f.wire.get(f.out, () -> publish(f))) {
                    main.post(() -> {
                        if (f.batch == null) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, RECEIVED));
                        finishReceiving(f, true);
                    });
                    return;
                }
                if (f.batch != null) throw new IOException("the Mac can't be reached");
                main.post(() -> {
                    f.busy = false;
                    f.port = 0;
                    f.wire = null;
                    service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, NO_NETWORK));
                });
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "receiving file: " + e);
                main.post(() -> finishReceiving(f, false));
            }
        });
    }

    static boolean hasRoom(long size) {
        return new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes() - SPARE >= size;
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
        f.saved = f.row;
        f.row = null;
        String type = service.getContentResolver().getType(f.saved);
        if (type == null || !type.startsWith("image/")) return;
        try {
            f.picture = service.getContentResolver().loadThumbnail(f.saved, new Size(720, 720), null);
        } catch (IOException | RuntimeException e) {
            Log.i(TAG, "no small version: " + e.getClass().getSimpleName());
        }
    }

    private void finishReceiving(Item f, boolean ok) {
        if (f.over) return;
        f.over = true;
        stop(f);
        if (incoming == f) incoming = null;
        Log.i(TAG, "file from the Mac: " + (ok ? "saved" : "failed") + ", " + f.size / 1024 + " KB in " + (System.currentTimeMillis() - f.started) + " ms"
                + (f.got > 0 ? " over Bluetooth" : ""));
        if (ok) {
            int notice = Notices.newId();
            notices.received(notice, f.saved, f.name, f.size, mac(f), f.picture);
            Runnable open = () -> go(OpenActivity.OPEN, f, notice), folder = () -> go(OpenActivity.FOLDER, f, notice);
            if (f.ring) service.ring.fileDone(f, open, folder);
            else popup().finish(f, "Saved to Downloads", open, folder);
            if (f.aside) {
                // The card was put away, so it comes back once, when nothing more follows.
                lastly = () -> {
                    if (unlocked()) popup().finished(f, f.name, true, mac(f), f.size, "Saved to Downloads", open, folder);
                };
                main.postDelayed(lastly, 1500);
            }
            notMoving(f);
            if (f.batch != null) guestFileOver(f, true);
            return;
        }
        boolean shown = f.showing;
        service.ring.fileGone(f);
        notMoving(f);
        if (shown && !f.cancelled) problem(f.full ? "There isn’t enough space on this phone for " + f.name : "Couldn’t receive " + f.name + ". Try again.");
        if (f.batch == null) service.link.sendFileMessage(Link.IN_FILE_RESULT, result(f, f.cancelled ? CANCELLED : f.full ? FULL : FAILED));
        receiving.execute(() -> {
            try {
                if (f.out != null) f.out.close();
            } catch (IOException ignored) {
            }
            if (f.row != null) service.getContentResolver().delete(f.row, null, null);
        });
        if (f.batch != null) guestFileOver(f, false);
    }

    // ---- From a Mac this phone is not paired with. Its files come like the paired Mac's, one after the other.

    /** Asks the user. `answer` gets one of NearbySession's answers, once. */
    void ask(GuestWire w, IntConsumer answer) {
        if (incoming != null || outgoing != null || guest != null || asking != null) {
            answer.accept(NearbySession.BUSY);
            return;
        }
        if (!unlocked()) {
            answer.accept(NearbySession.LOCKED);
            return;
        }
        asking = w;
        onAnswer = answer;
        popup().ask(w, w.mac, "Wants to send " + (w.count == 1 ? "a file" : w.count + " files") + " · " + Popup.size(w.size), w.code, this::reply);
    }

    /** From the card, or on the user's behalf. */
    private void reply(int answer) {
        GuestWire w = asking;
        if (w == null) return;
        asking = null;
        if (answer == NearbySession.ACCEPT || answer == NearbySession.ALWAYS) guest = w;
        else popup().dismiss(w);
        onAnswer.accept(answer);
    }

    /** For a Mac that is always accepted. False if another file is arriving. */
    boolean expect(GuestWire w) {
        if (incoming != null || guest != null) return false;
        reply(NearbySession.BUSY);
        guest = w;
        return true;
    }

    void receive(GuestWire w, List<NearbySession.Item> files, String[] addresses, Mux air) {
        Batch batch = new Batch(w.mac, addresses, w.port, w, air);
        if (guest != w) {
            end(batch, true);
            return;
        }
        for (NearbySession.Item i : files) {
            Item f = new Item();
            f.id = i.id();
            f.key = i.key();
            f.name = i.name();
            f.size = i.size();
            f.addresses = batch.addresses;
            f.port = batch.port;
            f.batch = batch;
            guestFiles.add(f);
        }
        new Thread(() -> {
            if (w.stopped()) main.post(() -> {
                if (incoming == null || incoming.batch != batch) return;
                cancel(incoming);
                problem(w.mac + " stopped the transfer");
            });
        }).start();
        incoming = guestFiles.remove();
        receive(incoming);
    }

    /** Nothing comes after all, for example because the Mac's user gave up. */
    void forget(GuestWire w) {
        if (asking == w) asking = null;
        else if (guest == w && (incoming == null || incoming.batch == null)) guest = null;
        else return;
        if (popup != null) popup.dismiss(w);
        startLater();
    }

    private void guestFileOver(Item f, boolean ok) {
        Batch b = f.batch;
        if (ok) b.say(() -> b.wire.saved(f.id));
        else if (!f.cancelled) b.say(b.wire::failed);
        if (ok && !guestFiles.isEmpty()) {
            incoming = guestFiles.remove();
            receive(incoming);
            return;
        }
        guestFiles.clear();
        end(b, f.cancelled);
        guest = null;
        startLater();
    }

    private void startLater() {
        if (later == null || incoming != null || guest != null) return;
        incoming = later;
        later = null;
        if (unlocked()) startReceiving();
        else service.link.sendFileMessage(Link.IN_FILE_RESULT, result(incoming, LOCKED));
    }

    // ---- Messages from the Mac

    void onMessage(byte type, byte[] body) {
        ByteBuffer b = ByteBuffer.wrap(body);
        if (type == Link.IN_FILE) {
            if (body.length >= 44) offered(b);
            return;
        }
        byte[] id = Arrays.copyOf(body, 4);
        Item out = is(outgoing, id) ? outgoing : null, in = is(incoming, id) ? incoming : null;
        b.position(4);
        if (type == Link.IN_NETWORK) {
            if (b.get() == 0) service.direct.end();
            else if (out != null || in != null) service.direct.make(false, (result, name, password) -> service.link.sendFileMessage(Link.IN_NETWORK_IS,
                    Crypto.concat(id, new byte[] {result}, name == null ? new byte[0] : (name + "\n" + password).getBytes(StandardCharsets.UTF_8))));
            return;
        }
        if (type == Link.IN_WHERE) {
            int port = b.getShort() & 0xffff;
            String[] addresses = new String(body, 6, body.length - 6, StandardCharsets.UTF_8).split(",");
            if (addresses[0].isEmpty()) return;
            // Sent again when the connection was lost, because the Mac's address may be another one now.
            if (out != null && out.busy) out.addresses = addresses;
            if (in != null && in.busy) in.addresses = addresses;
            if (is(later, id)) {
                later.port = port;
                later.addresses = addresses;
            }
            if (out != null && !out.busy) {
                main.removeCallbacks(noDirect);
                send(out, port, addresses);
            }
            else if (in != null && !in.busy) {
                in.port = port;
                in.addresses = addresses;
                startReceiving();
            }
        } else if (type == Link.IN_FILE_PART) {
            if (in != null) part(in, Arrays.copyOfRange(body, 4, body.length));
        } else if (type == Link.IN_FILE_RESULT) {
            byte r = b.get();
            if (is(later, id)) later = null;
            if (r == CANCELLED) {
                for (Item f : new Item[] {out, in}) if (f != null) cancel(f);
                return;
            }
            if (r == NO_NETWORK) {
                if (out != null && !out.busy) overBluetooth(out);
                return;
            }
            if (out != null) finishSending(out, r == RECEIVED ? null : r == FULL ? "There isn’t enough space on your computer for " + out.name : "Your computer couldn’t save " + out.name);
            if (in != null && r == FAILED) finishReceiving(in, false);
        }
    }

    /** One of the paired Mac's files. */
    private static boolean is(Item f, byte[] id) {
        return f != null && f.batch == null && Arrays.equals(f.id, id);
    }

    /** Bluetooth is gone. A direct transfer that has started carries on without it. */
    void disconnected() {
        later = null;
        if (outgoing != null && (!outgoing.busy || outgoing.slow)) finishSending(outgoing, "Couldn’t send " + outgoing.name + ". Try again.");
        if (incoming != null && !incoming.busy) finishReceiving(incoming, false);
    }

    void stop() {
        asking = guest = null;
        guestFiles.clear();
        for (Item f : new Item[] {incoming, outgoing}) {
            if (f == null) continue;
            f.showing = false;
            f.over = true;
            stop(f);
            if (f.batch != null) end(f.batch, true);
        }
        queue.clear();
        hide();
        notices.progressOver(true);
        notices.progressOver(false);
        sending.shutdownNow();
        receiving.shutdownNow();
    }

    private static byte[] result(Item f, byte r) {
        return Crypto.concat(f.id, new byte[] {r});
    }

    // ---- The card at the top of the screen, and the notifications. A locked phone shows no card.

    private Popup popup() {
        if (popup == null) popup = new Popup(service, this::putAside);
        return popup;
    }

    private void show(Item f) {
        f.showing = true;
        Item other = f == incoming ? outgoing : incoming;
        if (lastly != null) main.removeCallbacks(lastly);
        lastly = null;
        f.markAt = SystemClock.elapsedRealtime();
        main.postDelayed(() -> notice(f), 700); // a small file is there sooner than that
        if (SystemClock.elapsedRealtime() < lateUntil || other != null && other.late) {
            f.aside = f.late = true; // one more of those that have been shown for long enough
            return;
        }
        limit(f);
        if (!unlocked() || asking != null || SystemClock.elapsedRealtime() < asideUntil || other != null && (other.aside || other.ring)) aside(f);
        else {
            service.ring.shrink();
            popup().start(f, f.name, f == incoming, mac(f), f.size);
        }
    }

    boolean cardOpen() {
        return popup != null && popup.open();
    }

    /** However long a file takes, it is on the screen for a minute at most. */
    private void limit(Item f) {
        f.until = SystemClock.elapsedRealtime() + LIFE;
        main.postDelayed(() -> {
            if (f.over || f.aside || SystemClock.elapsedRealtime() < f.until - 100) return;
            f.ring = false;
            f.aside = f.late = true;
            service.ring.fileGone(f);
            popup().dismiss(f);
        }, LIFE);
    }

    private String mac(Item f) {
        return f.batch == null ? service.macName() : f.batch.mac;
    }

    /** The card is gone, but its files carry on. */
    private void putAside() {
        for (Item f : new Item[] {incoming, outgoing}) {
            if (f != null && f.showing && !f.ring) aside(f);
        }
    }

    /** The other way around: the camera was held, so the file has its card again. False if the card is needed for a question. */
    boolean expand(Item f, boolean incoming, boolean done, Runnable open, Runnable folder) {
        if (asking != null) return false;
        f.ring = false;
        if (done) popup().finished(f, f.name, incoming, mac(f), f.size, incoming ? "Saved to Downloads" : "Sent to " + mac(f), open, folder);
        else {
            popup().start(f, f.name, incoming, mac(f), f.size);
            popup().progress(f, f.moved);
            limit(f);
        }
        return true;
    }

    private void aside(Item f) {
        f.ring = service.ring.takesFiles();
        f.aside = !f.ring;
        if (f.ring) service.ring.file(f, f == incoming);
    }

    /** Every second, for as long as the file is on its way. */
    private void notice(Item f) {
        if (f.over || !f.showing) return;
        long now = SystemClock.elapsedRealtime(), bytes = f.moved;
        if (now - f.markAt >= 500) {
            double latest = (bytes - f.markBytes) * 1000.0 / (now - f.markAt);
            f.speed = f.speed == 0 ? latest : f.speed * 0.6 + latest * 0.4;
            f.markBytes = bytes;
            f.markAt = now;
        }
        FileWire w = f.wire;
        boolean lost = w != null && w.waiting();
        if (lost) f.speed = 0;
        if (popup != null) popup.waiting(f, lost);
        notices.progress(f == incoming, id(f), f.name, bytes, f.size, f.speed, lost);
        main.postDelayed(() -> notice(f), 1000);
    }

    private void notMoving(Item f) {
        f.showing = false;
        if (f.late) lateUntil = SystemClock.elapsedRealtime() + 5000;
        if (f.aside || f.ring) asideUntil = SystemClock.elapsedRealtime() + 5000;
        notices.progressOver(f.source == null);
    }

    /** From the notification of a file on its way. */
    void cancel(String id) {
        for (Item f : new Item[] {incoming, outgoing}) {
            if (f != null && id(f).equals(id)) cancel(f);
        }
    }

    void cancel(Item f) {
        f.cancelled = true;
        if (f == incoming) finishReceiving(f, false);
        else finishSending(f, "Cancelled");
        if (popup != null) popup.dismiss(f);
    }

    /** Closing connections is not allowed on the main thread. */
    private static void stop(Item f) {
        FileWire w = f.wire;
        if (w != null) new Thread(w::cancel).start();
    }

    private static String id(Item f) {
        return String.valueOf(ByteBuffer.wrap(f.id).getInt());
    }

    private void go(String action, Item f, int notice) {
        service.startActivity(OpenActivity.intent(service, action, f.saved, notice));
    }

    /** Called from the threads that do the work. */
    private void moved(Item f, long bytes) {
        f.moved = bytes;
        Popup p = popup;
        if (p != null) p.progress(f, bytes);
    }

    private void problem(String s) {
        if (unlocked()) popup().problem(s);
        else notices.problem(s);
    }

    /** The screen went off. */
    void hide() {
        reply(NearbySession.LOCKED);
        putAside();
        if (popup != null) popup.close();
    }

    /** With `early`, the Mac hears that this phone's user stopped. */
    void end(Batch b, boolean early) {
        b.end(early);
        if (b.air != null) main.postDelayed(service.direct::endVisit, 1500); // the last words may still be on their way
    }

    // ---- Reaching the Mac

    /** The fastest way that works at the moment. */
    private Socket reach(Item f) throws IOException {
        Batch b = f.batch;
        if (b == null || b.air == null) return connect(f.addresses, f.port);
        if (!b.slow) {
            ConnectException refused = null;
            try {
                Socket s = connect(b.addresses, b.port);
                if (s != null) {
                    b.failing = 0;
                    return s;
                }
            } catch (ConnectException e) {
                refused = e;
            }
            long now = android.os.SystemClock.elapsedRealtime();
            if (b.failing == 0) b.failing = now;
            if (now - b.failing < 10_000) {
                if (refused != null) throw refused;
                return null;
            }
            b.slow = true;
            Log.i(TAG, "over Bluetooth from here");
        }
        return b.air.open();
    }

    /** Null when no address of the Mac answers, for example on different networks. */
    Socket connect(String[] addresses, int port) throws ConnectException {
        List<Network> networks = new ArrayList<>();
        ConnectivityManager cm = service.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) networks.add(n);
        }
        ConnectException refused = null;
        for (String a : addresses) {
            boolean own = service.direct.has(a);
            if (!a.matches("[0-9.]{7,15}") && !(own && a.matches("fe80:[0-9a-f:]{2,40}"))) continue;
            List<Network> ways = own ? new ArrayList<>() : new ArrayList<>(networks);
            if (own || nextTo(a)) ways.add(null); // this phone's own network or hotspot is not one of the networks above
            for (Network n : ways) {
                try {
                    Socket s = attempt(a, port, n);
                    if (s != null) return s;
                } catch (ConnectException e) {
                    refused = e;
                }
            }
        }
        if (refused != null) throw refused;
        return null;
    }

    /** Null when nothing answers; an exception when the Mac is there but no longer listens. */
    private Socket attempt(String address, int port, Network network) throws ConnectException {
        Socket s = null;
        try {
            s = network == null ? new Socket() : network.getSocketFactory().createSocket();
            s.connect(new InetSocketAddress(service.direct.find(address), port), 2500);
            return s;
        } catch (IOException e) {
            Log.i(TAG, "no direct connection: " + e.getClass().getSimpleName());
            try {
                if (s != null) s.close();
            } catch (IOException ignored) {
            }
            if (e instanceof ConnectException c && String.valueOf(e.getMessage()).contains("ECONNREFUSED")) throw c;
            return null;
        }
    }

    static boolean nextTo(String address) {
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
            cpu.acquire(6 * 60 * 60 * 1000); // released much earlier, at the end of each file
            wifi.acquire();
        }

        @Override public void close() {
            if (cpu.isHeld()) cpu.release();
            wifi.release();
        }
    }
}
