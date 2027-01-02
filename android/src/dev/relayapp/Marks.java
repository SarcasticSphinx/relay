package dev.relayapp;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Question marks, new lines and numbered lists. The Bangla pack ends nearly every sentence with a full stop, so what is a question is told from its
 * words, as people who write know it. Commas are left out: hardly anybody types them in a message.
 */
final class Marks {
    private static final Pattern WORD = Pattern.compile("[\\u0980-\\u09e5\\u09f0-\\u09ff]+|[a-z]+");
    private static final Set<String> ASK = words("কি কী কখন কবে কোথায় কোথা কই কেন কেনো ক্যান ক্যানো কেমন কেমনে ক্যামনে ক্যামন কেম্নে কিভাবে কীভাবে কত কতো কতটা কতটুকু কতটুক কতক্ষণ কতক্ষন কতদিন কতদূর "
            + "কতজন কতগুলা কতগুলো কয়টা কয়টায় কয়টার কয়জন কয়দিন কার কাকে কারে কাদের কোন কোনটা কোনটার কোনটি কোনদিন কিসের কিসে কে কেডা নাকি");
    /** Somebody who doesn't know, or tells what somebody asked, is not asking. */
    private static final Pattern TELLS = Pattern.compile("(?<![\\u0980-\\u09ff])(" + Roman.same("জানি না|জানিনা|জানতাম না|জানে না|জানেনা|বুঝি না|বুঝিনা|বুঝলাম না|বুঝতে পার\\S* না|বুঝতেছি না|বুঝতেসি না|মনে নাই|মনে নেই|"
            + "মনে পড়ছে না|(কেন|কেনো|কেমন) (জানি|যেন)|(কি|কী) (যে|যেন)|(কোথায়|কবে|কে|কোন) যেন|দেখি (কি|কী)|দেখা যাক|(জিজ্ঞেস|জিজ্ঞাসা) কর\\S*|জিগাও|জানাবা|জানাবেন|জানাইয়ো|জানাইও|জানিও|জানায়ো|জানাবো|"
            + "জানাচ্ছি|জানার জন্য|সেটা|সেইটা|সেটাই|তাতে|তা নিয়ে|বলে (দিব|দেব)\\S*|বলতে (কি|কী)|দেখাবো|দেখাব|শিখাবো|বুঝাবো|আর (কি|কী)|আরকি|আমাকে (বলো|বইলো|বলবা)") + ")(?![\\u0980-\\u09ff])");
    private static final Set<String> NOT = words("না নাই নেই নাহ নয়"), MUCH = words("সুন্দর ভালো মজা মজার কষ্ট কষ্টের বড় ছোট কিছু মানুষ কথা দিন বার রকম সহজ"), SINCE = words("ধরে থেকে যাবৎ");

    private static Set<String> words(String s) {
        return Set.of(Roman.same(s).split(" "));
    }

    /** Whether a sentence in Bangla letters asks something. */
    static boolean asks(String sentence) {
        String t = Roman.same(sentence).toLowerCase(java.util.Locale.ROOT);
        List<String> w = new ArrayList<>();
        for (Matcher m = WORD.matcher(t); m.find(); ) w.add(m.group());
        if (w.isEmpty() || TELLS.matcher(t).find()) return false;
        int n = w.size();
        boolean not = NOT.contains(w.get(n - 1));
        for (int i = 0; i < n; i++) {
            String is = w.get(i), next = i + 1 < n ? w.get(i + 1) : "";
            if (!ASK.contains(is)) continue;
            switch (is) {
                case "নাকি" -> { if (n == 1 || i < n - 2) continue; }
                // Elsewhere than at the start this is mostly an ending that was heard as a word of its own: Karim ke.
                case "কে" -> { if (n == 1 || not || i > 0 && !w.get(i - 1).equals(is)) continue; }
                // Any problem, and no problem.
                case "কোন" -> { if (i > 1 || n == 1 || any(w.subList(i + 1, n))) continue; }
                case "কত", "কতো" -> { if (MUCH.contains(next)) continue; }
                default -> { if (SINCE.contains(next)) continue; }
            }
            return true;
        }
        return false;
    }

    private static boolean any(List<String> behind) {
        for (String w : behind) if (NOT.contains(w) || w.length() > 2 && w.endsWith("লে")) return true;
        return false;
    }

    private static final Pattern STOP = Pattern.compile("([^।.?!\\n]+)[।.](?=\\s|$)");

