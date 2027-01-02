package dev.relayapp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keyless’s ear: listens from start() to stop(), and says what it heard sentence by sentence. The sound is only ever in memory. It stays there until the
 * user has put right what they want to, as that depends on how it was said, and the last few seconds for two minutes, as the next words may go on there.
 */
final class Ear {
    interface Heard {
        void level(float loud);
        /** The next sentence, where the user's own words go in it, and the mark behind what was said before it, if that is known only now; else null. */
        void text(String sentence, List<Learned.Place> places, String behind);
        /** All words are out. `silent` is that Android gave nothing but silence. */
        void done(boolean silent, String problem);
    }

    static { System.loadLibrary("keyless"); }
    private static native void pin(long cores);
    private static native long load(String asr, String vad, int threads);
    private static native void unload(long models);
    private static native long open(long models, String language, int beam, boolean low);
    private static native String push(long session, float[] sound, int n);
    private static native String finish(long session);
    /** More follows after all, as if the user had only paused. */
    private static native void resume(long session);
    private static native void louder(long session, float times);
    private static native float quiet(long session);
    private static native void close(long session);
    /** How well each line of `texts` fits from the one second to the other, next to what the pack hears there; nothing where it hears no word. */
    private static native float[] fit(long models, String language, float[] sound, int n, float from, float until, String texts);
    /** The larger model, which knows only English. */
    private static native long loadEnglish(String file, int threads);
    private static native void unloadEnglish(long model);
    private static native String hearEnglish(long model, float[] sound, int n);
    private static native float[] fitEnglish(long model, float[] sound, int n, float from, float until, String texts);

