package dev.relayapp;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class Crypto {
    private static final SecureRandom RANDOM = new SecureRandom();

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        ByteBuffer b = ByteBuffer.allocate(n);
        for (byte[] p : parts) b.put(p);
        return b.array();
    }

    // Java's own HexFormat came with Android 14.
    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte v : b) s.append(Character.forDigit(v >> 4 & 15, 16)).append(Character.forDigit(v & 15, 16));
        return s.toString();
    }

    static byte[] unhex(String s) {
        if (s.length() % 2 != 0) throw new IllegalArgumentException("odd length");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int high = Character.digit(s.charAt(2 * i), 16), low = Character.digit(s.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) throw new IllegalArgumentException("not hexadecimal");
            b[i] = (byte) (high << 4 | low);
        }
        return b;
    }

    static byte[] sha256(byte[]... parts) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(concat(parts));
    }

    static KeyPair newKeyPair() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    /** 65-byte uncompressed point: 04 | x | y. */
    static byte[] encode(PublicKey key) {
        ECPoint w = ((ECPublicKey) key).getW();
        return concat(new byte[] {4}, fixed(w.getAffineX()), fixed(w.getAffineY()));
    }

    private static byte[] fixed(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        int n = Math.min(32, raw.length);
        System.arraycopy(raw, raw.length - n, out, 32 - n, n);
        return out;
    }

    static byte[] sharedSecret(KeyPair mine, byte[] theirs) throws GeneralSecurityException {
        if (theirs.length != 65 || theirs[0] != 4) throw new InvalidKeyException("bad point");
        ECParameterSpec spec = ((ECPublicKey) mine.getPublic()).getParams();
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(theirs, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(theirs, 33, 65));
        BigInteger p = ((ECFieldFp) spec.getCurve().getField()).getP();
        BigInteger rhs = x.pow(3).add(spec.getCurve().getA().multiply(x)).add(spec.getCurve().getB()).mod(p);
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0 || !y.multiply(y).mod(p).equals(rhs))
            throw new InvalidKeyException("point not on curve");
        PublicKey pub = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(mine.getPrivate());
        ka.doPhase(pub, true);
        return ka.generateSecret();
    }

    /** HKDF-SHA256 with a 32-byte output. */
    static byte[] hkdf(byte[] secret, byte[] salt, String info) throws GeneralSecurityException {
        byte[] prk = hmac(salt, secret);
        return hmac(prk, concat(info.getBytes(StandardCharsets.UTF_8), new byte[] {1}));
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    static byte[] aes(int mode, byte[] key, long counter, byte[] data) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        start(c, mode, key, counter);
        return c.doFinal(data);
    }

    static void start(Cipher c, int mode, byte[] key, long counter) throws GeneralSecurityException {
        byte[] nonce = ByteBuffer.allocate(12).putInt(0).putLong(counter).array();
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    }
}
