package dev.relayapp;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * One file over direct connections to the Mac (see PROTOCOL.md). When a connection is lost, this connects again and carries
 * on where both were. A large file goes to the Mac in several parts at once, which is faster over Wi-Fi. No Android
 * classes, so it can be tested on the Mac.
 */
final class FileWire {
    /** The largest block, and the one to start with: over a slow connection, small ones show better how far it is. */
    static final int CHUNK = 128 * 1024, FIRST = 16 * 1024;
    /** In the number of parts: whoever receives says how far it is. */
    private static final int TELLS = 0x80;
    private static final byte SO_FAR = 1, DONE = 2;
    private static final int PARTS = 3;
    private static final long LARGE = 24 << 20;

    interface Save {
        void run() throws IOException;
    }

    /** Null when the Mac can't be reached; a ConnectException when it answers that nothing listens there any more. */
    interface Connector {
        Socket connect() throws IOException;
    }

    /** Trying again won't help. */
    @SuppressWarnings("serial")
    static final class Fatal extends IOException {
        Fatal(String what, Throwable cause) {
            super(what, cause);
        }
    }

    private interface Work {
        void run(Lane lane) throws IOException, GeneralSecurityException;
    }

    /** One part of the file and its current connection. */
    private static final class Lane {
        final int index, count;
        final long from, size;
        volatile long moved;
        /** How much of that has certainly arrived. */
        volatile long there;
        /** An older Relay on the Mac doesn't know TELLS and hangs up, so the next try does without. */
        boolean tells = true, met;
        long told;
        volatile Socket socket;
        volatile boolean done;
        /** While writing: since when. A write that can't go on never ends by itself. */
        volatile long writing;

        Lane(int index, int count, long from, long size) {
            this.index = index;
            this.count = count;
            this.from = from;
            this.size = size;
        }
    }

    private final byte[] id, key;
    private final long size;
    private final Connector connector;
    private final LongConsumer progress;
    /** How long to keep trying without anything moving, in ms. */
    long patience = 120_000;
    /** How long to try to reach the Mac at all, in ms. At least once. */
    long eager = 0;
    /** How long a connection may stand still, in ms. */
    int still = 10_000;
    /** How long the Mac may take to save the file, in ms. */
    int saving = 30_000;
    private volatile Lane[] lanes = {};
    private volatile boolean over, reached, met;
    private volatile IOException problem;

    FileWire(byte[] id, byte[] key, long size, Connector connector, LongConsumer progress) {
        this.id = id;
        this.key = key;
        this.size = size;
        this.connector = connector;
        this.progress = progress;
    }

    /** Stops at once, from any thread. */
    void cancel() {
        over = true;
        drop();
    }

    /** True while there is no connection after there was one. */
    boolean waiting() {
        if (!reached || over) return false;
        boolean open = false;
        for (Lane l : lanes) {
            if (l.socket != null) return false;
            open |= !l.done;
        }
        return open;
    }

    /** False when something answered but did not know this protocol, for example an older Relay. */
    boolean met() {
        return met;
    }

    private void drop() {
        for (Lane l : lanes) close(l.socket);
    }

    private static void close(Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }

    /** Sends a file and waits until the Mac has saved it. False if the Mac was never reached. */
    boolean put(FileChannel file) throws IOException, GeneralSecurityException {
        return run(split(size, size >= LARGE ? PARTS : 1), lane -> {
            byte[] own = greet(lane, 0), data = derive("data", own);
            lane.moved = answer(lane, own);
            if (lane.moved > lane.size) throw new Fatal("bad offset", null);
            lane.there = lane.moved;
            DataInputStream in = new DataInputStream(lane.socket.getInputStream());
            int block = FIRST;
            ByteBuffer plain = ByteBuffer.allocate(1 + CHUNK);
            byte[] packet = new byte[4 + 1 + CHUNK + 16];
            OutputStream out = lane.socket.getOutputStream();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            long counter = 0;
            do {
                int want = (int) Math.min(block, lane.size - lane.moved);
                plain.clear().limit(1 + want);
                plain.put(0, (byte) (lane.moved + want == lane.size ? 1 : 0)).position(1);
                read(file, plain, lane.from + lane.moved);
                Crypto.start(cipher, Cipher.ENCRYPT_MODE, data, counter++);
                int n = cipher.doFinal(plain.array(), 0, 1 + want, packet, 4);
                ByteBuffer.wrap(packet).putInt(n);
                long since = now();
                write(lane, out, packet, 4 + n);
                if (now() - since < 30) block = Math.min(CHUNK, block * 2);
                else if (now() - since > 250) block = Math.max(FIRST, block / 2);
                lane.moved += want;
                if (!lane.tells) lane.there = lane.moved;
                // After the last block its “done” may already be here, which finish() reads.
                else while (lane.moved < lane.size && in.available() >= 9) if (in.readByte() == SO_FAR) there(lane, in.readLong()); else throw new Fatal("bad answer", null);
                tell();
            } while (lane.moved < lane.size);
            lane.socket.setSoTimeout(Math.max(saving, still));
            finish(lane, own);
        });
    }

