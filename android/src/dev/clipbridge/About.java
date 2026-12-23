package dev.clipbridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

/** What a device tells others nearby about itself over Bluetooth: `version 1 | channel 2 | id 8 | paired 8 | name`. */
record About(int channel, String id, String paired, String name) {
    private static final String NONE = "0000000000000000";

    byte[] bytes() {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        n = Arrays.copyOf(n, Math.min(n.length, 180));
        HexFormat hex = HexFormat.of();
        return ByteBuffer.allocate(19 + n.length).put((byte) 1).putShort((short) channel).put(hex.parseHex(id))
                .put(hex.parseHex(paired == null || paired.length() != 16 ? NONE : paired)).put(n).array();
    }

    /** The start of `paired`, for everybody to see without asking. */
    byte[] partner() {
        return Arrays.copyOfRange(bytes(), 11, 15);
    }

    /** Null if it is something else. */
    static About of(byte[] b) {
        if (b == null || b.length < 20 || b[0] != 1) return null;
        HexFormat hex = HexFormat.of();
        String paired = hex.formatHex(b, 11, 19);
        return new About((b[1] & 0xff) << 8 | b[2] & 0xff, hex.formatHex(b, 3, 11), paired.equals(NONE) ? null : paired,
                NearbySession.clean(new String(b, 19, b.length - 19, StandardCharsets.UTF_8)));
    }
}