    static final int RATE = 16000, STEP = RATE / 10;
    /** What a session takes at a time. */
    private static final int FRAME = RATE / 25;
    /** Ten minutes, in steps. */
    private static final int LONGEST = 6000;
    private static final int THREADS = 2, FAST = 4, BEAM = 4;
    /** How much of the sound around a word tells how well another one fits, in seconds, and how many ways to write that are tried. */
    private static final double AROUND = 2;
    /**
     * How much of what was said before is heard again together with an English sentence, and how long the pause between them is then, in seconds: whoever
     * stops to think goes on with the same sentence.
     */
    private static final double BEFORE = 5, GAP = 0.2;
    private static final int WAYS = 8, STILL = RATE * 3 / 10;
    /** How English a sentence in Bangla letters has to be for the English model to hear it as well, and how sure that has to be of it then: the less, the more English it is. */
    private static final double MAYBE = 0.25, SURE = -0.25;
    /** The user has two minutes to put something right, or to go on. After that the sound is gone in any case. */
    private static final long KEPT = 130_000;
    private static final long CORES = cores();
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper()), worker;
    /** The two models stay open for a while. Only the thread for English uses the second one. */
    private long forBangla, forEnglish;
    /** What is still there of the sound, how much that is, and how much there was before it. */
    private short[] sound;
    private int heard, past;
    /** It stays for a while once the last words are out. */
    private long session;
    /** The sentences in each language since the start, and the longest second hearing. */
    private int bangla, english;
    /** "auto", "bn" or "en". */
    private String language;
    private Learned learned;
    /** They tell which words are English. Null until they are there. */
    private Roman lists;
    private long again;
    /** Where the last sentence ended, in seconds. */
    private double cut;
    /** The words that are not final yet, and from when until when they were said. */
    private String open = "";
    private double opened, ended;
    /** Whether this pause was already used for a guess. */
    private boolean asked;
    /** What the English model makes of them, together with what was said before. It hears that while the user pauses, so that it is there when they stop. */
    private record Guess(double from, double until, List<Part> before, Future<Better> better) {}
    /** The mark is the one behind what was said before; null if that wasn't heard as well. `sure` is near 0 where the model has no doubt. */
    private record Better(List<Learned.Said> words, String mark, double sure) {}
    private Guess guess;
    /** All of those that were used. */
    private final List<Guess> used = new ArrayList<>();
    /** From when until when the English was said that came last, from the start of its last sentence. */
    private record Part(double from, double until) {}
    private final List<Part> before = new ArrayList<>();
    /** Some of the sound, and the second at which it begins. */
    private record Clip(float[] x, double at) {}
    /** The English model has a thread of its own, next to the Bangla one. */
    private final ExecutorService second = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(-8);
        pin(CORES);
        r.run();
    }, "Keyless English"));
    private volatile boolean on;
    /** From the start until the last words are out. */
    private boolean working;
    private volatile long stopped;

    Ear(Context context) {
        this.context = context;
        HandlerThread t = new HandlerThread("Keyless", -8);
        t.start();
        worker = new Handler(t.getLooper());
        worker.post(() -> pin(CORES));
    }

    /** All but the slowest kind of the phone's cores, a bit for each; 0 leaves it to Android. */
    private static long cores() {
        long[] fast = new long[Math.min(63, Runtime.getRuntime().availableProcessors())];
        long least = Long.MAX_VALUE, cores = 0;
        for (int i = 0; i < fast.length; i++) try {
            fast[i] = Long.parseLong(Files.readString(new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq").toPath()).trim());
            least = Math.min(least, fast[i]);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
        for (int i = 0; i < fast.length; i++) if (fast[i] > least) cores |= 1L << i;
        return Long.bitCount(cores) < THREADS ? 0 : cores;
    }

    /** So that the first words need not wait for it. */
    void prepare(String language) {
        worker.post(() -> {
            openBangla();
            if (!"bn".equals(language)) second.execute(this::openEnglish);
        });
    }

    /** Gives the models' memory back. */
    void rest() {
        worker.post(() -> {
            over.run();
            if (forBangla != 0) unload(forBangla);
            forBangla = 0;
            withEnglish(() -> {
                unloadEnglish(forEnglish);
                forEnglish = 0;
            });
        });
    }

    /** Only if the English model is open. */
    private void withEnglish(Runnable what) {
        try {
            second.execute(() -> {
                if (forEnglish != 0) what.run();
            });
        } catch (RejectedExecutionException e) {
            // closed already
        }
    }

    /** For good. */
    void close() {
        stop();
        rest();
        worker.post(() -> {
            second.shutdown();
            worker.getLooper().quitSafely();
        });
    }

    private long openBangla() {
        if (forBangla == 0) forBangla = load(Packs.file(context, "bn.tzf").getPath(), Packs.file(context, "vad.onnx").getPath(), THREADS);
        return forBangla;
    }

    private long openEnglish() {
        if (forEnglish == 0) forEnglish = loadEnglish(Packs.file(context, Packs.ENGLISH).getPath(), FAST);
        return forEnglish;
    }

    boolean working() {
        return working;
    }

    boolean listening() {
        return on;
    }

    void stop() {
        if (!on) return;
        stopped = SystemClock.uptimeMillis();
        on = false;
    }

    /**
     * Without the `lists`, English that comes out in Bangla letters stays so. `goesOn` is that the words come right behind the last ones, so it listens as if
     * the user had only paused, unless that was too long ago.
     */
    @SuppressLint("MissingPermission")
    void start(String language, KeylessNear near, Learned learned, Roman lists, boolean goesOn, Heard to) {
        on = true;
        BlockingQueue<short[]> sound = new ArrayBlockingQueue<>(LONGEST + 10);
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            on = false;
            mic.release();
            to.done(false, "Another app is using the microphone");
            return;
        }
        working = true;
        mic.startRecording();
        new Thread(() -> {
            // What was said right before the tap on Stop is still on its way.
            Loudness loudness = new Loudness();
            int often = RATE / Loudness.RATE;
            for (int late = 0, steps = 0; on || late < 2; late += on ? 0 : 1) {
                if (++steps == LONGEST) stop();
                short[] s = new short[STEP];
                int n = 0;
                for (int more; n < STEP && (more = mic.read(s, n, often)) > 0; n += more) {
                    float loud = loudness.of(s, n, more);
                    main.post(() -> to.level(loud));
                }
                if (n == 0) break;
                sound.offer(n == STEP ? s : Arrays.copyOf(s, n));
            }
            stop(); // also if Android took the microphone away
            mic.stop();
            mic.release();
            sound.offer(new short[0]);
        }, "Keyless microphone").start();
        worker.post(() -> {
            this.learned = learned;
            this.lists = lists;
            hear(language, goesOn, near, sound, to);
        });
    }

    /**
     * The Bangla pack listens. It writes English in English letters, though not well, so a sentence that comes out that way is heard once more by the
     * English model. So each sentence can be in the other language.
     */
    private void hear(String language, boolean goesOn, KeylessNear near, BlockingQueue<short[]> from, Heard to) {
        worker.removeCallbacks(over);
        if (!goesOn || session == 0 || !language.equals(this.language)) over.run();
        letGo();
        this.language = language;
        if (!"bn".equals(language)) second.execute(this::openEnglish);
        if (session != 0) resume(session);
        else if (openBangla() != 0) session = open(forBangla, "bn", BEAM, true);
        int began = past + heard;
        bangla = english = 0;
        again = 0;
        open = "";
        guess = null;
        asked = false;
        opened = ended = 0;
        boolean silent = true;
        try {
            // The model misses a word that begins at once, so it hears a moment of near silence first.
            take(new short[STILL], to);
            for (short[] s; (s = from.take()).length > 0; ) {
                for (short v : s) silent &= v == 0;
                s = near.hear(s);
                if (s.length == 0) continue;
                louder(session, near.louder());
                take(s, to);
                if (pause()) guess = guess(Math.max(opened - 0.25, cut), now());
            }
            short[] rest = near.finish();
            louder(session, near.louder());
            if (rest.length > 0) take(rest, to);
            long last = SystemClock.uptimeMillis();
            // What is clearly English need not wait for the Bangla pack to be done with it. What may be English is heard by both at once.
            Better said = NOTHING;
            boolean sure = sure(open);
            if (session != 0 && (sure || share(open) >= MAYBE)) {
                double since = Math.max(opened - 0.25, cut);
                if (guess == null || Math.abs(guess.from - since) >= 0.3) guess = guess(since, now());
                if (sure) said = get(guess);
            }
            long finished = SystemClock.uptimeMillis();
            if (!said.words.isEmpty()) {
                english++;
                again = finished - last;
                used.add(guess);
                cut = said.words.get(said.words.size() - 1).until();
                keep(said.words, said.mark);
                tell(said.words, said.mark, to);
            } else if (session != 0) {
                say(finish(session), to);
                add(new short[(FRAME - (past + heard) % FRAME) % FRAME]); // as it does
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        float seconds = (past + heard - began) / (float) RATE - 0.3f;
        boolean nothing = silent && seconds > 0;
        long until = stopped;
        String how = bangla + " Bangla, " + english + " English, again in " + again + " ms";
        worker.postDelayed(over, KEPT);
        main.post(() -> {
            working = false;
            // Only times are in the log, never what was said.
            Log.i(PhoneLink.TAG, String.format(java.util.Locale.ROOT, "Keyless: %.1f s, %d ms after the end, %s", seconds, SystemClock.uptimeMillis() - until, how));
            to.done(nothing, session == 0 ? "Keyless could not open its language pack" : null);
        });
    }

    private void add(short[] s) {
        if (sound == null || heard + s.length > sound.length) sound = Arrays.copyOf(sound == null ? s : sound, 2 * heard + RATE * 30);
        System.arraycopy(s, 0, sound, heard, s.length);
        heard += s.length;
    }

    private void take(short[] s, Heard to) {
        add(s);
        if (session != 0) say(push(session, floats(new float[s.length], 0, heard - s.length, heard), s.length), to);
    }

    /** Puts a part of the sound into x. */
    private float[] floats(float[] x, int at, int from, int until) {
        for (int i = from; i < until; i++) x[at + i - from] = sound[i] / 32768f;
        return x;
    }

    /** Whether the user has just been quiet for 0.4 seconds, as the voice detector hears it. Once they went on, what was guessed before is of no use. */
    private boolean pause() {
        if (session == 0) return false;
        double quiet = quiet(session);
        if (guess != null && (now() - quiet > guess.until - 0.3 || ended > guess.until - 0.1)) guess = null;
        boolean now = quiet >= 0.4 && !asked && (sure(open) || share(open) >= MAYBE);
        asked = now || asked && quiet >= 0.4;
        return now;
    }

    private double now() {
        return (past + heard) / (double) RATE;
    }

    /** Only whole sentences are said, as they don't change any more. */
    private void say(String events, Heard to) {
        if (events == null || events.length() < 3) return;
        try {
            JSONArray all = new JSONArray(events);
            String mark = null;
            for (int i = 0; i < all.length(); i++) {
                JSONObject e = all.getJSONObject(i);
                String type = e.optString("type");
                if (type.equals("mark")) mark = e.getString("text");
                if (type.equals("partial")) {
                    List<Learned.Said> now = words(e.getJSONArray("tail"), 0, false, words(e.getJSONArray("open"), 0, false, new ArrayList<>()));
                    open = text(now);
                    if (open.isEmpty()) continue;
                    opened = now.get(0).from();
                    ended = now.get(now.size() - 1).until();
                }
                if (!type.equals("commit")) continue;
                open = "";
                List<Learned.Said> words = words(e.getJSONArray("words"), 0, false, new ArrayList<>());
                if (words.isEmpty()) continue;
                double start = words.get(0).from(), end = words.get(words.size() - 1).until();
                boolean is = false, latin = latin(text(words));
                double share = latin ? 1 : share(text(words));
                if (share >= MAYBE) {
                    long t = SystemClock.uptimeMillis();
                    double from = Math.max(start - 0.25, cut);
                    if (guess == null || Math.abs(guess.from - from) >= 0.3 || guess.until < end || guess.until >= end + 1.5) guess = guess(from, Math.min(end + 0.25, now()));
                    Better better = get(guess);
                    if (is = !better.words.isEmpty() && (latin || better.sure > SURE * share)) {
                        words = better.words;
                        if (better.mark != null) mark = better.mark;
                        used.add(guess);
                    }
                    again = Math.max(again, SystemClock.uptimeMillis() - t);
                }
                if (is) english++;
                else bangla++;
                guess = null;
                cut = end;
                if (is) keep(words, mark);
                else before.clear();
                tell(words, mark, to);
                mark = null;
            }
        } catch (JSONException e) {
            Log.w(PhoneLink.TAG, "Keyless: unreadable answer");
        }
    }

    private void tell(List<Learned.Said> words, String mark, Heard to) {
        // Three dots are the model's sign for a pause or a sentence that was cut off, and after a Bangla full stop it sets one of its own.
        String is = text(words).replaceAll("\\.{2,}|…", "").replaceAll("([।?!])\\.+$", "$1").trim();
        if (is.isEmpty()) return;
        List<Learned.Place> places = learned.hear(words, this::fit);
        main.post(() -> to.text(is, places, mark));
    }

    /** What the next sentence is heard together with. `mark` is what there is between this one and what was said before it. */
    private void keep(List<Learned.Said> words, String mark) {
        int n = words.size(), i = n;
        double end = words.get(n - 1).until(), all = 0;
        while (i > 0 && end - words.get(i - 1).from() <= BEFORE && (i == n || !ends(words.get(i - 1).text()))) i--;
        if (i > 0 || mark == null || ends(mark)) before.clear();
        if (i == n) return;
        before.add(new Part(Math.max(0, words.get(i).from() - 0.1), end + 0.15));
        for (Part p : before) all += p.until - p.from;
        for (; before.size() > 1 && all > BEFORE; before.remove(0)) all -= before.get(0).until - before.get(0).from;
    }

    private static boolean ends(String word) {
        return word.matches(".*[.?!]") && !word.endsWith("..");
    }

    // ---- Listening again to a word

    /** Lets go of the sound, and if the next words are not to go on there, of the last seconds as well. */
    void forget(boolean all) {
        worker.post(all ? over : this::letGo);
    }

    private void letGo() {
        double end = now();
        int n = session == 0 ? heard : at(Math.min(before.isEmpty() ? end : before.get(0).from, end - AROUND));
        if (sound != null) sound = n == heard ? null : Arrays.copyOfRange(sound, n, heard);
        heard -= n;
        past += n;
        used.clear();
        withEnglish(() -> hearEnglish(forEnglish, new float[0], 0)); // it remembers what it heard last
    }

    /** Nothing goes on with the last words any more. */
    private final Runnable over = () -> {
        if (session != 0) close(session);
        session = 0;
        before.clear();
        letGo();
        past = 0;
        cut = 0;
    };

    /** Lets `what` listen again to what was said last, on the ear's thread, and then lets go of the sound. */
    void again(Consumer<Learned.Sound> what, Runnable then) {
        worker.post(() -> {
            what.accept(this::fit);
            letGo();
            main.post(then);
        });
    }

    /**
     * See Learned.Sound. What the English model heard is put to it in the same sentence, which takes no time as long as that was the last one. What the
     * Bangla pack heard is put to both, as the other one knows more about English words.
     */
    private double fit(Learned.Said from, Learned.Said until, List<String> words) {
        if (sound == null) return Double.NaN;
        double middle = (from.from() + until.until()) / 2;
        Clip c = null;
        if (from.english()) for (Guess g : used) if (g.from <= middle && middle <= g.until) c = clip(g.from, g.until, g.before);
        if (c == null) c = around(from.from() - AROUND, until.until() + AROUND);
        if (c == null) return Double.NaN;
        float[] x = c.x;
        float a = (float) (from.from() - c.at), b = (float) (until.until() - c.at);
        List<String> all = words.subList(0, Math.min(words.size(), WAYS)), latin = new ArrayList<>(all);
        latin.removeIf(Names::bangla);
        Future<Double> other = latin.isEmpty() ? null : second.submit(() -> openEnglish() == 0 ? Double.NaN : best(fitEnglish(forEnglish, x, x.length, a, b, String.join("\n", latin))));
        double best = from.english() || openBangla() == 0 ? Double.NaN : best(fit(forBangla, "bn", x, x.length, a, b, String.join("\n", all)));
        try {
            double or = other == null ? Double.NaN : other.get();
            return Double.isNaN(best) || or > best ? or : best;
        } catch (ExecutionException | InterruptedException e) {
            return best;
        }
    }

    private static double best(float[] fits) {
        double best = Double.NaN;
        if (fits != null) for (float f : fits) if (!(f <= best)) best = f;
        return best;
    }

    private Clip around(double from, double until) {
        int a = at(from), b = at(until);
        return a >= b ? null : new Clip(floats(new float[b - a + (b == heard ? 2 * STILL : 0)], 0, a, b), (past + a) / (double) RATE);
    }

    /** Where a second is in what there still is of the sound. */
    private int at(double second) {
        return Math.max(0, Math.min(heard, (int) (second * RATE) - past));
    }

    /**
     * A part of the sound as the English model hears it: behind what was said before it, and between moments of silence. Without those the model takes the
     * sentence for one that was cut off, and sets no capital or full stop.
     */
    private Clip clip(double from, double until, List<Part> before) {
        List<Part> all = new ArrayList<>(before);
        all.add(new Part(from, until));
        int gap = (int) (GAP * RATE), n = 2 * STILL - gap, at = STILL, first = 0;
        if (samples(all.get(before.size())) == 0) return null;
        for (Part p : all) n += samples(p) + gap;
        float[] x = new float[n];
        for (Part p : all) {
            first = past + at(p.from) - at;
            floats(x, at, at(p.from), at(p.until));
            at += samples(p) + gap;
        }
        return new Clip(x, first / (double) RATE);
    }

    private int samples(Part p) {
        return Math.max(0, at(p.until) - at(p.from));
    }

    /** Has the English model hear a part of the sound, on its own thread, together with what was said right before it. */
    private Guess guess(double from, double until) {
        List<Part> with = List.copyOf(before);
        Clip c = clip(from, until, with);
        return new Guess(from, until, with, second.submit(() -> {
            String heard = c == null || openEnglish() == 0 ? null : hearEnglish(forEnglish, c.x, c.x.length);
            if (heard == null) return NOTHING;
            JSONArray all = new JSONArray(heard);
            List<Learned.Said> said = words(all, c.at, true, new ArrayList<>());
            int i = 0, n = said.size();
            while (!with.isEmpty() && i < n && (said.get(i).from() + said.get(i).until()) / 2 < from - GAP / 2) i++;
            double sure = 0;
            for (int k = i; k < n; k++) sure += all.getJSONObject(k).getDouble("sure") / (n - i);
            return new Better(said.subList(i, n), i == 0 ? null : said.get(i - 1).text().replaceAll("^.*?([.?!,;:]*)$", "$1").replaceAll("\\.{2,}$", ""), sure);
        }));
    }

    private static final Better NOTHING = new Better(List.of(), null, 0);

    private static Better get(Guess g) {
        try {
            return g.better.get();
        } catch (ExecutionException | InterruptedException e) {
            return NOTHING;
        }
    }

    /** Adds the words of a pack's answer, whose times begin at `shift`. */
    private static List<Learned.Said> words(JSONArray from, double shift, boolean english, List<Learned.Said> to) throws JSONException {
        for (int i = 0; i < from.length(); i++) {
            JSONObject w = from.getJSONObject(i);
            Learned.Said before = w.optBoolean("join") && !to.isEmpty() ? to.remove(to.size() - 1) : null;
            to.add(new Learned.Said((before == null ? "" : before.text()) + w.getString("text"), before == null ? w.getDouble("start") + shift : before.from(), w.getDouble("end") + shift, english));
        }
        return to;
    }

    private static String text(List<Learned.Said> words) {
        StringBuilder b = new StringBuilder();
        for (Learned.Said w : words) b.append(b.length() == 0 ? "" : " ").append(w.text());
        return b.toString();
    }

    /**
     * Whether a sentence is English as a whole, or all but a name. One that mixes both stays as the Bangla pack heard it, because the English model
     * makes nonsense of the Bangla in it.
     */
    private boolean latin(String text) {
        int a = 0, b = 0;
        for (char c : text.toCharArray()) {
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') a++;
            else if (c >= 0x980 && c <= 0x9ff) b++;
        }
        return "en".equals(language) || "auto".equals(language) && a > 0 && b * 10 <= a + b;
    }

    /** How much of it is English all the same. */
    private double share(String text) {
        return "auto".equals(language) && lists != null ? lists.english(text) : 0;
    }

    /** Clearly English: a few words, and next to nothing in Bangla letters. */
    private boolean sure(String text) {
        int a = 0, b = 0;
        for (char c : text.toCharArray()) {
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') a++;
            else if (c >= 0x980 && c <= 0x9ff) b++;
        }
        return "en".equals(language) ? a + b > 0 : "auto".equals(language) && a >= 8 && b * 20 <= a;
    }
}
