package dev.relayapp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * English the way it is written: I, don't, Monday, Dhaka, WhatsApp. The English pack does that by itself; the Bangla pack, and English words that were
 * heard in Bangla letters, don't. Only words that cannot be anything else are touched.
 */
final class Proper {
    /** As each is written, by its small letters without an apostrophe. */
    private static final Map<String, String> WORDS = new HashMap<>();
    /** Those with nothing but capital letters, also the ones that sound like another word. */
    private static final Set<String> CAPITALS = new HashSet<>();
    /** Names of months that are everyday words as well, in English letters. */
    private static final Set<String> BOTH = Set.of("may", "march", "august");
    static {
        for (String w : ("I I'm I've I'd I'll don't can't won't didn't doesn't isn't aren't wasn't weren't couldn't wouldn't shouldn't hasn't haven't hadn't mustn't ain't that's what's there's here's where's who's how's "
                + "you're they're we've you've they've you'll they'll it'll that'll he's she's let's it's could've would've should've "
                + "Monday Tuesday Wednesday Thursday Friday Saturday Sunday January February March April May June July August September October November December Christmas Ramadan Eid "
                + "Dhaka Bangladesh Chattogram Chittagong Sylhet Khulna Rajshahi Barishal Barisal Rangpur Mymensingh Cumilla Comilla Gazipur Narayanganj Uttara Gulshan Banani Dhanmondi Mirpur Mohammadpur Farmgate Motijheel Bashundhara "
                + "India Pakistan Nepal Bhutan Myanmar China Japan Korea Malaysia Singapore Thailand Indonesia Vietnam Dubai Qatar Oman Kuwait Bahrain Iran Iraq Israel Palestine Egypt Turkey Russia Ukraine Germany France Italy Spain "
                + "Portugal England London Britain Ireland Europe Asia Africa America Canada Australia Brazil Argentina Mexico Kolkata Delhi Mumbai Saudi Arabia "
                + "English Bangla Bengali Hindi Urdu Arabic Spanish French German Chinese Japanese Korean Indian Pakistani Bangladeshi American British European Asian Muslim Islam Islamic Hindu Christian Buddhist "
                + "Facebook YouTube Google Gmail WhatsApp Instagram Messenger Telegram LinkedIn TikTok Twitter Snapchat Pinterest Reddit Discord Slack Zoom Netflix Spotify Amazon Microsoft Windows Android iPhone iPad iOS MacBook "
                + "Samsung Xiaomi Redmi Nokia Huawei Pixel Chrome Wikipedia ChatGPT OpenAI Claude Gemini Canva Figma Photoshop PowerPoint GitHub WordPress Shopify PayPal Uber Foodpanda Pathao Daraz bKash Nagad Bluetooth Wi-Fi "
                + "PDF SMS USB TV PC OTP GPS VPN ATM CEO HR CV API URL UK USA NID SSC HSC GPA CGPA BCS VIP DVD CD AC AI UI OK BBA MBA BSc MSc PhD FAQ QR").split(" ")) {
            WORDS.put(w.replaceAll("['-]", "").toLowerCase(Locale.ROOT), w);
            if (w.length() > 1 && w.equals(w.toUpperCase(Locale.ROOT))) CAPITALS.add(w.toLowerCase(Locale.ROOT));
        }
        // These are words of their own without the apostrophe or the capitals.
        for (String w : new String[] {"its", "lets", "wont", "ill", "id", "ac", "ok", "turkey", "chrome", "pixel", "windows", "ai", "nagad", "amazon", "zoom", "slack", "discord", "messenger"}) WORDS.remove(w);
        WORDS.put("ok", "OK");
        WORDS.put("wont", "won't");
    }
    /** What is always an apostrophe's s, by what follows. */
    private static final Set<String> IS = Set.of("a", "an", "the", "not", "ok", "okay", "my", "your", "our", "his", "their", "so", "too", "really", "just", "been", "going", "like", "me", "you", "now", "here", "there", "true", "raining",
            "possible", "because");
    private static final Set<String> WILL = Set.of("be", "go", "do", "call", "send", "let", "see", "get", "come", "take", "try", "check", "tell", "give", "make", "pay", "wait", "meet", "text", "have", "need", "ask", "buy", "bring", "start", "finish",
            "talk", "think", "find", "help", "show", "write", "never", "just", "also");

