package dev.relayapp;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The names and words that are this user's own, found again by their sound: who has put mokalu right as Mokkaloo once gets it for mokalo and moka lu
 * as well. Everyday words are never taken for a name.
 */
final class Names {
    /** So often the user has to have typed a name themself before it counts, and as much counts one that they wrote in place of what was heard. */
    static final int OFTEN = 3, SURE = 9;
    private static final String[] BANGLA = {"ক", "k", "খ", "k", "গ", "g", "ঘ", "g", "ঙ", "n", "চ", "c", "ছ", "c", "জ", "j", "ঝ", "j", "ঞ", "n", "ট", "t", "ঠ", "t", "ড", "d", "ঢ", "d", "ণ", "n", "ত", "t", "থ", "t", "দ", "d",
            "ধ", "d", "ন", "n", "প", "p", "ফ", "f", "ব", "b", "ভ", "v", "ম", "m", "য", "j", "র", "r", "ল", "l", "শ", "s", "ষ", "s", "স", "s", "হ", "h", "ৎ", "t", "ং", "n", "া", "a", "ি", "i", "ী", "i", "ু", "u", "ূ", "u",
            "ৃ", "ri", "ে", "e", "ৈ", "oi", "ো", "o", "ৌ", "ou", "অ", "o", "আ", "a", "ই", "i", "ঈ", "i", "উ", "u", "ঊ", "u", "ঋ", "ri", "এ", "e", "ঐ", "oi", "ও", "o", "ঔ", "ou"};
    private static final Map<Character, String> SIGNS = new HashMap<>();
    static {
        for (int i = 0; i < BANGLA.length; i += 2) SIGNS.put(BANGLA[i].charAt(0), BANGLA[i + 1]);
    }
    private static final String[][] ALIKE = {{"chh", "c"}, {"ch", "c"}, {"sh", "s"}, {"ph", "f"}, {"bh", "v"}, {"kh", "k"}, {"gh", "g"}, {"th", "t"}, {"dh", "d"}, {"jh", "j"}, {"ck", "k"}, {"oo", "u"}, {"ee", "i"}, {"q", "k"}, {"z", "j"},
            {"w", "o"}, {"y", "i"}, {"x", "ks"}};
    private static final String[] ENDS = {"er", "ke", "der", "ta", "r"}, SIGNED = {"ের", "কে", "দের", "টা", "তে", "র"};

    private final Set<String> everyday;
    /** Whether it is a common word in English, in small letters. */
    private final Predicate<String> common;
    /** The name as the user writes it, and how often they typed it. */
    final Map<String, Integer> all = new LinkedHashMap<>();
    /** Names from what the user has saved about themself; they are kept there and not here. */
    final Set<String> own = new java.util.LinkedHashSet<>();

    Names(Set<String> everyday, Predicate<String> common) {
        this.everyday = everyday;
        this.common = common;
    }

    static boolean bangla(String w) {
        for (char c : w.toCharArray()) if (c >= 0x980 && c <= 0x9ff) return true;
        return false;
    }

    /** How a word sounds, roughly, in either kind of letters. */
    static String sound(String word) {
        String w = Roman.same(word).toLowerCase(Locale.ROOT).replaceAll("['’]s$", "");
        StringBuilder b = new StringBuilder();
        w = w.replace("অ্যা", "a").replace("এ্যা", "a").replace("্যা", "a").replace("্য", "").replaceAll("c(?=[eiy])", "s");
        // য় is two signs once it is taken apart, and no j.
        w = w.replace("\u09af\u09bc", "i").replace("\u09a1\u09bc", "r").replace("\u09a2\u09bc", "r");
        for (char c : w.toCharArray()) {
            if (SIGNS.containsKey(c)) b.append(SIGNS.get(c));
            else if (c >= 'a' && c <= 'z') b.append(c);
        }
        String s = b.toString();
        for (String[] a : ALIKE) s = s.replace(a[0], a[1]);
        return s.replaceAll("(.)\\1+", "$1");
    }

    /** What stays of a Bangla word in English letters, whichever way somebody spells its vowels and its ch and sh. */
    static String bones(String word) {
        return sound(word).replaceAll("[aeiou]", "").replace('s', 'c');
    }

    private static boolean vowel(char c) {
        return "aeiou".indexOf(c) >= 0;
    }

    /** How far two sounds are apart. Vowels are easily heard as others, so they count for half. */
    static double far(String a, String b) {
        double[] p = new double[b.length() + 1];
        for (int j = 1; j < p.length; j++) p[j] = p[j - 1] + (vowel(b.charAt(j - 1)) ? .5 : 1);
        for (int i = 1; i <= a.length(); i++) {
            char x = a.charAt(i - 1);
            double left = p[0], one = vowel(x) ? .5 : 1;
            p[0] += one;
            for (int j = 1; j < p.length; j++) {
                char y = b.charAt(j - 1);
                double up = p[j];
                p[j] = Math.min(Math.min(up + one, p[j - 1] + (vowel(y) ? .5 : 1)), left + (x == y ? 0 : vowel(x) && vowel(y) ? .5 : 1));
                left = up;
            }
        }
        return p[b.length()];
    }

