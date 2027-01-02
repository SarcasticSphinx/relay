package dev.relayapp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the user has saved about themself, typed when they say "my email". Only where it is meant to be typed: on its own, or behind "my email is".
 * In "check my email" or "আমার ফোন নাম্বার বদলাইছি" somebody only talks about it.
 */
final class Details {
    /** The ones that Relay asks for. Any others have what the user says as their key. */
    static final String EMAIL = "email", PHONE = "phone", NAME = "name", ADDRESS = "address";
    private static final int CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final String MY = "(?:my[\\s-]+|(?:মাই|আমার)[\\s-]*)";
    private static final Map<String, String> SAID = new LinkedHashMap<>();
    static {
        SAID.put(EMAIL, MY + "(?:e[\\s-]?mail|mail|ই[\\s-]?মেইল|ই[\\s-]?মেল|ইমেল|মেইল|মেল|জি[\\s-]?মেইল|gmail)(?:[\\s-]+(?:address|a dress|id|অ্যাড্রেস|এড্রেস|অ্যাড্রেসটা|আইডি|ঠিকানা))?");
        SAID.put(PHONE, MY + "(?:(?:phone|mobile|cell|contact|ফোন|মোবাইল|কন্টাক্ট|কন্ট্যাক্ট)[\\s-]+)?(?:number|নম্বর|নাম্বার|নাম্বারটা|নম্বরটা)");
        SAID.put(NAME, MY + "(?:full|ফুল|পুরো|পুরা|সম্পূর্ণ)[\\s-]+(?:name|নেম|নেইম|নাম|নামটা)");
        SAID.put(ADDRESS, MY + "(?:(?:home|হোম|বাসার|বাড়ির)[\\s-]+)?(?:address|a dress|অ্যাড্রেস|এড্রেস|ঠিকানা|ঠিকানাটা)");
    }
    private static final String IS = "(?:is|at|on|ইজ|হলো|হল|হচ্ছে|হইলো|হইতেছে|অ্যাট)", TYPE = "(?:(?:type|write|insert|paste|টাইপ|ইনসার্ট)[\\s]+)?", TYPED = "(?:\\s+(?:লেখো|লিখো|লেখ|লিখ|লিখে দাও|বসাও|টাইপ করো))?",
            AND = "(?:\\s*,\\s*(?:(?:and|আর|এবং|ও)\\s+)?|\\s+(?:and|আর|এবং|ও|অ্যান্ড)\\s+)";
    private static final Pattern SENTENCE = Pattern.compile("([^।.?!\\n]+)([।.?!]*)");
    private static final Pattern ASKS = Pattern.compile("^\\s*(?:what|what's|which|where|is|হোয়াট)\\b", CASE);
    /** Signs that no text has stand for what was saved, until the rest of the sentence is done with. */
    private static final char FIRST = '\ue000';

    final Map<String, String> all = new LinkedHashMap<>();

    private Pattern pattern(String key) {
        String said = SAID.get(key);
        return Pattern.compile(Roman.same(said != null ? said : Pattern.quote(key)), CASE);
    }

    private static String whole(String s) {
        return Roman.same(s);
    }

    /** Puts a sign where something saved is meant. */
    String mark(String text) {
        if (all.isEmpty()) return text;
        String t = whole(text);
        StringBuilder b = new StringBuilder();
        boolean any = false;
        for (Matcher m = SENTENCE.matcher(t); m.find(); ) {
            String is = m.group(1), lead = is.substring(0, is.length() - is.stripLeading().length()), now = m.group(2).contains("?") || ASKS.matcher(is).find() ? null : sentence(is.strip());
            any |= now != null;
            // No full stop behind an address of any kind.
            b.append(now == null ? m.group() : lead + now);
        }
        return any ? b.toString() : text;
    }

    private String sentence(String s) {
        List<String> keys = new ArrayList<>(all.keySet());
        for (String key : keys) if (!SAID.containsKey(key) && close(s, key)) return sign(keys, key);
        String t = s;
        for (String key : keys) if (SAID.containsKey(key)) t = pattern(key).matcher(t).replaceAll(sign(keys, key));
        if (t.equals(s)) return null;
        String sign = "[\ue000-\uf8ff]";
        Matcher only = Pattern.compile(TYPE + "(" + sign + "(?:" + whole(AND) + sign + ")*)" + whole(TYPED), CASE).matcher(t);
        if (only.matches()) return only.group(1);
        // "My email is my email", "mail me at my email": the last one is meant, and the first as it was said.
        Matcher m = Pattern.compile(".*\\s" + whole(IS) + "\\s+(" + sign + ")", CASE).matcher(t);
        if (!m.matches()) return null;
        for (String key : keys) if (SAID.containsKey(key)) {
            Matcher last = Pattern.compile("(.*\\s)" + pattern(key).pattern(), CASE).matcher(s);
            if (last.matches()) return last.group(1) + sign(keys, key);
        }
        return null;
    }

    private static String sign(List<String> keys, String key) {
        return String.valueOf((char) (FIRST + keys.indexOf(key)));
    }

    /** The user's own words for something, in either kind of letters. */
    private static boolean close(String said, String key) {
        String a = Names.sound(said.replaceAll("[\\s-]+", "")), b = Names.sound(key.replaceAll("[\\s-]+", ""));
        return said.equalsIgnoreCase(key) || b.length() > 3 && !a.isEmpty() && a.charAt(0) == b.charAt(0) && Names.far(a, b) <= b.length() * .12;
    }

    /** What to type in the end. */
    String fill(String text) {
        List<String> is = new ArrayList<>(all.values());
        StringBuilder b = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c >= FIRST && c < FIRST + is.size()) b.append(is.get(c - FIRST));
            else b.append(c);
        }
        return b.toString();
    }

    /** The same without it: what was saved is nothing to learn words from. */
    static String without(String text) {
        return text.replaceAll("[\ue000-\uf8ff]", "");
    }

    /** The words of the user's name, to know them by their sound. */
    List<String> names() {
        List<String> n = new ArrayList<>();
        for (String w : all.getOrDefault(NAME, "").split("[\\s.,]+")) if (w.length() > 2) n.add(w);
        return n;
    }
}
