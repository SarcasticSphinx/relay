package dev.relayapp;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;

/** The phone's half of the protocol (see PROTOCOL.md). No Android classes, so it can be tested on the Mac. */
final class Link {
    interface Host {
        void send(byte[] message);
        void applyClip(String text);
        /** A picture copied on the Mac, as a compressed image file. */
        void applyPicture(byte[] picture);
        /** The Mac has the picture. */
        void pictureDelivered(int bytes, long millis);
        /** The Mac has the newest copy, whatever it is. */
        default void copyDelivered() {}
        /** Something about a file being shared; see Files. */
        void onFileMessage(byte type, byte[] body);
        /** The Mac asks the phone to start or stop ringing. */
        void ring(boolean on);
        /** This phone's name, shown on the Mac. */
        String deviceName();
        void macName(String name);
        byte[] loadKey();
        void saveKey(byte[] key);
        /** True only while the user has the pairing screen open. */
        boolean pairingAllowed();
        /** The 6-digit code to compare, or null when pairing ended. */
        void showCode(String code);
        void stateChanged();
    }

    static final byte PAIR_COMMIT = 1, PAIR_PHONE = 2, PAIR_REVEAL = 3, PAIR_REJECT = 5;
    static final byte HELLO = 0x10, NOT_READY = 0x11, SEALED = 0x20;
    static final byte IN_AUTH = 1, IN_CLIP = 2, IN_ACK = 3, IN_CODE = 4, IN_CODE_ACK = 5, IN_STATUS = 6, IN_RING = 7, IN_FINDABLE = 8, IN_NAME = 9,
            IN_PICTURE = 10, IN_PART = 11, IN_FILE = 12, IN_WHERE = 13, IN_FILE_RESULT = 14, IN_FILE_PART = 15,
            IN_NETWORK = 16, IN_NETWORK_IS = 17;
    static final byte VERSION = 1;
    static final long MAX_AGE_MS = 60 * 60 * 1000;
    static final long MAX_CODE_AGE_MS = 5 * 60 * 1000;
    static final int MAX_TEXT_BYTES = 512 * 1024, MAX_PICTURE_BYTES = 4 << 20;
    /** Pictures go in parts, so that other messages can pass in between. */
    static final int PART_BYTES = 16 * 1024;

    private final Host host;

    // Pairing in progress
    private KeyPair pairKeys;
    private byte[] commit, pairNonce, candidateKey;

    // Current encrypted session
    private byte[] sendKey, receiveKey;
    private long sendCounter, receiveCounter;
    private boolean secure;

    // Newest copy known to this device: a text or a picture
    private String lastText;
    private byte[] lastPicture;
    private long lastAt;
    private int clipId;
    private boolean unsent;
    /** The number of the newest copy if it came from the Mac, otherwise -1. */
    private long macClipId = -1;
    /** How much of the picture has been sent, or -1 when none is on its way. */
    private int pictureAt = -1;
    private long pictureStarted;

    // Picture arriving from the Mac
    private ByteArrayOutputStream incoming;
    private int incomingId, incomingSize;
    private long incomingAt;

    // Newest login code, until the Mac confirms it
    private String loginCode;
    private long loginCodeAt;
    private int loginCodeId;

    private byte[] status;

    Link(Host host) {
        this.host = host;
    }

    boolean isSecure() {
        return secure;
    }

    /** Call when the Bluetooth connection drops. A copy that was not confirmed is kept and sent next time. */
    void disconnected() {
        boolean wasPairing = pairKeys != null;
        endPairing();
        endSession();
        if (wasPairing) host.showCode(null);
        host.stateChanged();
    }

