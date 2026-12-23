package dev.clipbridge;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.LongConsumer;
import javax.crypto.Cipher;

/** One file over a direct connection to the Mac (see PROTOCOL.md). No Android classes, so it can be tested on the Mac. */
final class FileWire {
    static final int CHUNK = 128 * 1024;

    interface Save {
        void run() throws IOException;
    }

    private static byte[] derive(byte[] key, byte[] id, String what) throws GeneralSecurityException {
        return Crypto.hkdf(key, id, "relay file " + what);
    }

    /** Sends a file and returns once the Mac has saved it. */
    static void put(Socket s, byte[] id, byte[] key, InputStream file, long size, LongConsumer progress)
            throws IOException, GeneralSecurityException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), CHUNK + 32));
        out.write(derive(key, id, "token"));
        byte[] data = derive(key, id, "data"), plain = new byte[1 + CHUNK];
        long sent = 0, counter = 0;
        do {
            int want = (int) Math.min(CHUNK, size - sent), n = file.readNBytes(plain, 1, want);
            if (n < want) throw new EOFException("the file became shorter");
            sent += n;
            plain[0] = (byte) (sent == size ? 1 : 0);
            byte[] sealed = Crypto.aes(Cipher.ENCRYPT_MODE, data, counter++, n == CHUNK ? plain : Arrays.copyOf(plain, n + 1));
            out.writeInt(sealed.length);
            out.write(sealed);
            progress.accept(sent);
        } while (sent < size);
        out.flush();
        byte[] done = new DataInputStream(s.getInputStream()).readNBytes(32);
        if (!MessageDigest.isEqual(done, derive(key, id, "done"))) throw new IOException("the Mac did not save it");
    }

    /** Receives a file, saves it, and only then tells the Mac. */
    static void get(Socket s, byte[] id, byte[] key, OutputStream file, long size, Save save, LongConsumer progress)
            throws IOException, GeneralSecurityException {
        OutputStream out = s.getOutputStream();
        out.write(derive(key, id, "token"));
        out.flush();
        DataInputStream in = new DataInputStream(s.getInputStream());
        byte[] data = derive(key, id, "data");
        long got = 0, counter = 0;
        for (boolean last = false; !last; ) {
            int n = in.readInt();
            if (n < 17 || n > CHUNK + 17) throw new IOException("bad length");
            byte[] sealed = new byte[n];
            in.readFully(sealed);
            byte[] plain = Crypto.aes(Cipher.DECRYPT_MODE, data, counter++, sealed);
            got += plain.length - 1;
            last = plain[0] == 1;
            if (got > size || last && got != size) throw new IOException("wrong size");
            file.write(plain, 1, plain.length - 1);
            progress.accept(got);
        }
        save.run();
        out.write(derive(key, id, "done"));
        out.flush();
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
