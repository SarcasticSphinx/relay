package dev.relayapp;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes out what slips in while somebody thinks: "um", and a little word said twice. Bangla says many words twice on purpose, aste aste, ki ki and
 * boro boro, and so do numbers, so only words are touched that nobody writes twice. Found in transcripts of conversations and in comments.
 */
final class Slips {
    private static final String START = "(?<![\\p{L}\\p{M}\\p{N}'’@._-])", END = "(?![\\p{L}\\p{M}\\p{N}'’@_-])", GAP = "(?:\\s*,)?\\s+", MORE = "(?=\\s*,?\\s+[\\p{L}\\p{N}])";
    /** Who: these can also end one thing and begin the next, "the book is mine, my brother..." */
    private static final String WHO = "আমি|আমার|আমরা|আমাদের|আমাকে|আমারে|তুমি|তোমার|তোমরা|তোমাকে|তোমাদের|তুই|তোর|তোকে|আপনি|আপনার|আপনারা|আপনাকে|তার|তাকে|তারা|ওর|এরা|ওরা|I|we|he|she|they";
    private static final String LITTLE = "কিন্তু|মানে|তো|যদি|তাহলে|তাইলে|কারণ|এবং|তারপর|তারপরে|এখন|তখন|যখন|the|a|an|to|and|but|of|my|your|our|their|if|with|from|for|at|because|I'm|we're|I've|I'll";
    /** What can follow one of those in a beginning that is said again: "it was, it was", "ami kalke ami kalke". */
    private static final String NEXT = "একটু|একটা|কালকে|কাল|আজকে|আজ|এই|ওই|যে|না|কি|আর|it|you|this|that|is|was|were|are|can|could|will|would|should|have|had|has|do|did|think|want|need|mean|am|in|on|not|just";
    /** With these at the beginning only what begins a sentence is a slip: "that is what it was, it was good". */
    private static final String FIRST = "it|you|this|that|can|could|will|would|should|do|did|is|was|are|have|in|on|there";
    /** These are said twice on purpose as well, "ei ei jinish", but then without a pause. */
    private static final String PAUSED = "এই|ওই|আর|একটা";
    private static final int CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern AGAIN = Pattern.compile(START + "(" + same("(?:" + WHO + "|" + LITTLE + "|" + FIRST + ")(?:\\s+(?:" + WHO + "|" + LITTLE + "|" + NEXT + ")){0,3}?") + ")((?:" + GAP + "\\1)+)" + END + MORE, CASE);
    private static final Pattern PAUSE = Pattern.compile(START + "(" + same(PAUSED) + ")(?:\\s*,\\s+\\1)+" + END + MORE, CASE);
    private static final Set<String> WHOM = words(WHO), ONE = words(FIRST), LINKS = words("কিন্তু|মানে|তো|যদি|তাহলে|তাইলে|কারণ|এবং|আর|যে|হ্যাঁ|না|but|and|so|because|if|that|then");
    /** "Hmm" and "uh-huh" are answers. The model writes "uh" as "ah", which is only that in the middle of a sentence and with a pause behind it. */
    private static final String SOUND = same("(?:u+m+|u+h+m*|erm+|উ+ম+্?|উম্ম+|উহ্?ম)");
    private static final Pattern ALONE = Pattern.compile("(^|[।.?!]\\s*)" + SOUND + "\\s*[।.?!]+\\s*", CASE), UM = Pattern.compile("\\s*,?\\s*" + START + SOUND + "(?![\\p{L}\\p{M}\\p{N}'’@_-]|\\s+h[ua]h?\\b)\\s*,?", CASE),
            AH = Pattern.compile("(?<=[\\p{L}\\p{M}\\p{N}]{2}),?\\s+(?:a+h+|আহ?)\\s*,", CASE);

    private static String same(String s) {
        return Roman.same(s);
    }

    private static Set<String> words(String s) {
        return Set.of(same(s).toLowerCase(java.util.Locale.ROOT).split("\\|"));
    }

    static String clean(String text) {
        String t = same(text);
        boolean capital = !t.isEmpty() && Character.isUpperCase(t.charAt(0));
        t = ALONE.matcher(t).replaceAll("$1");
        t = AH.matcher(UM.matcher(t).replaceAll(" ")).replaceAll(" ");
        t = t.replaceAll("\\s+([,।.?!])", "$1").replaceAll("(^|[।?!.]\\s)[,।.]\\s*", "$1").replaceAll(" {2,}", " ").strip();
        for (int at = 0; ; ) {
            Matcher m = AGAIN.matcher(t);
            if (!m.find(at)) break;
            if (slip(t, m)) {
                t = t.substring(0, m.end(1)) + t.substring(m.end());
                at = m.start();
            } else at = m.end(1);
        }
        t = PAUSE.matcher(t).replaceAll("$1");
        if (!t.matches("(?s).*[\\p{L}\\p{N}].*")) return "";
        return capital ? Character.toUpperCase(t.charAt(0)) + t.substring(1) : t;
    }

    private static boolean slip(String t, Matcher m) {
        String said = m.group(1).toLowerCase(java.util.Locale.ROOT), before = t.substring(0, m.start()).stripTrailing(), word = said.split("\\s+")[0];
        boolean begins = before.isEmpty() || ",।.?!\n".indexOf(before.charAt(before.length() - 1)) >= 0;
        // C, a, a, t
        if (word.equals("a") && t.substring(m.end()).matches("(?s)[\\s,]*\\p{L}(?!\\p{L}).*")) return false;
        // "log in in the morning", "is is"
        if (ONE.contains(word)) return begins && said.contains(" ");
        if (begins || !WHOM.contains(word) || m.group(2).indexOf(',') < 0) return true;
        return LINKS.contains(before.substring(before.lastIndexOf(' ') + 1).toLowerCase(java.util.Locale.ROOT));
    }
}
