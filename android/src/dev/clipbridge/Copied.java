package dev.clipbridge;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells whether something that was copied is a link, a phone number or an address, and nothing else. When it is not sure, it is
 * ordinary text. No Android classes, so it can be tested on the Mac.
 */
record Copied(Kind kind, String title, String value) {
    /** `value` is what to open: the whole link, the number without its spaces, or the address on one line. */
    enum Kind { LINK, NUMBER, ADDRESS }

    private static final int ANY = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    /** Without “https://”, only what can hardly be the name of a file or of something in a program. */
    private static final Pattern LINK = Pattern.compile("(https?://)?((?:[\\p{L}\\d_-]+\\.)+[\\p{L}\\d-]{2,}|(?:\\d{1,3}\\.){3}\\d{1,3})(:\\d{1,5})?([/?#]\\S*)?", ANY),
            KNOWN = Pattern.compile("www\\..+\\..+|.+\\.(com|org|net|edu|gov)(\\.[a-z]{2})?", ANY);
    /** One line, with single spaces, dashes, dots or brackets between the digits. */
    private static final Pattern NUMBER = Pattern.compile("\\+?\\(?\\d(?:[ .()\\u2010-\\u2013-]{0,2}\\d)+"),
            GROUPS = Pattern.compile("\\(\\d{3}\\) ?\\d{3}[ .-]\\d{4}|\\d{3}([-. ])\\d{3}\\1\\d{4}");
    private static final Pattern DATE = Pattern.compile("\\d{1,2}([-. ])\\d{1,2}\\1\\d{4}.*|\\d{4}([-. ])\\d{1,2}\\2\\d{1,2}.*");

    private static final String STREET = "(?:Road|Rd|Street|St|Avenue|Ave|Lane|Ln|Drive|Dr|Boulevard|Blvd|Highway|Hwy|Parkway|Pkwy|Court|Ct|Square|Sq|Terrace|Place|Pl|Sarani|Way)\\b",
            BANGLA = "(?:রোড|সড়ক|সড়ক|লেন|গলি|এভিনিউ|বাসা|বাড়ি|বাড়ি|হাউস|হাউজ)";
    /** “House 12”, “Road No. 5” or “রোড ৫”, but also “10 Downing Street” and “Gulshan Avenue 45”. */
    private static final Pattern PLACE = Pattern.compile("\\b(?:House|Road|Rd|Lane|Avenue|Ave|Street)\\.?,? ?(?:No\\b)?[.:]? ?#?-?\\d+\\b"
            + "|\\b\\d+[A-Za-z]?(?:[/-]\\d*[A-Za-z]?)? (?:(?:\\p{Lu}[\\p{L}.'’-]*|\\d+(?:st|nd|rd|th)) ){1,3}" + STREET
            + "|\\b\\d+(?:st|nd|rd|th) " + STREET
            + "|" + BANGLA + " ?(?:নং|নম্বর)?[ .:#-]*\\d+|\\d+ ?(?:নং|নম্বর)? ?" + BANGLA
            + "|\\p{Lu}\\p{L}*(?:straße|strasse|str\\.) \\d+");
    /** A part with only the name of a place, or that with a postcode. */
    private static final Pattern TOWN = Pattern.compile("(?:\\d{4,6} )?(?:\\p{Lu}|[\\u0985-\\u09b9])[\\p{L}\\p{M}.'’-]+(?: [\\p{Lu}\\u0985-\\u09b9][\\p{L}\\p{M}.'’-]*){0,3}(?:[ -]+[A-Z\\d]{2,5}(?:[ -][A-Z\\d]{3,4})?)?");
    /** What an address does not have. */
    private static final Pattern OTHER = Pattern.compile("[?!=;{}<>_@$€£৳\"“”|\\\\]|://|\\.\\.|[.।] \\p{L}+ \\p{Ll}");
    private static final Pattern SMALL = Pattern.compile("(?<![\\p{L}\\d'’-])\\p{Ll}+");

    /** Null for ordinary text. */
    static Copied of(String text) {
        if (text == null || text.length() > 4000) return null;
        String s = text.strip();
        Copied c = link(s);
        if (c == null) c = number(s);
        return c == null ? address(s) : c;
    }

