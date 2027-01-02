package dev.relayapp;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the English word behind one in Bangla letters, by its sound: বিজি is busy. How an English sound is written in Bangla was learned from
 * people's comments.
 */
final class English {
    /** An English word, and how well it fits; near 0 is best. */
    record Match(String word, float fits, float often) {}

    /** What was seen too seldom to count, and what another letter then costs more. */
    private static final float NEVER = -11.5f, LETTER = -1.5f;
    private final String[] words;
    /** The sounds of each word, one letter a sound, in alphabetical order; and how often it is used, as a logarithm. */
    private final char[][] sounds;
    private final float[] often;
    /** For up to three Bangla letters, how likely each sound is written that way. */
    private final Map<String, float[]> ways = new HashMap<>();
    /** What each sign that a word is English counts for. */
    private final double[] rule;
    private int kinds;
    private float oftenest = -99;

    /** The rule, the ways and the words, with an empty line between them. */
    English(byte[] list) {
        String[] parts = new String(list, StandardCharsets.UTF_8).split("\n\n", 3), w = parts[2].trim().split("\n");
        rule = Arrays.stream(parts[0].split("\t")).mapToDouble(Double::parseDouble).toArray();
        for (String l : parts[1].split("\n")) kinds = Math.max(kinds, l.charAt(0) - 'A' + 1);
        for (String l : parts[1].split("\n")) {
            String[] p = l.split("\t", -1);
            float[] all = ways.computeIfAbsent(p[1], k -> {
                float[] x = new float[kinds];
                Arrays.fill(x, NEVER + LETTER * k.length());
                return x;
            });
            all[l.charAt(0) - 'A'] = Integer.parseInt(p[2]) / 100f;
        }
        words = new String[w.length];
        sounds = new char[w.length][];
        often = new float[w.length];
        for (int i = 0; i < w.length; i++) {
            String[] p = w[i].split("\t");
            sounds[i] = p[0].toCharArray();
            words[i] = p[1];
            often[i] = Integer.parseInt(p[2]) / 100f;
            oftenest = Math.max(oftenest, often[i]);
        }
    }

    /** Bangla by its sound: letters that are said the same are the same, and doubled ones are one. */
    static String sound(String word) {
        String w = Normalizer.normalize(word, Normalizer.Form.NFC).replace("\u200c", "").replace("\u200d", "").replace("\u09a1\u09bc", "\u09f1").replace("\u09a2\u09bc", "\u09f1")
                .replace("\u09dc", "\u09f1").replace("\u09dd", "\u09f1").replace("\u09af\u09bc", "\u09f0").replace("\u09df", "\u09f0");
        w = w.replaceAll("[\u0985\u098f\u0986]?\u09cd\u09af\u09be", "\u098c").replace("\u09cd\u09af", "");
        StringBuilder b = new StringBuilder();
        boolean joined = false;
        for (char c : w.toCharArray()) {
            char s = switch (c) {
                case '\u0986' -> '\u09be'; // আ
                case '\u0987', '\u0988', '\u09c0' -> '\u09bf'; // ই ঈ ী
                case '\u0989', '\u098a', '\u09c2' -> '\u09c1'; // উ ঊ ূ
                case '\u098b' -> '\u09c3'; // ঋ
                case '\u098f' -> '\u09c7'; // এ
                case '\u0990' -> '\u09c8'; // ঐ
                case '\u0993' -> '\u09cb'; // ও
                case '\u0994' -> '\u09cc'; // ঔ
                case '\u09a3', '\u099e' -> '\u09a8'; // ণ ঞ
                case '\u09b7' -> '\u09b6'; // ষ
                case '\u09af' -> '\u099c'; // য
                case '\u09ce' -> '\u09a4'; // ৎ
                case '\u0999' -> '\u0982'; // ঙ
                case '\u09cd' -> 1;
                case '\u0983', '\u0981' -> 0;
                default -> c;
            };
            if (s == 1) joined = true;
            if (s < 2) continue;
            char last = b.length() == 0 ? 0 : b.charAt(b.length() - 1);
            if (consonant(s) && consonant(last) && !joined) b.append(last = '\u0985'); // the vowel that is said but not written
            joined = false;
            if (last != s) b.append(s);
        }
        return b.toString();
    }

