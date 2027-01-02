package dev.relayapp;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bangla in English letters, the way people type it: from a list of words, and letter by letter for a word that is in no list. */
final class Roman {
    private static final Pattern WORD = Pattern.compile("[\\u0980-\\u09e5\\u09f0-\\u09ff]+"), START = Pattern.compile("(^|\n|[.?!]\\s+)([a-z])");
    /** Endings that people write apart from an English word, or onto it, the longest first. */
    private static final String[][] ENDS = {{"গুলোতে", "gulote"}, {"গুলোর", "gulor"}, {"গুলোকে", "guloke"}, {"গুলো", "gulo"}, {"গুলির", "gulir"}, {"গুলি", "guli"},
            {"টাতে", "tate"}, {"টার", "tar"}, {"টাকে", "take"}, {"টা", "ta"}, {"টির", "tir"}, {"টি", "ti"}, {"দের", "der"}, {"ের", "er"}, {"তে", "te"}, {"কে", "ke"},
            {"র", "r"}, {"ে", "e"}, {"ও", "o"}, {"ই", "i"}};
    /** The list, sorted: the word, how it is written, and the English word when endings go behind that. */
    private final byte[] list;
    private final int[] lines;
    private final Map<String, Map<String, Integer>> letters = new HashMap<>();
    /** How often each of those was seen in all. */
    private final Map<String, Integer> seen = new HashMap<>();
    private final Map<Character, List<String>> ways = new HashMap<>();
    private final English english;

    Roman(byte[] list, byte[] letters, byte[] english) {
        this.list = list;
        this.english = new English(english);
        int n = 1;
        for (byte b : list) if (b == '\n') n++;
        lines = new int[n + 1];
        n = 1;
        for (int i = 0; i < list.length; i++) if (list[i] == '\n') lines[n++] = i + 1;
        lines[n] = list.length + 1;
        for (String l : new String(letters, StandardCharsets.UTF_8).split("\n")) {
            String[] p = l.split("\t", -1);
            this.letters.computeIfAbsent(p[0], k -> new HashMap<>()).put(p[1] + p[2], Integer.valueOf(p[3]));
            seen.merge(p[0], Integer.valueOf(p[3]), Integer::sum);
            if (p[0].isEmpty()) ways.computeIfAbsent(p[1].charAt(0), k -> new ArrayList<>()).add(p[2]);
        }
    }

    private String[] find(String word) {
        byte[] w = word.getBytes(StandardCharsets.UTF_8);
        for (int low = 0, high = lines.length - 2; low <= high; ) {
            int m = (low + high) >>> 1, at = lines[m], end = lines[m + 1] - 1, tab = at;
            while (tab < end && list[tab] != '\t') tab++;
            int c = Arrays.compareUnsigned(list, at, tab, w, 0, w.length);
            if (c == 0) return new String(list, tab + 1, end - tab - 1, StandardCharsets.UTF_8).split("\t");
            if (c < 0) low = m + 1;
            else high = m - 1;
        }
        return null;
    }

    /** Whether it is on the list. */
    boolean knows(String word) {
        return find(word) != null;
    }

    /** Whether it is an English word that stands there in Bangla letters, as far as the lists know. */
    private boolean borrowed(String word) {
        String[] f = find(word);
        return f != null && f.length > 1 || Proper.heard(word) != null || f == null && open(word).indexOf(ENGLISH) == 0;
    }

    /** How English a sentence is, in whichever letters it stands there: 1 where all of its words are, less for each that isn't or that is Bangla. */
    double english(String text) {
        int all = 0, english = 0, bangla = 0;
        for (String w : Learned.split(text)) {
            if (w.chars().anyMatch(Character::isDigit)) continue;
            all++;
            if (!Names.bangla(w) || borrowed(w)) english++;
            else if (knows(w)) bangla++;
        }
        return all < 3 ? 0 : (english - bangla) / (double) all;
    }

    /** All ways to write the signs that everybody types differently. */
    private static final Map<Character, String[]> SIGNS = Map.of('C', new String[] {"ch", "c", "s"}, 'X', new String[] {"s", "ch", "c"}, 'H', new String[] {"ch", "c"}, 'V', new String[] {"v", "bh"}, 'A', new String[] {"e", "a"});
    private final Map<String, List<String>> backs = new HashMap<>();