    /** In Bangla letters: what the Bangla pack writes for them. */
    private static final Map<String, String> HEARD = new HashMap<>();
    static {
        String[] h = {"আই", "I", "আইম", "I'm", "আ'ম", "I'm", "আইভ", "I've", "আইল", "I'll", "আই'ল", "I'll", "ডোন্ট", "don't", "ডোন্ড", "don't", "ডন্ট", "don't", "ক্যান্ট", "can't", "কান্ট", "can't", "ওন্ট", "won't", "ওয়ান্ট", "want", "ডিডন্ট", "didn't", "ডিডেন্ট", "didn't",
                "ডাজন্ট", "doesn't", "ডাজেন্ট", "doesn't", "ডাসেন্ট", "doesn't", "ডাজ্ন্ট", "doesn't", "ইজন্ট", "isn't", "ইজেন্ট", "isn't", "আরন্ট", "aren't", "ওয়াজন্ট", "wasn't", "ওয়াজেন্ট", "wasn't", "কুডন্ট", "couldn't", "উডন্ট", "wouldn't", "উডেন্ট", "wouldn't", "শুডন্ট", "shouldn't",
                "হ্যাভেন্ট", "haven't", "হ্যাভন্ট", "haven't", "হ্যাজেন্ট", "hasn't", "দ্যাটস", "that's", "দ্যাটস্", "that's", "হোয়াটস", "what's", "হোয়াটস্", "what's", "হোয়াট্স", "what's", "ইটস", "it's", "ইট্স", "it's", "ইটস্", "it's", "লেটস", "let's", "লেট্স", "let's", "লেটস্", "let's",
                "দেয়ারস", "there's", "ইউর", "your", "ইউ'র", "you're", "ইউআর", "you're", "দেয়ার", "there", "টুয়েসডে", "Tuesday", "টিউসডে", "Tuesday", "টুইসডে", "Tuesday", "ওয়েডনেসডে", "Wednesday", "ওয়েনসডে", "Wednesday", "ওয়েন্সডে", "Wednesday", "স্যাটারডে", "Saturday", "সাটারডে", "Saturday",
                "থার্সডে", "Thursday", "হোয়াটসঅ্যাপ", "WhatsApp", "হোয়াটসএপ", "WhatsApp", "হোয়াটস্যাপ", "WhatsApp", "ওয়াটসঅ্যাপ", "WhatsApp", "হোয়াটসআপ", "WhatsApp", "ইউকে", "UK", "এআই", "AI", "সিভি", "CV", "এটিএম", "ATM", "ভিপিএন", "VPN", "এপিআই", "API", "এসি", "AC", "এনআইডি", "NID", 
                "টিকটক", "TikTok", "চ্যাটজিপিটি", "ChatGPT", "ওয়াইফাই", "Wi-Fi", "আইওএস", "iOS", "আইপ্যাড", "iPad", "গিটহাব", "GitHub", "উইন্ডোজ", "Windows"};
        for (int i = 0; i < h.length; i += 2) HEARD.put(Roman.same(h[i]), h[i + 1]);
    }

    private Proper() {}

    /** The English word behind one in Bangla letters, if it is one that has an apostrophe or capitals of its own; else null. */
    static String heard(String word) {
        return HEARD.get(word);
    }

    /** One English word as it is written; itself when there is nothing to put right. */
    static String word(String english) {
        String is = WORDS.get(english.replace("'", "").replace("\u2019", "").toLowerCase(Locale.ROOT));
        return is == null ? english : is;
    }

    /** A word in small letters, with a capital one only if it always has that: Monday, but not may. */
    static String always(String low) {
        return BOTH.contains(low) ? low : word(low);
    }

    /** Whether a word in small letters is one that has only capital letters: AI. */
    static boolean capitals(String low) {
        return CAPITALS.contains(low);
    }

    /** Bangla words that only look like one of these: send, sleep, and "to him", which is as often OK. */
    private static final Set<String> NOT = Set.of("pathao", "nid", "ok");
    private static final Pattern END = Pattern.compile("(|y|r|e|te|er|ke|i|o)( .*)?");

    /** A Bangla word in English letters, with a capital letter if it is a name: Dhaka, and Dhakay as well. Null for any other. */
    static String name(String roman) {
        if (roman.equals("i")) return "I";
        String is = NOT.contains(roman) ? null : WORDS.get(roman);
        if (is != null) return is;
        for (int at = Math.min(roman.length(), 4); at <= roman.length(); at++) {
            String head = roman.substring(0, at), rest = roman.substring(at);
            is = NOT.contains(head) ? null : WORDS.get(head);
            if (is != null && is.indexOf('\'') < 0 && END.matcher(rest).matches()) return is + rest;
        }
        return null;
    }

    /** Words in English letters, but not in an address or a file's name. */
    private static final Pattern WORD = Pattern.compile("(?<![\\p{L}\\p{M}\\p{N}'\u2019@./_\\-])[A-Za-z]+(?:['\u2019][A-Za-z]+)?(?![\\p{L}\\p{M}\\p{N}'\u2019@/_\\-]|\\.[\\p{L}\\p{N}])");
    private static final Pattern TIME = Pattern.compile("^ time (to|for)\\b");
    private static final Pattern NEXT = Pattern.compile("^ ([A-Za-z]+)"), BEFORE = Pattern.compile("(?:\\b(?:in|on|since|by|until|till|from|of|last|next|this|every|early|late|mid)|\\d(?:st|nd|rd|th)?) $", Pattern.CASE_INSENSITIVE), DAY = Pattern.compile("^ \\d");

    /** A sentence as a pack heard it, with the words put right that are in English letters. */
    static String text(String t) {
        StringBuffer b = new StringBuffer();
        Matcher m = WORD.matcher(t);
        while (m.find()) {
            String w = m.group(), low = w.toLowerCase(Locale.ROOT), is = word(w), behind = t.substring(m.end()), before = t.substring(0, m.start());
            Matcher n = NEXT.matcher(behind);
            String next = n.find() ? n.group(1).toLowerCase(Locale.ROOT) : "";
            if (BOTH.contains(low)) is = BEFORE.matcher(before).find() && !next.equals("be") || DAY.matcher(behind).find() ? WORDS.get(low) : w;
            else if (low.equals("i") && next.equals("phone")) is = w;
            else if (low.equals("its") && (IS.contains(next) || TIME.matcher(behind).find())) is = "it's";
            else if (low.equals("lets") && !next.isEmpty() && !Set.of("me", "you", "him", "her", "us", "them", "people", "users").contains(next)) is = "let's";
            else if (low.equals("ill") && WILL.contains(next)) is = "I'll";
            if (w.length() > 1 && w.equals(w.toUpperCase(Locale.ROOT)) || is.equals(w.replace('\u2019', '\''))) is = w;
            // The start of a sentence keeps its capital.
            if (Character.isUpperCase(w.charAt(0)) && is.indexOf('\'') > 0) is = Character.toUpperCase(is.charAt(0)) + is.substring(1);
            m.appendReplacement(b, Matcher.quoteReplacement(is));
        }
        return m.appendTail(b).toString();
    }
}
