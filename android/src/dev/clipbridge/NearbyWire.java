package dev.clipbridge;

import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.List;

/** This phone sends files to a Mac it is not paired with. */
final class NearbyWire extends NearbySession {
    /** `kept` is the key from an earlier time with this Mac, or null. */
    NearbyWire(Socket s, byte[] kept) throws IOException, GeneralSecurityException {
        super(s);
        KeyPair mine = Crypto.newKeyPair();
        byte[] reveal = Crypto.concat(Crypto.encode(mine.getPublic()), Crypto.random(16));
        write(Crypto.concat("RLY1".getBytes(StandardCharsets.US_ASCII), kept == null ? new byte[8] : id(kept), Crypto.sha256(reveal)));
        byte[] answer = read();
        if (answer.length != 82) throw new IOException("unexpected answer");
        byte[] macPub = Arrays.copyOfRange(answer, 1, 66), nonces = Crypto.concat(Arrays.copyOfRange(reveal, 65, 81), Arrays.copyOfRange(answer, 66, 82));
        write(reveal);
        agree(Crypto.sharedSecret(mine, macPub), answer[0] == 1 ? kept : null, Arrays.copyOf(reveal, 65), macPub, nonces, "relay nearby");
    }

    /** Asks the Mac, whose user may need a minute. */
    int offer(int count, long size, String phone) throws IOException, GeneralSecurityException {
        byte[] name = phone.getBytes(StandardCharsets.UTF_8);
        name = Arrays.copyOf(name, Math.min(name.length, 180));
        seal(ByteBuffer.allocate(10 + name.length).putShort((short) count).putLong(size).put(name).array());
        socket.setSoTimeout(75000);
        byte[] answer = open();
        socket.setSoTimeout(30000);
        return answer.length == 1 ? answer[0] : DECLINE;
    }

    /** Names the files and returns the port where the Mac takes them, one after the other. */
    int announce(List<Item> files) throws IOException, GeneralSecurityException {
        for (Item f : files) {
            byte[] n = f.name().getBytes(StandardCharsets.UTF_8);
            seal(ByteBuffer.allocate(44 + n.length).put(f.id()).putLong(f.size()).put(f.key()).put(n).array());
        }
        byte[] port = open();
        if (port.length != 2) throw new IOException("unexpected answer");
        return ByteBuffer.wrap(port).getShort() & 0xffff;
    }
}
