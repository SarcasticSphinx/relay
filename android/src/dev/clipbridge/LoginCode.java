package dev.clipbridge;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the login code in a text message, or null when the message has none. No Android classes, so it can be tested on the Mac. */
final class LoginCode {
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    /** The standard last line of codes meant for a website: “@example.com #123456”. */
    private static final Pattern WEB = Pattern.compile("(?m)^@[\\w.-]+ #([A-Za-z0-9]{4,10})\\b");
    private static final Pattern KEYWORD = Pattern.compile("\\b(otp|code|passcode|pin|one[- ]time|2fa|verification|"
            + "c[oó]digo)\\b|কোড|ওটিপি|পিন", FLAGS);
    /** “Never share your PIN” appears in ordinary bank messages; “don't share this code” only in real ones. */
    private static final Pattern WARNING = Pattern.compile("\\b(never|do not|don['’]t|not to)\\b[^.!\\n]{0,20}\\b(share|disclose|give|tell)\\b[^.!\\n]*"
            + "|[^.!।\\n]*শেয়ার[^.!।\\n]*|[^.!।\\n]*শেয়ার[^.!।\\n]*", FLAGS);
    private static final Pattern THIS = Pattern.compile("\\bthis\\b|এই", FLAGS);
    private static final Pattern OTHER_CODES = Pattern.compile("\\b(promo|coupon|discount|voucher|referral|gift|zip|postal|area|country)\\w*\\s+code\\b", FLAGS);
    private static final Pattern NUMBER = Pattern.compile("(?<![\\p{L}\\d.,/:+#*৳$€£₹-])(?:[A-Z]{1,3}-)?(\\d{3}[- ]\\d{3}|\\d{4,8})(?![\\p{L}\\d/:#*%]|[.,-]\\d|\\s?(?:tk|bdt|taka|usd|টাকা)\\b)",
            Pattern.CASE_INSENSITIVE);
    /** What comes right before a number that is something else: an amount, account, card, phone or reference. */
    private static final Pattern NOT_A_CODE = Pattern.compile("(\\b(tk|bdt|taka|rs|inr|usd|a/c|ac|acc|account|card|ending|ending in|ending with|call|helpline|hotline|dial|ref|trxid|txnid|order|invoice|"
            + "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)|[৳$€£₹])[\\s.:#*xX-]*(no|number)?[\\s.:#*xX-]*$", FLAGS);
    private static final Pattern MIXED = Pattern.compile("\\b(?:code|otp|passcode)\\s*(?:is|:|=)[\\s:]*(?=[A-Z0-9]*\\d)([A-Z0-9]{5,8})\\b");
    private static final Pattern LOGIN = Pattern.compile("verif|log ?in|sign|otp|secur|authent|one[- ]time", FLAGS);
    private static final int MAX_DISTANCE = 70;

    static String find(String message) {
        if (message == null) return null;
        String text = asciiDigits(message);
        Matcher web = WEB.matcher(text);
        if (web.find()) return web.group(1);

        String words = blank(OTHER_CODES, blank(WARNING, text));
        String best = null;
        int bestDistance = MAX_DISTANCE + 1;
        Matcher n = NUMBER.matcher(text);
        while (n.find()) {
            if (NOT_A_CODE.matcher(text.substring(Math.max(0, n.start() - 25), n.start())).find()) continue;
            Matcher k = KEYWORD.matcher(words);
            while (k.find()) {
                int distance = k.end() <= n.start() ? n.start() - k.end() : k.start() - n.end();
                if (distance >= 0 && distance < bestDistance) {
                    bestDistance = distance;
                    best = n.group(1).replaceAll("[- ]", "");
                }
            }
        }
        if (best != null) return best;
        Matcher mixed = MIXED.matcher(words);
        return mixed.find() && LOGIN.matcher(words).find() ? mixed.group(1) : null;
    }

    /** Replaces matches with spaces, so positions stay the same. */
    private static String blank(Pattern p, String text) {
        StringBuilder out = new StringBuilder(text);
        Matcher m = p.matcher(text);
        while (m.find()) {
            if (p == WARNING && THIS.matcher(m.group()).find()) continue;
            for (int i = m.start(); i < m.end(); i++) out.setCharAt(i, ' ');
        }
        return out.toString();
    }

    private static String asciiDigits(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) out.append(Character.isDigit(c) ? (char) ('0' + Character.digit(c, 10)) : c);
        return out.toString();
    }
}
