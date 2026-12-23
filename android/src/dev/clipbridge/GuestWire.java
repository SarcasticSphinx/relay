package dev.clipbridge;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;

/** A Mac this phone is not paired with wants to send it files. Making one of these waits until the Mac has said how much. */
final class GuestWire extends NearbySession {
    final String mac;
    final int count;
    final long size;
    /** Where the Mac hands the files out, one after the other. Set by `files`. */
    int port;

    /** `keys` returns the key kept under an id, or null. */
    GuestWire(Socket s, UnaryOperator<byte[]> keys) throws IOException, GeneralSecurityException {
        super(s);
        // The Mac commits to its key first, so nobody in between can search for a matching code.
        byte[] first = read();
        if (first.length != 44 || !new String(first, 0, 4, StandardCharsets.US_ASCII).equals("RLP1")) throw new IOException("unexpected start");
        byte[] kept = keys.apply(Arrays.copyOfRange(first, 4, 12));
        KeyPair mine = Crypto.newKeyPair();
        byte[] pub = Crypto.encode(mine.getPublic()), nonce = Crypto.random(16);
        write(Crypto.concat(new byte[] {(byte) (kept == null ? 0 : 1)}, pub, nonce));
        byte[] reveal = read();
        if (reveal.length != 81 || !MessageDigest.isEqual(Crypto.sha256(reveal), Arrays.copyOfRange(first, 12, 44))) throw new IOException("unexpected key");
        byte[] macPub = Arrays.copyOf(reveal, 65);
        agree(Crypto.sharedSecret(mine, macPub), kept, macPub, pub, Crypto.concat(Arrays.copyOfRange(reveal, 65, 81), nonce), "relay nearby to phone");
        // Opening this also proves that a known Mac has the kept key.
        ByteBuffer offer = ByteBuffer.wrap(open());
        if (offer.remaining() <= 10) throw new IOException("bad offer");
        count = offer.getShort() & 0xffff;
        size = offer.getLong();
        mac = clean(StandardCharsets.UTF_8.decode(offer).toString());
        if (count < 1 || count > 1000 || size < 0) throw new IOException("bad offer");
    }

    /** While the user thinks: waits up to `ms`, and is true when the Mac has hung up. It has nothing to say yet. */
    boolean gone(int ms) {
        try {
            socket.setSoTimeout(ms);
            socket.getInputStream().read();
            return true;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    void answer(int a) throws IOException, GeneralSecurityException {
        seal(new byte[] {(byte) a});
    }

    /** The names of the files, once the Mac's user has compared the code as well. No more than what was agreed to. */
    List<Item> files() throws IOException, GeneralSecurityException {
        socket.setSoTimeout(code == null ? 30_000 : 90_000);
        List<Item> all = new ArrayList<>();
        long left = size;
        for (int i = 0; i < count; i++) {
            ByteBuffer b = ByteBuffer.wrap(open());
            if (b.remaining() <= 44) throw new IOException("bad file");
            byte[] id = new byte[4], key = new byte[32];
            b.get(id);
            long bytes = b.getLong();
            b.get(key);
            if (bytes < 0 || bytes > left) throw new IOException("more than agreed");
            left -= bytes;
            all.add(new Item(id, key, FileWire.safeName(StandardCharsets.UTF_8.decode(b).toString()), bytes));
            socket.setSoTimeout(10_000);
        }
        byte[] where = open();
        if (where.length != 2) throw new IOException("bad port");
        port = ByteBuffer.wrap(where).getShort() & 0xffff;
        return all;
    }
}