    /** A number that can hardly be anything else, also in the middle of a sentence: a mobile number, or one with its country. */
    private static final Pattern CALL = Pattern.compile("(?<![\\p{L}\\d/=#._+-])(?:\\+\\d{1,3}(?:[ ()-]{0,2}\\d){7,12}|(?:88)?01[3-9](?:[ -]?\\d){8}|09(?:[ -]?\\d){9}|\\(\\d{3}\\) ?\\d{3}[ -]\\d{4})(?![ -]?\\d|[\\p{L}/=_@])"),
            WEB = Pattern.compile("https?://[^\\s<>\"“”]+", ANY), LABEL = Pattern.compile("^[^\\p{L}\\d]*(?:[\\p{L}\\p{M}]+ ?){1,3}: *");

    /** The same, or the first of them in a longer text: a number, then a link, then an address on a line of its own. */
    static Copied in(String text) {
        Copied all = of(text);
        if (all != null || text == null || text.length() > 4000) return all;
        Matcher m = CALL.matcher(LoginCode.asciiDigits(text.replace('\u00a0', ' ')));
        while (m.find()) {
            Copied c = number(text.substring(m.start(), m.end()));
            if (c != null) return c;
        }
        m = WEB.matcher(text);
        while (m.find()) {
            Copied c = link(m.group().replaceAll("[.,;:!?)\\]}'’*।]+$", ""));
            if (c != null) return c;
        }
        for (String line : text.lines().toList()) {
            Copied c = address(LABEL.matcher(line.strip()).replaceFirst(""));
            if (c != null) return c;
        }
        return null;
    }

    private static Copied link(String s) {
        Matcher m = LINK.matcher(s);
        if (s.length() > 2000 || !m.matches()) return null;
        String host = m.group(2);
        boolean whole = m.group(1) != null;
        if (!whole && !KNOWN.matcher(host).matches()) return null;
        if (host.startsWith("127.") || host.chars().allMatch(c -> c == '.' || Character.isDigit(c)) && host.split("\\.").length != 4) return null;
        String path = m.group(4) == null ? "" : m.group(4).split("[?#]", 2)[0];
        String title = (host.regionMatches(true, 0, "www.", 0, 4) ? host.substring(4) : host) + (path.endsWith("/") ? path.substring(0, path.length() - 1) : path);
        // Android only knows these names in small letters.
        return new Copied(Kind.LINK, title, whole ? m.group(1).toLowerCase(java.util.Locale.ROOT) + s.substring(m.end(1)) : "https://" + s);
    }

    private static Copied number(String s) {
        if (s.regionMatches(true, 0, "tel:", 0, 4)) s = s.substring(4).strip();
        if (s.length() > 30) return null;
        String n = LoginCode.asciiDigits(s.replace('\u00a0', ' '));
        if (!NUMBER.matcher(n).matches() || DATE.matcher(n).matches() || n.matches("\\+?\\d+\\.\\d+")) return null;
        String digits = n.replaceAll("\\D", "");
        int many = digits.length();
        // A number that could as well be an amount, an order or an account is none.
        boolean sure = n.startsWith("+") ? many >= 8 && many <= 15
                : digits.startsWith("01") ? many == 11 || many == 10
                : digits.startsWith("00") ? many >= 11 && many <= 16 && digits.charAt(2) != '0'
                : digits.startsWith("0") ? many >= 9 && many <= 11
                : digits.startsWith("8801") && many == 13 || GROUPS.matcher(n).matches();
        if (!sure) return null;
        return new Copied(Kind.NUMBER, s, (n.startsWith("+") || digits.startsWith("8801") && many == 13 ? "+" : "") + digits);
    }

    private static Copied address(String s) {
        if (s.length() < 10 || s.length() > 200 || s.lines().count() > 6) return null;
        String line = s.replaceAll("\\s*,?\\s*\\R\\s*", ", ").replaceAll("[ \\t\\u00a0]+", " "), n = LoginCode.asciiDigits(line);
        if (OTHER.matcher(n).find() || !PLACE.matcher(n).find()) return null;
        // A sentence has words that begin small.
        if (SMALL.matcher(n).results().count() > 2) return null;
        String[] parts = n.replaceAll("[.,।]$", "").split(", ?");
        for (String p : parts) if (parts.length > 1 && !PLACE.matcher(p).find() && TOWN.matcher(p.strip()).matches()) return new Copied(Kind.ADDRESS, line, line);
        return null;
    }
}
