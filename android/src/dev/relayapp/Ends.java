package dev.relayapp;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The mark at the end of a sentence. It waits until the next one is heard: whoever stops to think goes on with the same sentence, and only when both are
 * heard together is it clear what belongs between them.
 */
final class Ends {
    private static final Pattern END = Pattern.compile("[।.?!,;:]+\\z"), LAST = Pattern.compile("(?s).*(?:[।.?!]\\s|\\n)");
    /** The sentence as far as it was said, and the mark that waits behind it. */
    private String so = "", mark = "";
    /** Whether nothing came of what was heard last: it was only an "um". */
    private boolean nothing;

    /** `behind` is the mark that both have between them when they are heard together; null if nobody can tell. */
    void know(String behind) {
        if (behind == null || own()) return;
        // A full stop says only that it ends there. That it was a question is known already.
        boolean ends = ends(behind), plain = behind.equals(".") || behind.equals("।");
        if (nothing ? ends && !ends(mark) : !ends || !ends(mark) || !plain) mark = behind;
    }

    /**
     * The same for what was said a while later, but right behind the last sentence. `typed` is the mark that went in there, and `now` the one it has: whoever
     * changed it wants it so. If nobody can tell, the sentence was over.
     */
    void later(String typed, String now, String behind) {
        if (!now.equals(typed)) mark = now;
        else if (behind != null) know(behind);
        else if (mark.isEmpty() && !so.isEmpty() && !own()) mark = stop();
    }

    private String stop() {
        int i = so.length() - 1;
        while (i > 0 && !Character.isLetter(so.charAt(i))) i--;
        return so.charAt(i) >= 0x980 && so.charAt(i) <= 0x9ff ? "।" : ".";
    }

    /** What a field has between the words that went in last and the cursor: their mark, a space or nothing. Null once there is anything else. */
    static String between(String field, String words) {
        int f = bare(field), w = bare(words);
        return w > 0 && plain(field.substring(0, f)).endsWith(plain(words.substring(0, w))) ? field.substring(f) : null;
    }

    /** Some apps turn a space or an apostrophe into one of their own. */
    private static String plain(String text) {
        return text.replace('\u00a0', ' ').replace('’', '\'');
    }

    private static int bare(String text) {
        int n = text.length();
        while (n > 0 && "।.?!,;:… \u00a0".indexOf(text.charAt(n - 1)) >= 0) n--;
        return n;
    }

    /** A sentence of its own starts with a capital letter, also one that was heard together with the last one. */
    String first(String sentence) {
        return on() || sentence.isEmpty() ? sentence : Character.toUpperCase(sentence.charAt(0)) + sentence.substring(1);
    }

    /** What goes behind the last sentence. */
    String mark() {
        return mark;
    }

    /** Whether what is said now goes on with the last sentence. */
    boolean on() {
        return !so.isEmpty() && !ends(mark) && !own();
    }

    /** The next sentence, without the mark at its end. Whether it asks something is told from all of it. */
    String next(String sentence) {
        String before = on() && !sentence.startsWith("\n") ? so + mark + " " : "", all = Marks.questions(before + sentence);
        Matcher m = END.matcher(all);
        int end = m.find() ? Math.max(m.start(), before.length()) : all.length();
        mark = all.substring(end);
        so = all.substring(0, end);
        m = LAST.matcher(so);
        if (m.lookingAt()) so = so.substring(m.end());
        nothing = false;
        return all.substring(before.length(), end);
    }

    /** Nothing came of what was heard. */
    void nothing() {
        nothing = true;
    }

    /** Whether the sentence is over with it. After a comma it isn't. */
    private static boolean ends(String mark) {
        return mark.matches(".*[।.?!].*");
    }

    /** The user's address or number, said alone. It stands there without a mark. */
    private boolean own() {
        char last = so.isEmpty() ? 0 : so.charAt(so.length() - 1);
        return mark.isEmpty() && last >= '\ue000' && last <= '\uf8ff';
    }
}