    /** The Bangla words of the list that are written like this, whichever way somebody spells their signs. */
    synchronized List<String> back(String written) {
        return backs.computeIfAbsent(written.toLowerCase(java.util.Locale.ROOT), w -> {
            List<String> all = new ArrayList<>();
            byte[] is = w.getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i + 1 < lines.length && all.size() < 12; i++) {
                int at = lines[i], end = lines[i + 1] - 1, tab = at;
                while (tab < end && list[tab] != '\t') tab++;
                int stop = Math.min(tab + 1, end);
                while (stop < end && list[stop] != '\t') stop++;
                if (tab < end && alike(tab + 1, stop, is, 0)) all.add(new String(list, at, tab - at, StandardCharsets.UTF_8));
            }
            return all;
        });
    }

    private boolean alike(int at, int end, byte[] is, int j) {
        for (; at < end; at++) {
            String[] ways = SIGNS.get((char) list[at]);
            if (ways == null) {
                if (j == is.length || (list[at] >= 'A' && list[at] <= 'Z' ? list[at] + 32 : list[at]) != is[j++]) return false;
                continue;
            }
            for (String w : ways) if (is.length - j >= w.length() && Arrays.equals(is, j, j + w.length(), w.getBytes(StandardCharsets.US_ASCII), 0, w.length()) && alike(at + 1, end, is, j + w.length())) return true;
            return false;
        }
        return j == is.length;
    }

    static String same(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC).replace("\u200c", "").replace("\u200d", "");
    }

    /** How ছ is written: "ch" as in korchi, "c" as in korci or "s" as in korsi. */
    String sign = "ch";
    /** Whether hoyeche becomes hoise. */
    boolean spoken = true;
    /** Whether amar becomes amr, for the few words that many people shorten. */
    boolean brief;

    private static final Map<String, String> BRIEF = Map.ofEntries(Map.entry("amar", "amr"), Map.entry("tomar", "tmr"), Map.entry("tumi", "tmi"), Map.entry("amake", "amk"), Map.entry("tomake", "tmk"),
            Map.entry("onek", "onk"), Map.entry("ekhon", "ekhn"), Map.entry("abar", "abr"), Map.entry("hobe", "hbe"), Map.entry("valo", "vlo"), Map.entry("keno", "kno"), Map.entry("kemon", "kmn"),
            Map.entry("koto", "kto"), Map.entry("emon", "emn"), Map.entry("please", "pls"), Map.entry("message", "msg"), Map.entry("problem", "prblm"), Map.entry("friend", "frnd"), Map.entry("phone", "phn"));

    /** The ends of a verb after its ছ, and how they are said every day. */
    private static final String[][] WHO = {{"িলাম", "ilam"}, {"িলেন", "ilen"}, {"িলে", "ila"}, {"িলি", "ili"}, {"িলো", "ilo"}, {"িল", "ilo"}, {"িস", "os"}, {"েন", "en"}, {"ি", "i"}, {"ে", "e"}, {"ো", "o"}, {"", "o"}};
    /** Verbs that are said differently and not just shorter. */
    private static final Map<String, String> VERBS = new HashMap<>();
    static {
        String[] v = {"হয়ে", "hoi", "গিয়ে", "ge", "গে", "ge", "দিয়ে", "di", "নিয়ে", "ni", "খেয়ে", "khai", "পেয়ে", "pai", "চেয়ে", "chai", "গেয়ে", "gai", "এসে", "ai", "শুয়ে", "shui", "ধুয়ে", "dhui",
                "রয়ে", "roi", "হই", "hoi", "দি", "di", "নি", "ni", "খাই", "khai", "পাই", "pai", "চাই", "chai", "আই", "ai", "গেয়ে", "gai", "বয়ে", "boi", "সয়ে", "shoi", "কয়ে", "koi", "কই", "koi"};
        for (int i = 0; i < v.length; i += 2) VERBS.put(same(v[i]), v[i + 1]);
    }

    /**
     * A verb the way it is said: hoyeche is hoise, bolechi is bolsi, kortechi is kortesi. Null for anything else, and for korchi, which can mean
     * both that somebody is doing it and that it was done.
     */
    private String verb(String w) {
        if (w.equals("নেই")) return "nai";
        for (String[] e : WHO) {
            String end = "ছ" + e[0];
            if (!w.endsWith(end)) continue;
            String stem = w.substring(0, w.length() - end.length()), is = VERBS.get(stem), causes = same("িয়ে");
            if (is == null && stem.endsWith(causes) && stem.length() > causes.length() + 1) is = open(stem.substring(0, stem.length() - causes.length()) + "া") + "i"; // pathiyeche, pathaise
            if (is == null && stem.endsWith("তে") && stem.length() > 3) is = open(stem);
            if (is == null && stem.endsWith("ে") && stem.length() > 2 && !stem.endsWith(same("য়ে"))) {
                // From the whole word, as bol alone would be spelled differently.
                String all = open(w);
                int at = all.lastIndexOf("eC");
                if (at > 0) is = all.substring(0, at);
            }
            return is == null ? null : is + "s" + e[1];
        }
        return null;
    }

    String word(String w) {
        String v = spoken ? verb(w) : null;
        if (v == null) v = open(w);
        if (!v.isEmpty() && v.charAt(0) == ENGLISH) {
            v = v.substring(1);
            return brief ? BRIEF.getOrDefault(v, v) : v;
        }
        StringBuilder b = new StringBuilder();
        for (char c : v.toCharArray()) switch (c) {
            case 'C' -> b.append(sign);
            case 'X' -> b.append(sign.equals("s") ? "s" : "c");
            case 'H' -> b.append(sign.equals("c") ? "c" : "ch");
            case 'V' -> b.append('v');
            case 'A' -> b.append('e');
            default -> b.append(c);
        }
        return brief ? BRIEF.getOrDefault(b.toString(), b.toString()) : b.toString();
    }

    /** A word that fits this well is that word, whatever its end looks like. */
    private static final double CLOSE = -2;
    private static final String OF = same("ের");

    /** Whether an ending can stand there: r behind a vowel, and e, i and o behind a consonant. */
    private static boolean joins(String stem, String end) {
        char c = stem.charAt(stem.length() - 1);
        boolean vowel = !(c >= '\u0995' && c <= '\u09b9' || c == '\u09bc');
        return switch (end) {
            case "\u09b0" -> vowel;
            case "\u09c7", "\u0987", "\u0993", "\u09c7\u09b0" -> !vowel;
            default -> true;
        };
    }

    /** Stands before an English word, in which capital letters are just that. */
    private static final char ENGLISH = '\u0001';

    private static String marked(String word) {
        return ENGLISH + Proper.word(word);
    }

    /** With capital letters for the signs that everybody types differently. */
    private String open(String w) {
        String own = Proper.heard(w);
        if (own != null) return ENGLISH + own;
        for (String[] e : ENDS) {
            String end = same(e[0]), stem = w.substring(0, Math.max(0, w.length() - end.length()));
            own = w.endsWith(end) && stem.length() > 2 && joins(stem, end) ? Proper.heard(stem) : null;
            if (own != null) return ENGLISH + own + apart(e[1]);
        }
        String[] f = find(w);
        if (f != null) {
            own = Proper.name(f[0]);
            return own == null ? f[0] : ENGLISH + own;
        }
        Way as = spell(w);
        English.Guess all = english.guess(w, as.p), best = all;
        String behind = "";
        for (String[] e : ENDS) {
            String end = same(e[0]), stem = w.substring(0, Math.max(0, w.length() - end.length()));
            if (!w.endsWith(end) || stem.length() < 3 || !joins(stem, end)) continue;
            f = find(stem);
            // What ends in -er in English ends in -ার here: অফিসের is never an officer.
            if (f != null && f.length > 1 && (all == null || all.fits() < CLOSE || end.equals(OF))) return marked(f[1]) + apart(e[1]);
            if (f != null && Proper.name(f[0]) != null) return ENGLISH + Proper.name(f[0]) + e[1];
            if (f != null && (all == null || all.sure() < 0 ? end.length() > 1 : all.fits() < CLOSE)) return f[0] + e[1];
            if (f != null) continue;
            English.Guess g = english.guess(stem, spell(stem).p);
            if (g != null && g.sure() > 0 && (best == null || g.fits() - 1 > best.fits())) {
                best = g;
                behind = apart(e[1]);
            }
        }
        return best != null && best.sure() > 0 ? marked(best.word()) + behind : as.out;
    }

    /** "office e", but "officer" for that of the office. */
    private static String apart(String end) {
        return end.equals("r") ? end : " " + end;
    }

    private record Way(double p, String out, String before, String last) {}

    /** The likeliest letters for each sign, given how the two signs before it were written. */
    private Way spell(String w) {
        List<Way> best = List.of(new Way(0, "", "^|", "^|"));
        for (char c : (w + "$").toCharArray()) {
            List<Way> next = new ArrayList<>();
            for (Way b : best) for (String r : ways.getOrDefault(c, List.of(""))) {
                double p = 1e-6;
                for (String h : new String[] {"", b.last, b.before + b.last}) {
                    Map<String, Integer> x = letters.get(h);
                    if (x == null) break;
                    p = (x.getOrDefault(c + r, 0) + x.size() * p) / (seen.get(h) + x.size());
                }
                next.add(new Way(b.p + Math.log(p), b.out + r, b.last, c + r + "|"));
            }
            next.sort((x, y) -> Double.compare(y.p, x.p));
            best = next.subList(0, Math.min(8, next.size()));
        }
        return best.get(0);
    }

    String text(String t) {
        return text(t, false);
    }

    /** `on` is that it goes on with a sentence, so that it has no capital letter at its start. */
    String text(String t, boolean on) {
        StringBuffer b = new StringBuffer(); // Android 13 takes no StringBuilder here
        Matcher m = WORD.matcher(same(t).replace('।', '.'));
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(word(m.group())));
        m.appendTail(b);
        for (int i = 0; i < b.length(); i++) if (b.charAt(i) >= '০' && b.charAt(i) <= '৯') b.setCharAt(i, (char) (b.charAt(i) - '০' + '0'));
        // Two that sound like other words, and cannot be those here.
        for (String[] s : new String[][] {{"n't no", "n't know"}, {"n't ori", "n't worry"}}) for (int at = b.indexOf(s[0]); at >= 0; at = b.indexOf(s[0], at + 1))
            if (at + s[0].length() == b.length() || !Character.isLetter(b.charAt(at + s[0].length()))) b.replace(at, at + s[0].length(), s[1]);
        for (m = START.matcher(b.toString()); m.find(); ) if (!on || m.start(2) > 0) b.setCharAt(m.start(2), Character.toUpperCase(b.charAt(m.start(2))));
        return b.toString();
    }
}
