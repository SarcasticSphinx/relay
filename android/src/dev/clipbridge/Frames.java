package dev.clipbridge;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Splits messages into Bluetooth-sized packets and joins them again. Packet = flags byte (1=first, 2=last) + data. */
final class Frames {
    static final int MAX_MESSAGE = 1 << 20;

    static List<byte[]> split(byte[] message, int packetSize) {
        int room = Math.max(1, packetSize - 1);
        List<byte[]> out = new ArrayList<>();
        int at = 0;
        do {
            int n = Math.min(room, message.length - at);
            byte[] p = new byte[n + 1];
            p[0] = (byte) ((at == 0 ? 1 : 0) | (at + n >= message.length ? 2 : 0));
            System.arraycopy(message, at, p, 1, n);
            out.add(p);
            at += n;
        } while (at < message.length);
        return out;
    }

    private ByteArrayOutputStream buffer;

    /** Returns a whole message once its last packet arrives, otherwise null. */
    byte[] add(byte[] packet) {
        if (packet.length == 0) return null;
        if ((packet[0] & 1) != 0) buffer = new ByteArrayOutputStream();
        if (buffer == null) return null;
        if (buffer.size() + packet.length - 1 > MAX_MESSAGE) {
            buffer = null;
            return null;
        }
        buffer.write(packet, 1, packet.length - 1);
        if ((packet[0] & 2) == 0) return null;
        byte[] whole = buffer.toByteArray();
        buffer = null;
        return whole;
    }

    void reset() {
        buffer = null;
    }
}
