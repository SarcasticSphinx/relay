package dev.clipbridge;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;

/**
 * An encrypted connection between a phone and a Mac that are not paired (see PROTOCOL.md). Whoever sends files makes it.
 * No Android classes, so it can be tested on the Mac.
 */
abstract class NearbySession implements Closeable {
    /** One file, with the key it travels under. */
    record Item(byte[] id, byte[] key, String name, long size) {}

    static final int ACCEPT = 1, ALWAYS = 2, DECLINE = 3, FULL = 4, BUSY = 5, LOCKED = 6;
    /** While files move: the user stopped them, a file is safe, or it could not be saved. */
    private static final byte STOPPED = 0, SAVED = 1, FAILED = 2;

    /** Over Bluetooth only: makes a network of this phone's own, and returns what the Mac has to know about it. */
    interface OwnNetwork {
        /** `result`, and with 0 also the name and the password on two lines. */
        byte[] make();
    }

    protected final Socket socket;
    /** Where the Mac hands the files out or takes them, one after the other. No address means the one it talks from. */
    int port;
    String[] addresses = {};
    private byte[] sendKey, receiveKey;
    private long sent, got;
    /** Null when both sides kept a key; otherwise the 6 digits that must be the same on both screens. */
    String code;
    /** To keep if the receiver always accepts the sender. */
    byte[] keep;

    NearbySession(Socket s) throws IOException {
        socket = s;
        s.setSoTimeout(10000);
    }

    /** `first` belongs to the side that made the connection; `kept` is null unless both have it. */
    protected final void agree(byte[] secret, byte[] kept, byte[] first, byte[] second, byte[] nonces, String label) throws GeneralSecurityException {
        byte[] key = Crypto.hkdf(kept == null ? secret : Crypto.concat(secret, kept), nonces, label + " v1");
        sendKey = Crypto.hkdf(key, nonces, "phone to mac");
        receiveKey = Crypto.hkdf(key, nonces, "mac to phone");
        keep = Crypto.hkdf(key, nonces, "relay nearby keep");
        byte[] h = Crypto.sha256((label + " code v1").getBytes(StandardCharsets.US_ASCII), first, second, nonces);
        code = kept != null ? null : String.format(Locale.ROOT, "%06d", Integer.toUnsignedLong(ByteBuffer.wrap(h).getInt()) % 1_000_000);
    }

    /** Names a kept key without giving it away. */
    static byte[] id(byte[] kept) throws GeneralSecurityException {
        return Arrays.copyOf(Crypto.sha256("relay nearby id".getBytes(StandardCharsets.US_ASCII), kept), 8);
    }

    /** Anyone on the network can choose a name. */
    static String clean(String name) {
        name = name.replaceAll("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]", " ").trim();
        return name.isEmpty() ? "Computer" : name.length() > 60 ? name.substring(0, 60) : name;
    }

    /** Waits, and is true when the Mac's user stopped it. False when the connection ends, which says nothing about the files. */
    boolean stopped() {
        try {
            socket.setSoTimeout(0);
            return Arrays.equals(open(), new byte[] {STOPPED});
        } catch (IOException | GeneralSecurityException e) {
            return false;
        }
    }

    /** Tells the Mac that this phone's user stopped, so nothing more comes or is wanted. */
    void cancel() throws IOException, GeneralSecurityException {
        seal(new byte[] {STOPPED});
    }

    /** In case the Mac missed the end of the file's own connection. */
    void saved(byte[] file) throws IOException, GeneralSecurityException {
        seal(Crypto.concat(new byte[] {SAVED}, file));
    }

    void failed() throws IOException, GeneralSecurityException {
        seal(new byte[] {FAILED});
    }

    /** The last word before the files. `own` is null when this goes over a network already. */
    protected final void place(OwnNetwork own) throws IOException, GeneralSecurityException {
        if (own != null) {
            seal(own.make());
            socket.setSoTimeout(60_000); // the Mac needs a moment to join it
        }
        byte[] where = open();
        if (where.length < 2 || own == null && where.length > 2) throw new IOException("bad port");
        port = ByteBuffer.wrap(where).getShort() & 0xffff;
        if (where.length > 2) addresses = new String(where, 2, where.length - 2, StandardCharsets.US_ASCII).split(",");
    }

    protected final synchronized void seal(byte[] plain) throws IOException, GeneralSecurityException {
        write(Crypto.aes(Cipher.ENCRYPT_MODE, sendKey, sent++, plain));
    }

    protected final byte[] open() throws IOException, GeneralSecurityException {
        return Crypto.aes(Cipher.DECRYPT_MODE, receiveKey, got++, read());
    }

    protected final void write(byte[] b) throws IOException {
        socket.getOutputStream().write(ByteBuffer.allocate(2 + b.length).putShort((short) b.length).put(b).array());
    }

    protected final byte[] read() throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        int n = in.readUnsignedShort();
        if (n == 0 || n > 2048) throw new IOException("bad length");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    @Override public void close() throws IOException {
        socket.close();
    }
}