    /** Receives a file, saves it, and only then tells the Mac. False if the Mac was never reached. */
    boolean get(OutputStream file, Save save) throws IOException, GeneralSecurityException {
        boolean[] saved = {false};
        return run(split(size, 1), lane -> {
            byte[] own = greet(lane, lane.moved), data = derive("data", own);
            if (answer(lane, own) != lane.moved) throw new Fatal("bad offset", null);
            DataInputStream in = new DataInputStream(lane.socket.getInputStream());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] sealed = new byte[CHUNK + 17], plain = new byte[CHUNK + 17];
            long counter = 0;
            for (boolean last = false; !last; ) {
                int n = in.readInt();
                if (n < 17 || n > CHUNK + 17) throw new Fatal("bad length", null);
                in.readFully(sealed, 0, n);
                Crypto.start(cipher, Cipher.DECRYPT_MODE, data, counter++);
                int bytes = cipher.doFinal(sealed, 0, n, plain, 0) - 1;
                last = plain[0] == 1;
                if (lane.moved + bytes > size || last && lane.moved + bytes != size) throw new Fatal("wrong size", null);
                local(() -> file.write(plain, 1, bytes));
                lane.there = lane.moved += bytes;
                tell();
                if (lane.tells && !last && now() - lane.told > 50) {
                    lane.told = now();
                    write(lane, lane.socket.getOutputStream(), ByteBuffer.allocate(9).put(SO_FAR).putLong(lane.moved).array(), 9);
                }
            }
            if (!saved[0]) local(save);
            saved[0] = true;
            try {
                byte[] done = Crypto.concat(lane.tells ? new byte[] {DONE} : new byte[0], derive("done", own));
                write(lane, lane.socket.getOutputStream(), done, done.length);
            } catch (IOException ignored) {
                // The file is safe; the caller also tells the Mac another way.
            }
        });
    }

    // ---- Connections

    static long[][] split(long size, int count) {
        long each = (size / count + CHUNK - 1) / CHUNK * CHUNK;
        long[][] parts = new long[count][];
        for (int i = 0; i < count; i++) {
            long from = Math.min(size, i * each);
            parts[i] = new long[] {from, (i == count - 1 ? size : Math.min(size, from + each)) - from};
        }
        return parts;
    }

    private boolean run(long[][] parts, Work work) throws IOException, GeneralSecurityException {
        Lane[] all = new Lane[parts.length];
        for (int i = 0; i < all.length; i++) all[i] = new Lane(i, all.length, parts[i][0], parts[i][1]);
        lanes = all;
        Thread watch = new Thread(() -> watch(all));
        watch.setDaemon(true);
        watch.start();
        List<Thread> others = new ArrayList<>();
        try {
            Socket first = null;
            for (long since = now(); ; sleep(500)) {
                try {
                    first = connector.connect();
                } catch (ConnectException ignored) {
                }
                if (first != null || over || now() - since >= eager) break;
            }
            if (first == null) return false;
            reached = true;
            for (int i = 1; i < all.length; i++) {
                Lane l = all[i];
                Thread t = new Thread(() -> guard(() -> carry(l, null, work)));
                others.add(t);
                t.start();
            }
            Socket ready = first;
            guard(() -> carry(all[0], ready, work));
            for (Thread t : others) join(t);
            if (problem != null) throw problem;
            return true;
        } finally {
            over = true;
            drop();
        }
    }

    private interface Job {
        void run() throws IOException, GeneralSecurityException;
    }

    /** The first problem of any part ends the others. */
    private void guard(Job job) {
        try {
            job.run();
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            synchronized (this) {
                if (problem == null) problem = e instanceof IOException i ? i : new Fatal(e.toString(), e);
            }
            cancel();
        }
    }

    private static void join(Thread t) {
        while (true) {
            try {
                t.join();
                return;
            } catch (InterruptedException ignored) {
            }
        }
    }

    /** Moves one part, over as many connections as it takes. */
    private void carry(Lane lane, Socket ready, Work work) throws IOException, GeneralSecurityException {
        long alive = now();
        for (int refused = 0, tries = 0; ; tries++) {
            long before = lane.moved;
            IOException lost;
            try {
                Socket s = ready != null ? ready : connector.connect();
                ready = null;
                if (s == null) throw new IOException("no connection");
                refused = 0;
                lane.socket = s;
                if (over) throw new IOException("cancelled");
                s.setTcpNoDelay(true);
                s.setSoTimeout(still);
                work.run(lane);
                lane.done = true;
                return;
            } catch (Fatal e) {
                throw e;
            } catch (ConnectException e) {
                refused++;
                lost = e;
            } catch (IOException e) {
                lost = e;
                if (!lane.met) lane.tells = !lane.tells;
            } finally {
                lane.writing = 0;
                close(lane.socket);
                lane.socket = null;
            }
            if (lane.moved > before) {
                alive = now();
                tries = 0;
            }
            if (over || refused >= 4 || !met && tries >= 5 || now() - alive > patience) throw lost;
            sleep(tries == 0 ? 200 : 1000);
        }
    }

    /** Closes a connection whose write has stood still for too long. */
    private void watch(Lane[] all) {
        while (!over) {
            sleep(Math.min(1000, still / 4));
            for (Lane l : all) {
                long since = l.writing;
                if (since != 0 && now() - since > still) close(l.socket);
            }
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void tell() {
        long all = 0;
        for (Lane l : lanes) all += l.there;
        progress.accept(all);
    }

    /** The Mac says how much of this part it has. */
    private static void there(Lane lane, long bytes) {
        lane.there = Math.min(lane.moved, Math.max(lane.there, bytes));
    }

    // ---- What goes over them

    /** Proves that this phone has the key, and says where to go on. Returns what makes this connection's keys its own. */
    private byte[] greet(Lane lane, long offset) throws IOException, GeneralSecurityException {
        byte[] nonce = Crypto.random(8), hello = ByteBuffer.allocate(18).put(nonce).put((byte) lane.index).put((byte) (lane.count | (lane.tells ? TELLS : 0))).putLong(offset).array();
        write(lane, lane.socket.getOutputStream(), Crypto.concat(hello, hmac("hello", hello)), 50);
        return Crypto.concat(nonce, new byte[] {(byte) lane.index});
    }

    private long answer(Lane lane, byte[] own) throws IOException, GeneralSecurityException {
        byte[] a = new byte[40];
        new DataInputStream(lane.socket.getInputStream()).readFully(a);
        byte[] offset = Arrays.copyOf(a, 8);
        if (!MessageDigest.isEqual(Arrays.copyOfRange(a, 8, 40), hmac("reply", Crypto.concat(Arrays.copyOf(own, 8), offset)))) throw new Fatal("not the Mac", null);
        met = lane.met = true;
        return ByteBuffer.wrap(offset).getLong();
    }

    private void finish(Lane lane, byte[] own) throws IOException, GeneralSecurityException {
        byte[] done = new byte[32];
        DataInputStream in = new DataInputStream(lane.socket.getInputStream());
        for (byte what; lane.tells && (what = in.readByte()) != DONE; ) {
            if (what != SO_FAR) throw new Fatal("bad answer", null);
            there(lane, in.readLong());
            tell();
        }
        in.readFully(done);
        if (!MessageDigest.isEqual(done, derive("done", own))) throw new Fatal("the Mac did not save it", null);
        lane.there = lane.moved;
        tell();
    }

    private static void write(Lane lane, OutputStream out, byte[] b, int n) throws IOException {
        lane.writing = now();
        out.write(b, 0, n);
        lane.writing = 0;
    }

    private static void read(FileChannel file, ByteBuffer into, long at) throws Fatal {
        local(() -> {
            long from = at;
            while (into.hasRemaining()) {
                int n = file.read(into, from);
                if (n < 0) throw new EOFException("the file became shorter");
                from += n;
            }
        });
    }

    /** A problem with the file itself, not with the connection. */
    private static void local(Save work) throws Fatal {
        try {
            work.run();
        } catch (IOException e) {
            throw new Fatal(String.valueOf(e.getMessage()), e);
        }
    }

    private byte[] derive(String what, byte[] own) throws GeneralSecurityException {
        return Crypto.hkdf(key, Crypto.concat(id, own), "relay file " + what);
    }

    private byte[] hmac(String what, byte[] message) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(derive(what, new byte[0]), "HmacSHA256"));
        return m.doFinal(message);
    }

    /** A file name that can't point anywhere else or hide itself. */
    static String safeName(String s) {
        s = s == null ? "" : s.replaceAll("[\\p{Cntrl}/\\\\:\\u202A-\\u202E\\u2066-\\u2069]", "_").replaceAll("^[.\\s]+", "").trim();
        if (s.isEmpty()) return "File";
        if (s.length() <= 120) return s;
        int dot = s.lastIndexOf('.');
        String end = dot > 0 && s.length() - dot <= 12 ? s.substring(dot) : "";
        return s.substring(0, 120 - end.length()) + end;
    }
}
