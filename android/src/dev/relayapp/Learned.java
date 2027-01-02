package dev.relayapp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The words the user put right after dictating them, so that they are right by themselves the next time. They may mean the other word as well, so no word
 * is simply swapped for another: each time the sound decides which of both was said. The ear's thread uses this, too.
 */
final class Learned {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}][\\p{L}\\p{M}\\p{N}\\u200c\\u200d]*(?:['’-][\\p{L}\\p{M}]+)*");
    private static final Pattern ENDS = Pattern.compile("[।.?!\\n]"), START = Pattern.compile("(?:^|[।.?!\\n])[^\\p{L}\\p{N}]*\\z"), CAPITALS = Pattern.compile("[^\\p{L}]*\\p{Lu}{2,}[^\\p{L}]*"), CAPITAL = Pattern.compile("\\p{Lu}[^\\p{Lu}]*"), INSIDE = Pattern.compile("\\p{Ll}+(?=\\p{Lu})"), TWO = Pattern.compile("(?<=\\p{Ll})(?=\\p{Lu})");
    private static final Pattern TYPED = Pattern.compile("(?<=[\\p{L}\\p{N},] )(\\p{Lu}\\p{Ll}[\\p{L}]+)(?![\\p{L}\\p{N}@._/-]*[@/\\p{N}])");
    /** An everyday word may well have been meant, so without the sound it is changed only after the user has done it twice. */
    static final int SURE = 2;
    /**
     * How well a name has to fit where another word was heard that sounds like it, and where something was heard that is no word and only a bit like it;
     * how badly another spelling of what was heard may fit; and how badly something fits that was not said at all. The first two are for the Bangla pack.
     */
    private static final double NEAR = -3.5, FAR = -4, OTHER = -7, NEVER = -9;
    /** The first two for the English model, and how well another word has to fit where a word was heard. If it doesn't, the user just changed their mind. */
    private static final double NAME = -4, NONE = -6, MEANT = -2;
    private static final double GONE = 1.00001;
    /** What a word can end in and still be the same word. */
    private static final Set<String> FORMS = Set.of("", "s", "es", "'s", "d", "ed", "ing", "e", "r", "er", "y", "ies", "ied", "ly", "n", "en");

    /** A word as it was heard: from when until when in the sound, in seconds, and whether by the English pack. */
    record Said(String text, double from, double until, boolean english) {}

    interface Sound {
        /** How well the best of these words fits from the one to the other, next to what was heard there: near 0 is as well, and -10 hardly. NaN if nobody can tell. */
        double fit(Said from, Said until, List<String> words);
    }

    /**
     * What a word should have been, how often the user put it right, and how well that fitted the sound; also how well it did where it went in and was wrong.
     * `same` is only the user's spelling of the same Bangla word, so there is nothing to ask the sound.
     */
    record Right(String word, int times, List<Double> yes, List<Double> no, boolean same) {
        private static final int KEPT = 5;

        static Right of(String kept) {
            String[] p = kept.split("\t", -1);
            return new Right(p[0], Integer.parseInt(p[1]), numbers(p.length > 2 ? p[2] : ""), numbers(p.length > 3 ? p[3] : ""), p.length > 4);
        }

        private static List<Double> numbers(String s) {
            List<Double> all = new ArrayList<>();
            for (String n : s.split(",")) if (!n.isEmpty()) all.add(Double.valueOf(n));
            return all;
        }

        private static String text(List<Double> all) {
            StringBuilder b = new StringBuilder();
            for (double n : all) b.append(b.length() == 0 ? "" : ",").append(n);
            return b.toString();
        }

        private static List<Double> and(List<Double> all, double more) {
            List<Double> now = new ArrayList<>(all);
            if (!Double.isNaN(more)) now.add(Math.floor(more * 10 + 0.5) / 10);
            return now.subList(Math.max(0, now.size() - KEPT), now.size());
        }

        Right again(double fits, boolean same) {
            return new Right(word, times + 1, and(yes, fits), no, same);
        }

        Right as(String word) {
            return new Right(word, times, yes, no, same);
        }

        Right wrong(double fits) {
            return new Right(word, times, yes, and(no, fits), same);
        }

        /** How well it has to fit to go in: not quite as well as it did when the user put it right, and never less than `least`. */
        double limit(double least, double most) {
            double t = -5, sum = 0, low = 0;
            for (double y : yes) {
                sum += y;
                low = Math.min(low, y);
            }
            if (!yes.isEmpty()) t = sum / yes.size() - 2;
            if (yes.size() > 1) t = Math.min(t, low - 0.5);
            t = Math.max(least, Math.min(most, t));
            if (no.isEmpty()) return t;
            // Between those that were right and those that were wrong, where the fewest are on the other side.
            TreeSet<Double> both = new TreeSet<>(yes);
            both.addAll(no);
            List<Double> all = new ArrayList<>(both);
            double best = t;
            int fewest = off(t);
            for (int i = 0; i <= all.size(); i++) {
                double x = i == 0 ? all.get(0) - 1 : i == all.size() ? all.get(i - 1) + 0.5 : (all.get(i - 1) + all.get(i)) / 2;
                int off = off(x);
                if (x >= least && (off < fewest || off == fewest && best != t && Math.abs(x - t) < Math.abs(best - t))) {
                    fewest = off;
                    best = x;
                }
            }
            return best;
        }

        /** How many would be on the wrong side of it. */
        private int off(double limit) {
            int off = 0;
            for (double y : yes) if (y <= limit) off++;
            for (double n : no) if (n > limit) off++;
            return off;
        }

        @Override public String toString() {
            return word + "\t" + times + (yes.isEmpty() && no.isEmpty() && !same ? "" : "\t" + text(yes) + "\t" + text(no) + (same ? "\t=" : ""));
        }
    }

    /** A word that was said, and which of the user's goes there. */
    static final class Place {
        private final String key;
        private final Said said;
        /** Whether only a space is between it and the next one. */
        private final boolean joined;
        /** What goes there instead, and the next one if both of them are one word for the user; that one is gone then. */
        private String right;
        private Place with;
        private boolean gone;
        /** How well the user's word for it fits, where that didn't go in. */
        private double fits = Double.NaN;

        Place(String key, Said said, boolean joined) {
            this.key = key;
            this.said = said;
            this.joined = joined;
        }

        private String heard() {
            return with == null ? key : key + " " + with.key;
        }

        /** Whether this word was heard there, and another one put in. */
        private boolean was(String word) {
            return right != null && (" " + heard() + " ").contains(" " + key(word) + " ");
        }

        private String written() {
            return gone ? "" : right == null ? key : key(right);
        }
    }

    /** What the user put right, and where that was said. `put` is what Keyless had put in there by itself, if that was wrong. */
    static final class Change {
        final String heard, right, put;
        final Said from, until;
        /** Whether what was heard is a word at all, and whether a capital letter says nothing here: at the start of a sentence, or where Keyless had set one. */
        final boolean real, start;
        double fits = Double.NaN;

        Change(String heard, String right, String put, Said from, Said until, boolean real, boolean start) {
            this.heard = heard;
            this.right = right;
            this.put = put;
            this.from = from;
            this.until = until;
            this.real = real;
            this.start = start;
        }
    }

    private final Set<String> everyday;
    /** What was heard, in small letters, and what it should have been. */
    final Map<String, Right> words = new LinkedHashMap<>();
    final Names names;
    /** What was just put right, but has to be once more. */
    final List<String> once = new ArrayList<>();
    /** The English words there are, and how Bangla is written in English letters; null where it is not. */
    Words english;
    Roman roman;
    /** All that was said, and how much of it has been written. */
    final List<Place> said = new ArrayList<>();
    private int written;

    Learned(Set<String> everyday) {
        this.everyday = everyday;
        names = new Names(everyday, w -> english != null && english.often(w));
    }

    private static String key(String w) {
        return Roman.same(w).toLowerCase(Locale.ROOT);
    }

    static List<String> split(String t) {
        List<String> r = new ArrayList<>();
        for (Matcher m = WORD.matcher(t); m.find(); ) r.add(Roman.same(m.group()));
        return r;
    }

    /** Whether a field has what was said: most of the last words, as an app may write some in its own way. */
    static boolean holds(String field, String said) {
        List<String> words = split(said);
        Set<String> has = new HashSet<>();
        for (String w : split(field)) has.add(key(w));
        words = words.subList(Math.max(0, words.size() - 12), words.size());
        int there = 0;
        for (String w : words) if (has.contains(key(w))) there++;
        return there * 2 >= words.size();
    }

    /** Without the sound: what the user has put right goes in each time. */
    String apply(String text) {
        said.addAll(put(places(text, null, null), null));
        return write(text);
    }

    /** Where the user's words go in a sentence. Takes a moment where there may be one, as the sound is heard again there. */
    List<Place> hear(List<Said> words, Sound sound) {
        StringBuilder b = new StringBuilder();
        int[] until = new int[words.size()];
        for (int i = 0; i < until.length; i++) {
            String w = Proper.text(words.get(i).text);
            b.append(roman == null ? w : roman.text(w)).append(' ');
            until[i] = b.length();
        }
        return put(places(b.toString(), words, until), sound);
    }

    private static List<Place> places(String text, List<Said> words, int[] until) {
        List<Place> all = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        int i = 0;
        for (boolean more = m.find(); more; ) {
            String k = key(m.group());
            int start = m.start(), end = m.end();
            more = m.find();
            while (words != null && start >= until[i]) i++;
            all.add(new Place(k, words == null ? null : words.get(i), more && text.substring(end, m.start()).equals(" ")));
        }
        return all;
    }

    private List<Place> put(List<Place> all, Sound sound) {
        for (int i = 0; i < all.size(); i++) {
            Place a = all.get(i);
            if (a.joined && put(a, all.get(i + 1), sound)) all.get(++i).gone = true;
            else put(a, null, sound);
        }
        return all;
    }

    /** Whether one of the user's words goes in where `a` was heard, or `a` and `b` as one. */
    private boolean put(Place a, Place b, Sound sound) {
        String k = b == null ? a.key : a.key + " " + b.key, name = null;
        boolean real = sound != null && real(a) && (b == null || real(b)), english = a.said != null && a.said.english, far = false;
        Right r;
        synchronized (this) {
            r = words.get(k);
            if (r != null && slip(k, r.word)) r = null;
            boolean any = knows(a.key);
            if (r == null && b == null) {
                name = names.find(a.key, any);
                if (name == null && sound != null && (english || !real)) {
                    name = names.perhaps(a.key, any, !english);
                    far = name != null;
                }
            } else if (r == null && !words.containsKey(a.key) && !words.containsKey(b.key) && names.find(a.key, any) == null) {
                name = names.find(a.key, b.key, any);
                if (name == null && english) {
                    name = names.perhaps(a.key, b.key);
                    far = name != null;
                }
            }
        }
        if (r == null && name == null) return false;
        String right = r == null ? name : key(r.word).equals(k) || a.said != null && CAPITAL.matcher(a.said.text).lookingAt() ? r.word : small(r.word);
        if (b != null && key(right).equals(k)) return false; // put back: these two are no name
        boolean known = r == null || ready(k, r, sound != null, english), fits = known;
        if (far || (known || english) && sound != null && !key(right).equals(k) && !(r != null && r.same) && !spelled(right, a.said)
                && (r != null ? real || r.no.size() >= r.times : real && !Names.sound(k).equals(Names.sound(right)))) {
            double f = sound.fit(a.said, b == null ? a.said : b.said, ways(right, a.said));
            if (Double.isNaN(f)) fits = !far && (r == null || ready(k, r, false, english));
            else fits = known && f > (r != null ? limit(k, r, english) : english ? real ? NAME : NONE : far ? FAR : NEAR);
            if (!fits && r != null) a.fits = f;
        }
        if (!fits) return false;
        a.right = right;
        a.with = b;
        return true;
    }

    /** With the sound an everyday word needs to be put right twice only if the other one is a word as well, like there and their. */
    private boolean ready(String key, Right r, boolean hears, boolean english) {
        return r.times >= (both(key, r.word, english) || usual(key) && !hears ? SURE : 1);
    }

    /**
     * Where both are words, the one that was heard may well have been meant, so the other one has to fit about as well. A name can fit worse, as no model
     * knows it. After a few times it is the user's own numbers that count.
     */
    private double limit(String key, Right r, boolean english) {
        boolean both = both(key, r.word, english);
        int n = r.yes.size();
        if (english) return both ? r.limit(MEANT, -1) : r.limit(n > 2 ? -99 : n > 1 ? -7 : -5, -3);
        return r.limit(both ? -4 : n > 1 ? -99 : usual(key) ? -4 : -7, both ? -2 : -3);
    }

    /** Whether either of them can have been meant: there and their, or cases and guesses. Nobody means a word where the user has a name. */
    private boolean both(String heard, String right, boolean english) {
        String k = key(right);
        return usual(heard) && usual(k) || english && !k.equals(heard) && !names.theirs(right) && word(heard) && word(k);
    }

    private boolean word(String key) {
        return usual(key) || this.english != null && this.english.has(key.replaceAll("['’]s$", ""));
    }

    /** Whether they are one word with two endings, like signal and signals. Which of them was said is for the model to tell, so there is nothing to learn. */
    private static boolean form(String a, String b) {
        int n = 0;
        while (n < Math.min(a.length(), b.length()) && a.charAt(n) == b.charAt(n)) n++;
        return n > 2 && FORMS.contains(a.substring(n)) && FORMS.contains(b.substring(n));
    }

    /** A word that people use all the time, like "there" and "AI". */
    private boolean usual(String key) {
        return everyday.contains(key) || Proper.capitals(key);
    }

    /** Whether people use it a lot, so that it is no name by itself. */
    private boolean common(String key) {
        return everyday.contains(key) || english != null && english.often(key);
    }

    /** As the user wrote it, but the capital letter of a common word only when that is theirs: it mostly stood at the start of a sentence. */
    private String small(String right) {
        return CAPITAL.matcher(right).matches() && common(key(right)) && !names.theirs(right) ? Proper.always(key(right)) : right;
    }

    /** A slip of the fingers: aAmi, when only a capital letter was to go there. */
    private static boolean slip(String heard, String right) {
        Matcher m = INSIDE.matcher(right);
        return m.lookingAt() && key(right.substring(m.end())).equals(heard);
    }

    /** Whether there is such a word at all, so that it may have been meant. */
    private boolean real(Place p) {
        if (Proper.capitals(p.key) || CAPITALS.matcher(p.said.text).matches()) return true;
        List<String> w = split(p.said.text);
        boolean bangla = !w.isEmpty() && Names.bangla(w.get(0));
        return bangla && (roman == null || roman.knows(w.get(0))) || english == null || word(p.key);
    }

    /** Whether it is the same Bangla word, and only the user's own way to write it in English letters. */
    private boolean spelled(String right, Said said) {
        List<String> w = split(said.text);
        if (roman == null || w.isEmpty() || !Names.bangla(w.get(0)) || Names.bangla(right)) return false;
        List<String> is = roman.back(right);
        return is.contains(w.get(0)) || is.isEmpty() && right.equals(key(right)) && english != null && !english.has(right);
    }

    /** The same when it looks like another word, as the list has many rare ones and some that are misspelled. */
    private boolean respelled(String heard, String right, Said said) {
        if (roman == null || Names.bangla(heard) || Names.bangla(right) || !Names.bangla(said.text) || !right.equals(key(right)) || english == null || english.has(right)) return false;
        for (String w : roman.back(right)) if (everyday.contains(w)) return false;
        return Names.bones(heard).equals(Names.bones(right));
    }

    /** As the models can know it: TinyASR as two words, and the Bangla pack knows Bangla words best in their own letters. */
    private List<String> ways(String right, Said said) {
        List<String> all = new ArrayList<>(List.of(right));
        String apart = TWO.matcher(right).replaceAll(" ");
        if (!apart.equals(right)) all.add(apart);
        if (roman != null && !said.english && !Names.bangla(right)) all.addAll(roman.back(right));
        return all;
    }

    /** Which of `b` each of `a` is, where as many as can be are in the same order, and the first of them if it could be several; -1 for none. */
    private static int[] align(List<String> a, List<String> b) {
        int n = a.size(), m = b.size();
        int[][] same = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) for (int j = m - 1; j >= 0; j--) same[i][j] = a.get(i).equals(b.get(j)) ? same[i + 1][j + 1] + 1 : Math.max(same[i + 1][j], same[i][j + 1]);
        int[] of = new int[n];
        Arrays.fill(of, -1);
        for (int i = 0, j = 0; i < n && j < m; ) {
            if (a.get(i).equals(b.get(j))) of[i++] = j++;
            else if (same[i + 1][j] >= same[i][j + 1]) i++;
            else j++;
        }
        return of;
    }

    /** What was heard, with the user's words in it. Some of what was said may be left out of it, and some written in another way. */
    String write(String text) {
        StringBuilder b = new StringBuilder();
        List<int[]> at = new ArrayList<>();
        List<String> keys = new ArrayList<>(), all = new ArrayList<>();
        for (Matcher m = WORD.matcher(text); m.find(); keys.add(key(m.group()))) at.add(new int[] {m.start(), m.end()});
        for (Place p : said.subList(written, said.size())) all.add(p.key);
        int[] of = align(keys, all);
        int done = 0, first = written;
        for (int i = 0; i < of.length; i++) {
            int from = at.get(i)[0], to = at.get(i)[1];
            String is = text.substring(from, to), now = is;
            Place p = of[i] < 0 ? null : said.get(first + of[i]);
            if (p != null && p.with != null) {
                if (i + 1 < of.length && of[i + 1] == of[i] + 1 && text.substring(to, at.get(i + 1)[0]).equals(" ")) to = at.get(++i)[1];
                else {
                    p.right = null;
                    p.with.gone = false;
                    p.with = null;
                }
            }
            if (of[i] >= 0) written = first + of[i] + 1;
            if (p != null && p.right != null) now = p.right;
            // A capital letter at the start of a sentence stays one.
            if (Character.isUpperCase(is.charAt(0)) && Character.isLowerCase(now.charAt(0)) && START.matcher(text.substring(0, from)).find()) now = Character.toUpperCase(now.charAt(0)) + now.substring(1);
            b.append(text, done, from).append(now);
            done = to;
        }
        return b.append(text.substring(done)).toString();
    }

    /** Whether the user has ever had a word in Bangla letters written in English ones. Otherwise a name in a Bangla sentence stays in its letters. */
    private boolean knows(String heard) {
        if (!Names.bangla(heard)) return false;
        for (Map.Entry<String, Right> e : words.entrySet()) if (Names.bangla(e.getKey()) && !Names.bangla(e.getValue().word)) return true;
        return false;
    }

    /** Names that the user typed into the field themself: with a capital letter where no sentence starts, and not from Keyless. */
    synchronized void look(String typed, String field) {
        Set<String> was = new HashSet<>();
        for (String w : split(typed)) was.add(key(w));
        Set<String> new_ = new HashSet<>();
        for (Matcher m = TYPED.matcher(field); m.find(); ) if (!was.contains(key(m.group(1)))) new_.add(m.group(1));
        new_.forEach(names::seen);
    }

    /** Which words of a text begin a sentence. */
    private static Set<Integer> starts(String t) {
        Set<Integer> all = new HashSet<>();
        int i = 0, end = -1;
        for (Matcher m = WORD.matcher(t); m.find(); i++) {
            if (end < 0 || ENDS.matcher(t.substring(end, m.start())).find()) all.add(i);
            end = m.end();
        }
        return all;
    }

    /** Compares what was typed for the user with what the field holds now: the words that were put right. */
    synchronized List<Change> changes(String typed, String field) {
        List<String> was = split(typed), now = split(field);
        List<Change> all = new ArrayList<>();
        int n = was.size(), m = now.size();
        if (n == 0 || m == 0 || n > 400 || m > 3000) return all;
        List<String> keys = new ArrayList<>(), wrote = new ArrayList<>();
        for (String w : was) keys.add(key(w));
        for (Place p : said) wrote.add(p.written());
        // From the end, as there may be more before it that went into another field.
        Collections.reverse(keys);
        Collections.reverse(wrote);
        Place[] from = new Place[n];
        int[] of = align(keys, wrote);
        for (int i = 0; i < n; i++) from[n - 1 - i] = of[i] < 0 ? null : said.get(said.size() - 1 - of[i]);
        // The typed words against the part of the field they fit best; words before and after them cost nothing. Rather one more than one that is gone.
        double[][] d = new double[n + 1][m + 1];
        for (int i = 1; i <= n; i++) {
            d[i][0] = i * GONE;
            for (int j = 1; j <= m; j++) d[i][j] = Math.min(d[i - 1][j - 1] + cost(was.get(i - 1), now.get(j - 1), from[i - 1]), Math.min(d[i - 1][j] + GONE, d[i][j - 1] + 1));
        }
        int j = 0;
        for (int k = 1; k <= m; k++) if (d[n][k] <= d[n][j]) j = k;
        int same = 0;
        double off = 0;
        List<int[]> changed = new ArrayList<>(), left = new ArrayList<>();
        Set<Integer> gone = new HashSet<>();
        for (int i = n; i > 0 && j > 0; ) {
            double c = cost(was.get(i - 1), now.get(j - 1), from[i - 1]);
            if (Math.abs(d[i][j] - d[i - 1][j - 1] - c) < 1e-9) {
                if (was.get(i - 1).equals(now.get(j - 1))) {
                    same++;
                    left.add(new int[] {i - 1});
                } else if (c < 1) {
                    changed.add(new int[] {i - 1, j - 1});
                    off += c;
                }
                i--;
                j--;
            } else if (Math.abs(d[i][j] - d[i - 1][j] - GONE) < 1e-9) gone.add(--i);
            else j--;
        }
        // Mostly rewritten is not put right. But many words can be put right at once, as long as nearly every word is still there and sounds much like
        // it did. One or two words alone have nothing around them to go by.
        int k0 = changed.size();
        boolean few = (n <= 2 || same * 2 >= n) && k0 <= Math.max(2, n / 3), each = (n - same - k0) * 4 <= n && off <= 0.65 * k0;
        if (!few && !each) return all;
        // Where the user left a word as it was heard, it was meant.
        for (int[] c : left) {
            Place p = from[c[0]];
            Right r = p == null ? null : words.get(p.key);
            if (r != null && !Double.isNaN(p.fits)) words.put(p.key, r.wrong(p.fits));
        }
        Set<Integer> starts = starts(typed);
        for (int i = changed.size() - 1; i >= 0; i--) {
            int at = changed.get(i)[0];
            String a = was.get(at), b = now.get(changed.get(i)[1]), k = key(a), put = null;
            Place one = from[at], other = one;
            // Moka lu is one word for the user. Where something was put in, it is about what had been heard there.
            int two = gone.contains(at + 1) ? at : gone.contains(at - 1) ? at - 1 : -1;
            String both = two < 0 ? "" : was.get(two) + " " + was.get(two + 1);
            if (two >= 0 && Names.far(Names.sound(both), Names.sound(b)) < Names.far(Names.sound(a), Names.sound(b))) {
                k = key(both);
                one = from[two];
                other = from[two + 1];
            } else if (one != null && one.right != null && !key(b).equals(k)) {
                k = one.heard();
                if (one.was(b)) put = one.right;
                if (one.with != null) other = one.with;
                if (put != null && one.with != null) b = k;
            }
            boolean start = starts.contains(at) || Character.isUpperCase(a.charAt(0)) && common(key(b)), heard = one != null && other != null && one.said != null;
            if (starts.contains(at) && put == null && k.equals(key(b)) || slip(k, b)) continue; // only a capital letter
            all.add(new Change(k, b, put, heard ? one.said : null, heard ? other.said : null, heard && real(one) && real(other), start));
        }
        return all;
    }

    /** Listens again how well each of them fits what was said there. */
    void judge(List<Change> changes, Sound sound) {
        for (Change c : changes) {
            String word = c.put == null ? c.right : c.put;
            if (c.from != null && !key(word).equals(c.heard)) c.fits = sound.fit(c.from, c.until, ways(word, c.from));
        }
    }

    /** Keeps what the user put right; returns the words that are right from now on. */
    synchronized List<String> learn(List<Change> changes) {
        List<String> learned = new ArrayList<>();
        once.clear();
        for (Change c : changes) {
            String k = c.heard, b = c.right;
            Right old = words.get(k);
            boolean hears = !Double.isNaN(c.fits), english = c.from != null && c.from.english, again = old != null && key(old.word).equals(key(b)), put = c.put != null && old != null && key(old.word).equals(key(c.put));
            if (put && c.from != null && (old.same || spelled(c.put, c.from))) {
                // The user doesn't want to spell it that way any more.
                words.remove(k);
                if (!learned.contains(b)) learned.add(b);
                continue;
            }
            if (put && hears) {
                // It was what had been heard after all.
                Right now = old.wrong(c.fits);
                words.put(k, now);
                List<String> to = c.fits <= limit(k, now, english) ? learned : once;
                if (!to.contains(b)) to.add(b);
                continue;
            }
            if (c.put != null) hears = false;
            // What doesn't fit at all was not said: the user wanted another word there. Nobody writes a name that looks like it for that reason.
            boolean name = Character.isUpperCase(b.charAt(0)) && !c.start && !everyday.contains(key(b));
            if (name) names.sure(b);
            boolean maybe = hears && c.from != null && c.fits < OTHER && respelled(k, b, c.from);
            // With other vowels it may be another word, so that takes two times as well.
            boolean own = c.from != null && spelled(b, c.from) || maybe && (again || Names.sound(k).equals(Names.sound(b))), decides = hears && c.real && !own;
            if (decides && !name && !maybe && (c.fits < (english && both(k, b, true) ? MEANT : NEVER) || english && word(key(b)) && form(k, key(b)))) continue;
            Right now = (again ? old.as(b) : new Right(b, 0, List.of(), List.of(), false)).again(hears && !own ? c.fits : Double.NaN, own);
            words.remove(k);
            words.put(k, now);
            // Without the sound, putting it back the way it was heard means that this was wrong.
            Right back = words.get(key(b));
            if (!hears && back != null && key(back.word).equals(k) && !key(b).equals(k)) words.remove(key(b));
            if (!ready(k, now, hears, english) || decides && c.fits <= limit(k, now, english)) {
                if (!once.contains(b)) once.add(b);
                continue;
            }
            if (!learned.contains(b)) learned.add(b);
            // Another spelling of a Bangla word is no name; those have a capital letter, or are in other letters than what was heard.
            if (Names.bangla(k) != Names.bangla(b)) names.sure(b);
        }
        return learned;
    }

    /** Both without the sound. */
    List<String> compare(String typed, String field) {
        return learn(changes(typed, field));
    }

    /** 0 for the same word, less than 1 for another spelling of it or for what was heard at its place, 2 for a different word. */
    private double cost(String a, String b, Place from) {
        if (a.equals(b)) return 0;
        String x = key(a), y = key(b);
        if (x.equals(y)) return 0.1;
        if (from != null && from.was(b)) return 0.3;
        if (Character.isDigit(x.charAt(0)) || Character.isDigit(y.charAt(0))) return 2;
        // A name can be heard as something quite different: Moku, or Joka lo. Then the sound decides, as long as it was no everyday word.
        if (Character.isUpperCase(b.charAt(0)) && names.fits(b) && !names.everyday(a)) {
            String s = Names.sound(a), t = Names.sound(b);
            double apart = Names.far(s, t) / Math.max(1, Math.max(s.length(), t.length()));
            if (s.length() > 2 && apart <= 0.5) return 0.3 + apart;
        }
        // মোকালু and Mokkaloo
        if (Names.bangla(x) != Names.bangla(y)) {
            x = Names.sound(x);
            y = Names.sound(y);
            if (x.length() < 3 || y.length() < 3) return 2;
        }
        int far = distance(x, y), len = Math.max(x.length(), y.length());
        // Half of a longer word may differ, and one letter of a short one.
        return far <= Math.max(1, len / 2) && len > 1 ? 0.3 + 0.5 * far / len : 2;
    }

    private static int distance(String a, String b) {
        int[] p = new int[b.length() + 1];
        for (int j = 0; j < p.length; j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int left = p[0];
            p[0] = i;
            for (int j = 1; j < p.length; j++) {
                int up = p[j];
                p[j] = Math.min(Math.min(up, p[j - 1]) + 1, left + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                left = up;
            }
        }
        return p[b.length()];
    }
}