    static String questions(String text) {
        // The pack sometimes sets no mark at all behind a few words.
        if (!text.isBlank() && !text.matches("(?s).*[।.?!,\\n].*") && text.strip().split("\\s+").length <= 6 && asks(text)) return text + "?";
        StringBuilder b = new StringBuilder(text);
        for (Matcher m = STOP.matcher(text); m.find(); ) if (asks(m.group(1))) b.setCharAt(m.end() - 1, '?');
        return b.toString();
    }

    // ---- Lines

    private static final String[][] NUMBERS = {{"এক", "ওয়ান", "one", "1", "১"}, {"দুই", "টু", "two", "2", "২"}, {"তিন", "থ্রি", "three", "3", "৩"}, {"চার", "ফোর", "four", "4", "৪"}, {"পাঁচ", "ফাইভ", "five", "5", "৫"},
            {"ছয়", "সিক্স", "six", "6", "৬"}, {"সাত", "সেভেন", "seven", "7", "৭"}, {"আট", "এইট", "eight", "8", "৮"}, {"নয়", "নাইন", "nine", "9", "৯"}, {"দশ", "টেন", "ten", "10", "১০"}};
    private static final String END = "(?![\\p{L}\\p{M}\\p{N}])[,:।.]?\\s*", START = "(?<![\\p{L}\\p{M}\\p{N}])";
    /** "এক নম্বর", "নাম্বার ওয়ান" and "number one", for each number. */
    private static final Pattern[] MARKS = new Pattern[NUMBERS.length];
    static {
        for (int i = 0; i < MARKS.length; i++) {
            String n = "(?:" + Roman.same(String.join("|", NUMBERS[i])) + ")", mark = "(?:নম্বর|নাম্বার|number)";
            MARKS[i] = Pattern.compile(START + "(?:" + n + "\\s+" + mark + "|" + mark + "\\s+" + n + ")" + END, Pattern.CASE_INSENSITIVE);
        }
    }
    /** "নতুন লাইন", unless somebody needs a new line, or it is one for gas. */
    private static final Pattern LINE = Pattern.compile("\\s*" + START + "(?:নিউ লাইন|নেক্সট লাইন|new line|next line|(?<!র )নতুন লাইন(?!\\s+(?:লাগ|নি|নে|দি|দে|টান|এর|আন|চা|কর|হ)))" + END, Pattern.CASE_INSENSITIVE);

    /** The number the list has come to, and a sentence that may be the first point of one: it is one once a second follows. */
    private int point;
    private String held = "";

    /** What to type now that this sentence was heard; can be nothing yet. */
    String next(String sentence) {
        String now = Normalizer.normalize(sentence, Normalizer.Form.NFC), all = LINE.matcher(held.isEmpty() ? now : held + " " + now).replaceAll("\n");
        boolean waited = !held.isEmpty();
        held = "";
        StringBuilder b = new StringBuilder();
        while (point < MARKS.length) {
            Matcher m = MARKS[point].matcher(all);
            if (!m.find()) break;
            String behind = all.substring(m.end());
            if (point == 0) {
                Matcher two = MARKS[1].matcher(behind);
                if (!two.find()) {
                    // Only what starts a sentence can wait, and only for the next one.
                    if (waited || m.start() > 0 && !ends(all.substring(0, m.start()))) break;
                    held = all.substring(m.start());
                    return b.append(all, 0, m.start()).toString().stripTrailing();
                }
                if (!points(behind.substring(0, two.start()), behind.substring(two.end()))) break;
            } else if (behind.isBlank()) break;
            String before = all.substring(0, m.start()).stripTrailing();
            b.append(before).append(before.isEmpty() || ends(before) ? "\n" : "।\n").append(++point).append(". ");
            all = behind.isEmpty() ? "" : Character.toUpperCase(behind.charAt(0)) + behind.substring(1);
        }
        return b.append(all).toString();
    }

    /** What was still waiting, when no more follows. */
    String rest() {
        String s = held;
        held = "";
        return s;
    }

    private static boolean ends(String before) {
        return before.stripTrailing().matches("(?s).*[।.?!\\n]");
    }

    /** Two points say two things: "gate number one and gate number two" are no list. */
    private static boolean points(String one, String two) {
        String[] a = one.strip().split("[\\s।.,]+"), b = two.strip().split("[\\s।.,]+");
        String last = a[a.length - 1];
        return a.length > 1 && !b[0].isEmpty() && !a[0].equals(b[0]) && !last.equals("আর") && !last.equals("ও") && !last.equals("এবং") && !last.equals("and") && !last.equals("or") && !last.equals("বা");
    }
}