    private static boolean consonant(char c) {
        return c >= '\u0995' && c <= '\u09b9' || c == '\u09f1';
    }

    /** The best `most` words for this sound, each at least as good as `least`. A word that is used often may fit a bit less well: by `weight` for ten times. */
    List<Match> find(String s, int most, float least, float weight) {
        int m = s.length(), longest = 0;
        List<Match> best = new ArrayList<>();
        if (m == 0 || m > 30) return best;
        // How well each sound goes with the 0 to 3 letters that end at j.
        float[][] fit = new float[4 * (m + 1)][];
        for (int j = 0; j <= m; j++) for (int k = 0; k <= Math.min(3, j); k++) {
            float[] x = ways.get(s.substring(j - k, j));
            if (x == null) Arrays.fill(x = new float[kinds], NEVER + LETTER * k);
            fit[4 * j + k] = x;
        }
        float[][] rows = new float[64][m + 1];
        Arrays.fill(rows[0], -1e9f);
        rows[0][0] = 0;
        char[] before = {};
        int dead = 99; // from this depth on, nothing can become good enough
        for (int i = 0; i < words.length; i++) {
            char[] w = sounds[i];
            int same = 0;
            while (same < before.length && same < w.length && w[same] == before[same]) same++;
            before = w;
            if (same >= dead) continue;
            dead = 99;
            for (int d = same; d < w.length; d++) {
                float[] from = rows[d], to = rows[d + 1];
                int sound = w[d] - 'A';
                float top = -1e9f;
                for (int j = 0; j <= m; j++) {
                    float b = from[j] + fit[4 * j][sound];
                    for (int k = 1; k <= 3 && k <= j; k++) b = Math.max(b, from[j - k] + fit[4 * j + k][sound]);
                    to[j] = b;
                    top = Math.max(top, b);
                }
                if (top < least) {
                    dead = d + 1;
                    break;
                }
            }
            if (dead != 99 || rows[w.length][m] < least) continue;
            float fits = rows[w.length][m];
            Match found = new Match(words[i], fits, often[i]);
            int at = best.size();
            while (at > 0 && total(best.get(at - 1), weight) < total(found, weight)) at--;
            boolean twice = false;
            for (int k = 0; k < at; k++) twice |= best.get(k).word.equals(found.word);
            if (twice || at >= most) continue;
            best.add(at, found);
            for (int k = best.size() - 1; k > at; k--) if (best.get(k).word.equals(found.word)) best.remove(k);
            if (best.size() > most) best.remove(best.size() - 1);
            // What can't get better than these any more need not be looked at.
            if (best.size() == most) least = Math.max(least, total(best.get(most - 1), weight) - weight * oftenest);
        }
        return best;
    }

    /** An English word for one in Bangla letters, how well it fits, and how sure it is: above 0, it is rather English than Bangla. */
    record Guess(String word, float fits, double sure) {}

    /** `likely`: how likely the word is with its letters read as Bangla. */
    Guess guess(String w, double likely) {
        String s = sound(w);
        int n = s.length() + 1;
        List<Match> l = find(s, 1, -1.6f * (n + 2), 1);
        if (l.isEmpty()) return null;
        Match m = l.get(0);
        boolean bangla = false, english = false;
        for (char c : w.toCharArray()) {
            bangla |= "\u0983\u0981\u09a3\u09b7\u0999\u099e\u09a2\u09c3\u09c8\u09cc".indexOf(c) >= 0; // ঃ ঁ ণ ষ ঙ ঞ ঢ ৃ ৈ ৌ
            english |= c == '\u09a1' || c == '\u099f'; // ড ট
        }
        double[] v = {m.fits / n, m.fits, m.often, likely / n, likely, n, m.fits - likely, bangla ? 1 : 0, english ? 1 : 0, 1};
        double sure = 0;
        for (int i = 0; i < v.length; i++) sure += rule[i] * v[i];
        return new Guess(m.word, m.fits, sure);
    }

    private static float total(Match m, float weight) {
        return m.fits + weight * m.often;
    }
}
