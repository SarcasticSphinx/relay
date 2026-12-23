package dev.clipbridge;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;

/** An encrypted connection to a Mac this phone is not paired with (see PROTOCOL.md). No Android classes, so it can be tested on the Mac. */
final class NearbyWire implements Closeable {
    /** One file to send, with the key it travels under. */
    record Item(byte[] id, byte[] key, String name, long size) {}

    static final int ACCEPT = 1, ALWAYS = 2, DECLINE = 3, FULL = 4, BUSY = 5;

    /** Null when both sides kept a key; otherwise the 6 digits that must be the same on both screens. */
    final String code;
    /** To keep if the Mac always accepts this phone. */
    final byte[] keep;
    private final Socket socket;
    private final byte[] sendKey, receiveKey;
    private long sent, got;

    /** `kept` is the key from an earlier time with this Mac, or null. */
    NearbyWire(Socket s, byte[] kept) throws IOException, GeneralSecurityException {
        socket = s;
        s.setSoTimeout(10000);
        KeyPair mine = Crypto.newKeyPair();
        byte[] reveal = Crypto.concat(Crypto.encode(mine.getPublic()), Crypto.random(16));
        write(Crypto.concat("RLY1".getBytes(StandardCharsets.US_ASCII), kept == null ? new byte[8] : id(kept), Crypto.sha256(reveal)));
        byte[] answer = read();
        if (answer.length != 82) throw new IOException("unexpected answer");
        boolean known = answer[0] == 1 && kept != null;
        byte[] macPub = Arrays.copyOfRange(answer, 1, 66), nonces = Crypto.concat(Arrays.copyOfRange(reveal, 65, 81), Arrays.copyOfRange(answer, 66, 82));
        write(reveal);
        byte[] secret = Crypto.sharedSecret(mine, macPub);
        byte[] key = Crypto.hkdf(known ? Crypto.concat(secret, kept) : secret, nonces, "relay nearby v1");
        sendKey = Crypto.hkdf(key, nonces, "phone to mac");
        receiveKey = Crypto.hkdf(key, nonces, "mac to phone");
        keep = Crypto.hkdf(key, nonces, "relay nearby keep");
        byte[] h = Crypto.sha256("relay nearby code v1".getBytes(StandardCharsets.US_ASCII), Arrays.copyOf(reveal, 65), macPub, nonces);
        code = known ? null : String.format(java.util.Locale.ROOT, "%06d", Integer.toUnsignedLong(ByteBuffer.wrap(h).getInt()) % 1_000_000);
    }

    /** Different for every Mac, so that it says nothing to others. */
    private static byte[] id(byte[] kept) throws GeneralSecurityException {
        return Arrays.copyOf(Crypto.sha256("relay nearby id".getBytes(StandardCharsets.US_ASCII), kept), 8);
    }

    /** Asks the Mac, whose user may need a minute. */
    int offer(int count, long size, String phone) throws IOException, GeneralSecurityException {
        byte[] name = phone.getBytes(StandardCharsets.UTF_8);
        name = Arrays.copyOf(name, Math.min(name.length, 180));
        seal(ByteBuffer.allocate(10 + name.length).putShort((short) count).putLong(size).put(name).array());
        socket.setSoTimeout(75000);
        byte[] sealed = read(), plain = Crypto.aes(Cipher.DECRYPT_MODE, receiveKey, got++, sealed);
        socket.setSoTimeout(30000);
        return plain.length == 1 ? plain[0] : DECLINE;
    }

    /** Names the files and returns the port where the Mac takes them, one after the other. */
    int announce(List<Item> files) throws IOException, GeneralSecurityException {
        for (Item f : files) {
            byte[] n = f.name.getBytes(StandardCharsets.UTF_8);
            seal(ByteBuffer.allocate(44 + n.length).put(f.id).putLong(f.size).put(f.key).put(n).array());
        }
        byte[] port = Crypto.aes(Cipher.DECRYPT_MODE, receiveKey, got++, read());
        if (port.length != 2) throw new IOException("unexpected answer");
        return ByteBuffer.wrap(port).getShort() & 0xffff;
    }

    /** Waits, and is true when the Mac's user stopped it. False when the connection ends, which says nothing about the files. */
    boolean stopped() {
        try {
            socket.setSoTimeout(0);
            return Arrays.equals(Crypto.aes(Cipher.DECRYPT_MODE, receiveKey, got++, read()), new byte[] {0});
        } catch (IOException | GeneralSecurityException e) {
            return false;
        }
    }

    /** Tells the Mac that nothing more comes. */
    void cancel() throws IOException, GeneralSecurityException {
        seal(new byte[] {0});
    }

    private void seal(byte[] plain) throws IOException, GeneralSecurityException {
        write(Crypto.aes(Cipher.ENCRYPT_MODE, sendKey, sent++, plain));
    }

    private void write(byte[] b) throws IOException {
        socket.getOutputStream().write(ByteBuffer.allocate(2 + b.length).putShort((short) b.length).put(b).array());
    }

    private byte[] read() throws IOException {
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