    private static boolean near(String heard, String name, boolean wide) {
        int n = Math.min(heard.length(), name.length());
        if (wide) return n >= 4 && far(heard, name) <= Math.max(1.5, .4 * Math.max(heard.length(), name.length()));
        if (n < 5 || heard.charAt(0) != name.charAt(0)) return heard.equals(name) && n > 2;
        // Anik and Anika are two people, and pathai is no Pathao.
        if (!heard.equals(name) && (only(heard, name) || only(name, heard) || n < 6 && heard.substring(0, heard.length() - 1).equals(name.substring(0, name.length() - 1)))) return false;
        return far(heard, name) <= (n >= 7 ? 1 : .5);
    }

    /** Whether the longer one has only a vowel more at its end. */
    private static boolean only(String one, String longer) {
        return longer.length() == one.length() + 1 && longer.startsWith(one) && vowel(longer.charAt(longer.length() - 1));
    }

    boolean everyday(String word) {
        return everyday.contains(Roman.same(word).toLowerCase(Locale.ROOT));
    }

    /** Whether a word can be a name to learn: only letters, and no everyday word. */
    boolean fits(String word) {
        return word.length() >= 3 && word.length() <= 24 && word.matches("[\\p{L}\\p{M}]+") && !everyday(word);
    }

    /** The user wrote it in place of what was heard. */
    void sure(String name) {
        if (fits(name)) all.put(name, SURE);
    }

    /** The user typed it. */
    void seen(String name) {
        if (fits(name)) all.merge(name, 1, (a, b) -> Math.max(a, Math.min(OFTEN, a + b)));
    }

    /** A common word is a name only when the user said so: many have a capital letter now and then, in a headline or a button. */
    private boolean counts(String name) {
        int times = all.get(name);
        return times >= SURE || times >= OFTEN && !common.test(name.toLowerCase(Locale.ROOT));
    }

    /** Whether the user gave this word its capital letter. */
    boolean theirs(String name) {
        return all.getOrDefault(name, 0) >= SURE;
    }

    /** The user's own word behind what was heard, with the ending it was heard with; null when there is none. In a Bangla sentence a name in English letters is left as it was heard, unless `any`. */
    String find(String heard, boolean any) {
        return find(heard, any, false, true);
    }

    /** The one that is least far from it, though it may be none of them: klano for Klarna. Only the sound can tell. */
    String perhaps(String heard, boolean any, boolean ends) {
        return find(heard, any, true, ends);
    }

    private String find(String heard, boolean any, boolean wide, boolean ends) {
        if (own.isEmpty() && all.isEmpty() || everyday(heard)) return null;
        String s = sound(heard), best = null;
        double least = 9;
        for (int k = 0; k < 2; k++) for (String name : k == 0 ? own : all.keySet()) {
            if (k == 1 && !counts(name) || !any && bangla(heard) != bangla(name)) continue;
            if (name.equalsIgnoreCase(heard)) return name;
            String n = sound(name);
            if (near(s, n, wide) && far(s, n) < least) {
                least = far(s, n);
                best = name;
            }
            String low = Roman.same(heard).toLowerCase(Locale.ROOT);
            if (ends) for (String e : bangla(heard) ? SIGNED : ENDS) if (low.endsWith(e) && low.length() - e.length() >= 3) {
                String stem = sound(low.substring(0, low.length() - e.length()));
                if (near(stem, n, wide) && far(stem, n) + .1 < least) {
                    least = far(stem, n) + .1;
                    best = name + (bangla(e) && !bangla(name) ? " " : "") + e;
                }
            }
        }
        return best;
    }

    /** Two words that are one name: moka lu. */
    String find(String one, String two, boolean any) {
        return find(one, two, any, .5);
    }

    /** The same where they may be something else: tidy ASR. Only the sound can tell. */
    String perhaps(String one, String two) {
        return find(one, two, false, 1);
    }

    private String find(String one, String two, boolean any, double most) {
        if (everyday(one) && everyday(two) || one.length() < 2) return null;
        String s = sound(one + two);
        for (int k = 0; k < 2; k++) for (String name : k == 0 ? own : all.keySet()) {
            if (k == 1 && !counts(name) || !any && bangla(one) != bangla(name)) continue;
            String n = sound(name);
            if (n.length() >= 6 && s.length() >= 6 && s.charAt(0) == n.charAt(0) && far(s, n) <= most) return name;
        }
        return null;
    }
}
