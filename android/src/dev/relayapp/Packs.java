package dev.relayapp;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * What Keyless needs to understand speech. It is too large to be in the app for everybody, so it is fetched once, when Keyless is turned on, and
 * used only if it is exactly the file that this version of Relay was made for. The small lists of words are in the app. Main thread only.
 */
final class Packs {
    private static final String FROM = "https://github.com/SarcasticSphinx/relay/releases/download/keyless-1/";

    private record Pack(String name, long size, String sha) {}

    /**
     * English needs the most. The large model is made for phones that can multiply matrices (i8mm) and have memory to spare. It would take others too long,
     * so they get a smaller one.
     */
    private static final boolean LARGE = large();
    static final String ENGLISH = LARGE ? "english-pair.ken" : "english-small.ken";
    /** How much has to be fetched, and how much it is then, in MB. */
    static final int FETCHED = LARGE ? 380 : 100, KEPT = LARGE ? 440 : 110;

    private static final List<Pack> ALL = List.of(
            new Pack("vad.onnx", 2_204_103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
            new Pack("bn.tzf", 40_115_488, "4ffebaba81f6b29ea4a17e36c7027469b582ef53bd813c640176db3418bb8d04"),
            LARGE ? new Pack(ENGLISH, 395_144_611, "f7d9dd820e69de0500598c05ec0ef431dd7dd097f1e0465eb0331d83108192b6")
                    : new Pack(ENGLISH, 70_446_996, "ea9f8c1fe1b122f9edd0b413a846203588f928334155ae3dcaab6b1d089e71a5"));

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private Thread fetching;
    /** How much of it is there, in percent, and whether the last try failed. */
    private int percent;
    private boolean failed;

    Packs(Context context, Runnable changed) {
        this.context = context;
        this.changed = changed;
    }

    /** Before Android 13 no app but the keyboard can type for the user, and the library that listens is only made for 64-bit ARM. */
    static boolean fit() {
        return !Old.TWELVE && android.os.Process.is64Bit() && "arm64-v8a".equals(Build.SUPPORTED_ABIS[0]);
    }

    private static boolean large() {
        try {
            String memory = Files.readString(new File("/proc/meminfo").toPath()).replaceFirst("(?s)^\\D*(\\d+).*", "$1");
            return Long.parseLong(memory) > 5_000_000 && Files.readString(new File("/proc/cpuinfo").toPath()).contains(" i8mm");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static File folder(Context c) {
        return new File(c.getFilesDir(), "keyless");
    }

    static File file(Context c, String name) {
        return new File(folder(c), name);
    }

    /** A file gets its name only after it was checked. */
    static boolean ready(Context c) {
        for (Pack p : ALL) if (file(c, p.name).length() != p.size) return false;
        return true;
    }

    int percent() {
        return percent;
    }

    boolean failed() {
        return failed;
    }

    boolean fetching() {
        return fetching != null;
    }

    void fetch() {
        if (fetching != null || ready(context)) return;
        failed = false;
        percent = 0;
        fetching = new Thread(() -> {
            boolean all = true;
            try {
                folder(context).mkdirs();
                long before = 0, total = 0;
                for (Pack p : ALL) total += p.size;
                for (Pack p : ALL) {
                    if (file(context, p.name).length() != p.size) fetch(p, before, total);
                    before += p.size;
                }
                // what an earlier version of Relay used
                File[] old = folder(context).listFiles((f, n) -> ALL.stream().noneMatch(p -> p.name.equals(n)));
                if (old != null) for (File f : old) f.delete();
            } catch (IOException | NoSuchAlgorithmException e) {
                Log.w(PhoneLink.TAG, "Keyless: no language pack: " + e);
                all = false;
            }
            boolean good = all;
            main.post(() -> {
                fetching = null;
                failed = !good;
                changed.run();
            });
        }, "Keyless pack");
        fetching.start();
        changed.run();
    }

    private void fetch(Pack p, long before, long total) throws IOException, NoSuchAlgorithmException {
        File part = file(context, p.name + ".part");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] some = new byte[1 << 16];
        long had = 0;
        try (InputStream in = new DigestInputStream(new GZIPInputStream(open(p.name), 1 << 16), sha); OutputStream out = new FileOutputStream(part)) {
            for (int n; (n = in.read(some)) > 0; ) {
                if ((had += n) > p.size) throw new IOException("too long");
                out.write(some, 0, n);
                int now = (int) (100 * (before + had) / total);
                main.post(() -> {
                    if (now == percent) return;
                    percent = now;
                    changed.run();
                });
            }
        }
        if (!Crypto.hex(sha.digest()).equals(p.sha)) throw new IOException("not the right file: " + p.name);
        if (!part.renameTo(file(context, p.name))) throw new IOException("could not be kept");
    }

    /** From the app itself in a build for a test, see build.sh. */
    private InputStream open(String name) throws IOException {
        try {
            return context.getAssets().open("packs/" + name + ".bin");
        } catch (IOException e) {
            HttpURLConnection c = (HttpURLConnection) new URL(FROM + name + ".gz").openConnection();
            c.setConnectTimeout(15_000);
            c.setReadTimeout(20_000);
            if (c.getResponseCode() != 200) throw new IOException("answer " + c.getResponseCode());
            return c.getInputStream();
        }
    }

    void remove() {
        File[] all = folder(context).listFiles();
        if (all != null) for (File f : all) f.delete();
    }

    // ---- The lists in the app, and the words the user has put right, which stay on this phone

    static byte[] list(Context c, String name) {
        try (InputStream in = new GZIPInputStream(c.getAssets().open(name), 1 << 16)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static Roman roman(Context c) {
        Roman r = new Roman(list(c, "roman.bin"), list(c, "letters.bin"), list(c, "english.bin"));
        r.text("করছি। ট্রান্সপন্ডারের হাইপোথিসিসটা ডিকম্প্রেশনে।"); // the first ones are slow, above all those on no list
        return r;
    }

    static Set<String> everyday(Context c) {
        return new HashSet<>(List.of(new String(list(c, "everyday.bin"), java.nio.charset.StandardCharsets.UTF_8).split("\n")));
    }

    static Learned learned(Context c, Set<String> everyday) {
        Learned l = new Learned(everyday);
        for (Map.Entry<String, ?> e : c.getSharedPreferences("learned", Context.MODE_PRIVATE).getAll().entrySet()) l.words.put(e.getKey(), Learned.Right.of((String) e.getValue()));
        for (Map.Entry<String, ?> e : c.getSharedPreferences("names", Context.MODE_PRIVATE).getAll().entrySet()) l.names.all.put(e.getKey(), (Integer) e.getValue());
        return l;
    }

    /** What the user has saved about themself, in Relay. */
    static Details details(Context c) {
        Details d = new Details();
        for (Map.Entry<String, ?> e : new java.util.TreeMap<>(c.getSharedPreferences("details", Context.MODE_PRIVATE).getAll()).entrySet()) d.all.put(e.getKey(), (String) e.getValue());
        return d;
    }

    static void keep(Context c, Learned l) {
        var to = c.getSharedPreferences("learned", Context.MODE_PRIVATE).edit().clear();
        l.words.forEach((heard, right) -> to.putString(heard, right.toString()));
        to.apply();
        var names = c.getSharedPreferences("names", Context.MODE_PRIVATE).edit().clear();
        l.names.all.forEach(names::putInt);
        names.apply();
    }
}