    void localCopy(String text) {
        if (text == null || text.isEmpty() || text.equals(lastText)) return;
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) return;
        newCopy(text, null);
    }

    /** A copy that stays on the phone. An older one from the Mac must still not replace it. */
    void keptCopy() {
        if (!unsent && pictureAt < 0) setCopy(null, null, System.currentTimeMillis());
    }

    void localPicture(byte[] picture) {
        if (picture.length == 0 || picture.length > MAX_PICTURE_BYTES || Arrays.equals(picture, lastPicture)) return;
        newCopy(null, picture);
    }

    /** Something the user chose to share, which goes to the Mac again even if it was the last thing sent. */
    void share(String text, byte[] picture) {
        lastText = null;
        lastPicture = null;
        if (text != null) localCopy(text);
        else localPicture(picture);
    }

    private void newCopy(String text, byte[] picture) {
        setCopy(text, picture, System.currentTimeMillis());
        clipId++;
        unsent = true;
        flush();
    }

    /** The newest copy replaces everything older, including a picture that is still on its way. */
    private void setCopy(String text, byte[] picture, long at) {
        lastText = text;
        lastPicture = picture;
        lastAt = at;
        unsent = false;
        pictureAt = -1;
        macClipId = -1;
    }

    /**
     * When a copy from the Mac was made, or -1 if something newer is known. Bluetooth delays blur the time a little, so
     * of two copies from the Mac the one with the higher number is newer.
     */
    private long newer(int id, long age) {
        long at = System.currentTimeMillis() - Math.max(0, age), n = id & 0xffffffffL;
        if (at >= lastAt) return at;
        return macClipId >= 0 && n > macClipId && lastAt - at < 5000 ? lastAt : -1;
    }

    /** How long ago the newest copy was made, in milliseconds. */
    long age() {
        return System.currentTimeMillis() - lastAt;
    }

    /** Puts a login code on the Mac's clipboard. The phone's own clipboard is left alone. */
    void sendCode(String code) {
        loginCode = code;
        loginCodeAt = System.currentTimeMillis();
        loginCodeId++;
        // The Mac's clipboard changes, so copying the same text again must be sent again.
        if (!unsent) {
            lastText = null;
            lastPicture = null;
        }
        flushCode();
    }

    /** Battery percentage and whether the phone is charging and ringing. Sent now if it changed, and on each connection. */
    void setStatus(int battery, boolean charging, boolean ringing) {
        byte[] now = {IN_STATUS, (byte) battery, (byte) ((charging ? 1 : 0) | (ringing ? 2 : 0))};
        if (Arrays.equals(now, status)) return;
        status = now;
        flushStatus();
    }

    void confirmPairing(boolean matches) {
        if (candidateKey == null) return;
        if (matches) host.saveKey(candidateKey);
        else host.send(new byte[] {PAIR_REJECT});
        endPairing();
        endSession();
        host.showCode(null);
        host.stateChanged();
    }

    void onMessage(byte[] m) {
        if (m.length == 0) return;
        try {
            handle(m[0], Arrays.copyOfRange(m, 1, m.length));
        } catch (GeneralSecurityException | RuntimeException e) {
            endSession();
            host.stateChanged();
        }
    }

    private void handle(byte type, byte[] body) throws GeneralSecurityException {
        switch (type) {
            case PAIR_COMMIT:
                if (!host.pairingAllowed() || body.length != 32) {
                    host.send(new byte[] {PAIR_REJECT});
                    return;
                }
                endSession();
                endPairing();
                commit = body;
                pairKeys = Crypto.newKeyPair();
                pairNonce = Crypto.random(16);
                host.send(Crypto.concat(new byte[] {PAIR_PHONE}, Crypto.encode(pairKeys.getPublic()), pairNonce));
                break;
            case PAIR_REVEAL:
                if (pairKeys == null || candidateKey != null || body.length != 81) return;
                if (!MessageDigest.isEqual(commit, Crypto.sha256(body))) {
                    host.send(new byte[] {PAIR_REJECT});
                    endPairing();
                    return;
                }
                byte[] macPub = Arrays.copyOf(body, 65), macNonce = Arrays.copyOfRange(body, 65, 81);
                candidateKey = Crypto.hkdf(Crypto.sharedSecret(pairKeys, macPub),
                        Crypto.concat(macNonce, pairNonce), "clipbridge pair v1");
                byte[] h = Crypto.sha256("clipbridge code v1".getBytes(StandardCharsets.UTF_8),
                        macPub, Crypto.encode(pairKeys.getPublic()), macNonce, pairNonce);
                long n = ByteBuffer.wrap(h).getInt() & 0xffffffffL;
                host.showCode(String.format(java.util.Locale.ROOT, "%06d", n % 1000000));
                break;
            case PAIR_REJECT:
                if (pairKeys != null) {
                    endPairing();
                    host.showCode(null);
                }
                break;
            case HELLO:
                byte[] key = host.loadKey();
                if (pairKeys != null || key == null || body.length != 17 || body[0] != VERSION) {
                    host.send(new byte[] {NOT_READY});
                    return;
                }
                endSession();
                byte[] mine = Crypto.random(16);
                byte[] salt = Crypto.concat(Arrays.copyOfRange(body, 1, 17), mine);
                receiveKey = Crypto.hkdf(key, salt, "mac to phone");
                sendKey = Crypto.hkdf(key, salt, "phone to mac");
                host.send(Crypto.concat(new byte[] {HELLO, VERSION}, mine));
                sendSealed(new byte[] {IN_AUTH});
                break;
            case SEALED:
                if (receiveKey == null || body.length < 8 + 16 + 1) return;
                long counter = ByteBuffer.wrap(body).getLong();
                if (counter != receiveCounter) throw new GeneralSecurityException("replayed or missing message");
                byte[] plain = Crypto.aes(Cipher.DECRYPT_MODE, receiveKey, counter, Arrays.copyOfRange(body, 8, body.length));
                receiveCounter++;
                if (!secure) {
                    secure = true;
                    host.stateChanged();
                    trySend(Crypto.concat(new byte[] {IN_NAME}, shortName(host.deviceName()).getBytes(StandardCharsets.UTF_8)));
                    flushStatus();
                    boolean codeFirst = loginCodeAt < lastAt;
                    if (codeFirst) flushCode();
                    flush();
                    if (!codeFirst) flushCode();
                }
                handleSealed(plain);
                break;
            default:
        }
    }

    private void handleSealed(byte[] plain) throws GeneralSecurityException {
        ByteBuffer b = ByteBuffer.wrap(plain);
        byte type = b.get();
        if (type == IN_CLIP) {
            int id = b.getInt();
            long at = newer(id, b.getLong());
            String text = new String(plain, b.position(), b.remaining(), StandardCharsets.UTF_8);
            // The most recent copy wins, whichever device it was made on.
            if (at >= 0 && !text.isEmpty()) {
                boolean changed = !text.equals(lastText);
                setCopy(text, null, at);
                macClipId = id & 0xffffffffL;
                if (changed) host.applyClip(text);
            }
            sendSealed(ByteBuffer.allocate(5).put(IN_ACK).putInt(id).array());
        } else if (type == IN_ACK) {
            if (b.getInt() == clipId && unsent) {
                unsent = false;
                if (lastPicture != null) host.pictureDelivered(lastPicture.length, System.currentTimeMillis() - pictureStarted);
                host.copyDelivered();
            }
        } else if (type == IN_PICTURE) {
            incomingId = b.getInt();
            incomingAt = newer(incomingId, b.getLong());
            incomingSize = b.getInt();
            boolean wanted = incomingAt >= 0 && incomingSize > 0 && incomingSize <= MAX_PICTURE_BYTES;
            incoming = wanted ? new ByteArrayOutputStream(incomingSize) : null;
            if (wanted) pictureAt = -1; // ours is older; leave the air to the newer one
            if (!wanted) sendSealed(ByteBuffer.allocate(5).put(IN_ACK).putInt(incomingId).array());
        } else if (type == IN_PART) {
            if (incoming == null || b.getInt() != incomingId) return;
            incoming.write(plain, b.position(), b.remaining());
            if (incoming.size() < incomingSize) return;
            byte[] picture = incoming.toByteArray();
            incoming = null;
            if (picture.length == incomingSize && incomingAt >= lastAt) {
                setCopy(null, picture, incomingAt);
                macClipId = incomingId & 0xffffffffL;
                host.applyPicture(picture);
            }
            sendSealed(ByteBuffer.allocate(5).put(IN_ACK).putInt(incomingId).array());
        } else if (type == IN_CODE_ACK) {
            if (b.getInt() == loginCodeId) loginCode = null;
        } else if (type >= IN_FILE && type <= IN_NETWORK_IS) {
            host.onFileMessage(type, Arrays.copyOfRange(plain, 1, plain.length));
        } else if (type == IN_RING) {
            host.ring(b.get() == 1);
        } else if (type == IN_NAME) {
            String name = shortName(new String(plain, 1, plain.length - 1, StandardCharsets.UTF_8));
            if (!name.isEmpty()) host.macName(name);
        }
    }

    private void flush() {
        if (!secure || !unsent) return;
        long age = Math.max(0, System.currentTimeMillis() - lastAt);
        if (age > MAX_AGE_MS) {
            unsent = false;
            return;
        }
        if (lastPicture == null) {
            sendText(IN_CLIP, clipId, age, lastText);
            return;
        }
        pictureAt = 0;
        pictureStarted = System.currentTimeMillis();
        trySend(ByteBuffer.allocate(17).put(IN_PICTURE).putInt(clipId).putLong(age).putInt(lastPicture.length).array());
        sendMore();
    }

    /** Returns whether the Mac is connected and the message was sent. */
    boolean sendFileMessage(byte type, byte[] body) {
        if (secure) trySend(Crypto.concat(new byte[] {type}, body));
        return secure;
    }

    /** Sends the next part of a picture, if one is on its way. Called whenever Bluetooth has room again. */
    boolean sendMore() {
        if (!secure || pictureAt < 0 || lastPicture == null) return false;
        int n = Math.min(PART_BYTES, lastPicture.length - pictureAt), from = pictureAt;
        pictureAt = from + n < lastPicture.length ? from + n : -1;
        trySend(ByteBuffer.allocate(5 + n).put(IN_PART).putInt(clipId).put(lastPicture, from, n).array());
        return true;
    }

    private void flushCode() {
        if (!secure || loginCode == null) return;
        long age = Math.max(0, System.currentTimeMillis() - loginCodeAt);
        if (age > MAX_CODE_AGE_MS) loginCode = null;
        else sendText(IN_CODE, loginCodeId, age, loginCode);
    }

    /** Asks the Mac to let Android's device picker find it, or to stop. */
    void setMacFindable(boolean on) {
        if (secure) trySend(new byte[] {IN_FINDABLE, (byte) (on ? 1 : 0)});
    }

    private static String shortName(String s) {
        s = s == null ? "" : s.replaceAll("\\p{Cntrl}", "").trim();
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    private void flushStatus() {
        if (secure && status != null) trySend(status);
    }

    private void sendText(byte type, int id, long age, String s) {
        byte[] text = s.getBytes(StandardCharsets.UTF_8);
        trySend(ByteBuffer.allocate(13 + text.length).put(type).putInt(id).putLong(age).put(text).array());
    }

    private void trySend(byte[] plain) {
        try {
            sendSealed(plain);
        } catch (GeneralSecurityException e) {
            endSession();
        }
    }

    private void sendSealed(byte[] plain) throws GeneralSecurityException {
        long c = sendCounter++;
        byte[] sealed = Crypto.aes(Cipher.ENCRYPT_MODE, sendKey, c, plain);
        host.send(ByteBuffer.allocate(9 + sealed.length).put(SEALED).putLong(c).put(sealed).array());
    }

    private void endPairing() {
        pairKeys = null;
        commit = pairNonce = candidateKey = null;
    }

    private void endSession() {
        sendKey = receiveKey = null;
        sendCounter = receiveCounter = 0;
        secure = false;
        pictureAt = -1;
        incoming = null;
    }
}
