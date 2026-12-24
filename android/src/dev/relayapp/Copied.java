package dev.relayapp;

import java.util.Arrays;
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

    private static final String STREET = "(?:Road|Rd|Street|St|Avenue|Ave|Lane|Ln|Drive|Dr|Boulevard|Blvd|Highway|Hwy|Parkway|Pkwy|Court|Ct|Square|Sq|Terrace|Place|Pl|Sarani|Sharani|Way)\\b",
            BANGLA = "(?:রোড|সড়ক|লেন|গলি|এভিনিউ|বাসা|বাড়ি|হাউস|হাউজ|হোল্ডিং)", NO = "[ .,:#-]{0,3}(?:(?:no|নং|নম্বর)[ .:#-]{0,3})?";
    /** “House 12”, “Road No. 5” or “রোড ৫”, but also “10 Downing Street” and “Gulshan Avenue 45”. */
    private static final String AT = "(?i:\\b(?:house|home|road|rd|lane|avenue|ave|street|holding|sarani|sharani)" + NO + "\\d+(?:[/-]?[a-z\\d]{1,3})?\\b)"
            + "|\\b\\d+[A-Za-z]?(?:[/-]\\d*[A-Za-z]?)? (?:(?:\\p{Lu}[\\p{L}.'’-]*|\\d+(?:st|nd|rd|th)) ){1,3}" + STREET
            + "|\\b\\d+(?:st|nd|rd|th) " + STREET
            + "|" + BANGLA + NO + "\\d+(?:/[\\p{L}\\d]{1,2})?|\\d+ ?(?:নং|নম্বর)? ?" + BANGLA
            + "|\\p{Lu}\\p{L}*(?:straße|strasse|str\\.) \\d+[a-z]?";
    /** What a part of a town or a building has: “Sector-16”, “Block C”, “5th floor” or “Mirpur 10”. */
    private static final String IN = "(?i:\\b(?:sector|block|plot|flat|apartment|apt|floor|level|suite|unit|section|ward|building|bldg|mirpur|uttara|nikunja)" + NO + "(?:\\d{1,4}(?:[/-]?[a-z])?|[a-z](?:[/-]?\\d{1,3})?)\\b)"
            + "|(?i:\\b\\d{1,2}(?:st|nd|rd|th) floor\\b)|\\b[HR](?:[#-] ?|[#-]? )\\d{1,3}\\b"
            + "|(?:সেক্টর|ব্লক|প্লট|ফ্ল্যাট|সেকশন|ওয়ার্ড|লেভেল|মিরপুর|উত্তরা)" + NO + "(?:\\d+|[\\u0995-\\u09b9](?![\\p{L}\\p{M}]))|\\d+(?:য়|ম|র্থ|ষ্ঠ)? ?তলা";
    /** Parts of Dhaka and the other big towns, and the districts, as they are written most. */
    private static final String AREA = "(?i:\\b(?:adabor|agargaon|aftabnagar|ambarkhana|ashulia|azampur|azimpur|badda|bailey road|banani|banasree|bangla ?motor|baridhara|bashundhara|bosila|cantonment|chawkbazar|dakshinkhan|demra|dhanmondi|"
            + "di[yj]a ?bari|elephant road|eskaton|farmgate|gabtoli|gendaria|green road|gulistan|gulshan|halishahar|hatirpool|hazaribagh|jatrabari|jigatola|kafrul|kalabagan|kallyanpur|kamalapur|kamrangirchar|karwan ?bazar|kawran ?bazar|"
            + "kazipara|keraniganj|khilgaon|khilkhet|khulshi|kuril|lalbagh|lalmatia|malibagh|mirpur|moghbazar|mogbazar|mohakhali|mohammadpur|motijheel|mugda|nasirabad|new ?market|niketan|nikunja|notun ?bazar|old dhaka|pallabi|paltan|panchlaish|"
            + "rampura|ramna|rayer ?bazar|sadarghat|savar|segunbagicha|shahbagh?|shantinagar|shegunbagicha|she[rw]+apara|shyamoli|shyampur|sutrapur|tejgaon|tongi|turag|uttara|uttar ?khan|vatara|wari|zindabazar|zigatola|agrabad)\\b)"
            + "|(?:দিয়াবাড়ি|উত্তরা|মিরপুর|ধানমন্ডি|ধানমণ্ডি|গুলশান|বনানী|বনশ্রী|বাড্ডা|বারিধারা|বসুন্ধরা|মোহাম্মদপুর|মতিঝিল|রামপুরা|খিলগাঁও|খিলক্ষেত|ফার্মগেট|শ্যামলী|আগারগাঁও|তেজগাঁও|মহাখালী|মগবাজার|মালিবাগ|যাত্রাবাড়ী|যাত্রাবাড়ি|লালমাটিয়া|লালবাগ|"
            + "পল্টন|শাহবাগ|নিকুঞ্জ|কুড়িল|টঙ্গী|সাভার|আশুলিয়া|আজিমপুর|কারওয়ান ?বাজার|আগ্রাবাদ|হালিশহর)(?!\\p{M})";
    private static final String DISTRICT = "(?i:\\b(?:dhaka|chittagong|chattogram|chattagram|sylhet|rajshahi|khulna|barishal|barisal|rangpur|mymensingh|cumilla|comilla|gazipur|narayanganj|narsingdi|narshingdi|tangail|faridpur|manikganj|munshiganj|"
            + "madaripur|gopalganj|shariatpur|rajbari|kishoreganj|jamalpur|sherpur|netrokona|bogura|bogra|pabna|sirajganj|natore|naogaon|joypurhat|chapai ?nawabganj|dinajpur|thakurgaon|panchagarh|nilphamari|lalmonirhat|kurigram|gaibandha|"
            + "jashore|jessore|satkhira|bagerhat|narail|magura|jhenaidah|kushtia|chuadanga|meherpur|bhola|patuakhali|barguna|pirojpur|jhalokati|feni|noakhali|lakshmipur|laxmipur|chandpur|brahmanbaria|cox['’]?s bazar|rangamati|bandarban|"
            + "khagrachh?ari|habiganj|moulvibazar|sunamganj)\\b)|(?:ঢাকা|চট্টগ্রাম|সিলেট|রাজশাহী|খুলনা|বরিশাল|রংপুর|ময়মনসিংহ|কুমিল্লা|গাজীপুর|নারায়ণগঞ্জ|নরসিংদী|টাঙ্গাইল|ফরিদপুর|বগুড়া|পাবনা|যশোর|কুষ্টিয়া|নোয়াখালী|ফেনী|চাঁদপুর|দিনাজপুর|কক্সবাজার)(?!\\p{M})";
    /** Not a year. */
    private static final String CODE = "\\b(?!20[1-3]\\d\\b)[1-9]\\d{3}\\b";
    private static final Pattern PLACE = nfc(AT), INSIDE = nfc(IN), NEAR = nfc(AREA), TOWN = nfc(DISTRICT), POST = nfc("(?:" + AREA + "|" + DISTRICT + ")[ ,-]{0,3}" + CODE),
            /** A part with nothing but these, and one that is only a name, also with a postcode. */
            KNOWN_PART = nfc("(?:(?:" + AT + "|" + IN + "|" + AREA + "|" + DISTRICT + "|" + CODE + "|(?i:\\bbangladesh\\b)|বাংলাদেশ)[ .#-]*+)++"),
            NAME = nfc("(?:\\d{4,6} )?(?:\\p{Lu}|[\\u0985-\\u09b9])[\\p{L}\\p{M}.'’-]+(?: [\\p{Lu}\\u0985-\\u09b9][\\p{L}\\p{M}.'’-]*){0,3}(?:[ -]+[A-Z\\d]{2,5}(?:[ -][A-Z\\d]{3,4})?)?");
    /** What an address does not have. */
    private static final Pattern OTHER = Pattern.compile("[?!=;{}<>_@$€£৳%\"“”|\\\\]|://|\\.\\.|[.।] \\p{L}+ \\p{Ll}");
    /** Another label than of its number, as in “Phone: ”. */
    private static final Pattern MORE = Pattern.compile("\\b(?!(?:house|road|street|lane|sector|block|plot|flat|floor|level|holding|section|ward|বাসা|রোড|সেক্টর|ব্লক|ফ্ল্যাট)\\b)[\\p{L}\\p{M}]{3,} ?:", ANY);
    private static final Pattern SMALL = Pattern.compile("(?<![\\p{L}\\d'’-])\\p{Ll}[\\p{L}'’]*"),
            /** Small words that an address can have as well. */
            USUAL = Pattern.compile("(?i:of|the|and|no|near|beside|opposite|behind|road|street|lane|avenue|house|sector|block|plot|flat|floor|level|building|market|bazar|mosque|school|college|hospital|para|nagar|bangladesh)");
    /** “Address:” before it. */
    private static final Pattern LABEL = Pattern.compile("^[^\\p{L}\\d]*(?:[\\p{L}\\p{M}]+ )?(?:address|location|ঠিকানা)\\s*(?:[:：-]|\\R)\\s*", ANY);

    /** Bangla letters with a dot can be written in two ways; this is one of them. */
    private static Pattern nfc(String s) {
        return Pattern.compile(plain(s));
    }

    private static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC);
    }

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
            WEB = Pattern.compile("https?://[^\\s<>\"“”]+", ANY);

    /** The same, or the first of them in a longer text: a number, then a link, then an address on a line of its own. */
    static Copied in(String text) {
        Copied whole = of(text);
        if (whole != null || text == null || text.length() > 4000) return whole;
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
        java.util.List<String> lines = Arrays.stream(text.split("\\R")).map(String::strip).filter(l -> !l.isEmpty()).collect(java.util.stream.Collectors.toList());
        for (int i = 0; i < lines.size(); i++) {
            Copied best = address(lines.get(i));
            // It can go on over the next lines, as far as they are only about the place, or begin after “Address:”.
            String all = lines.get(i);
            boolean told = LABEL.matcher(all + "\n").matches();
            for (int k = i + 1; k < Math.min(lines.size(), i + 6) && (told && k == i + 1 || known(lines.get(k))); k++) {
                all += "\n" + lines.get(k);
                Copied c = address(all);
                if (c != null) best = c;
            }
            if (best != null) return best;
        }
        for (String line : lines) {
            Copied c = part(line);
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

    /** Everything in it is an address, apart from names. */
    private static Copied address(String s) {
        if (s.length() < 8 || s.length() > 240) return null;
        Matcher l = LABEL.matcher(s);
        boolean told = l.lookingAt();
        String line = one(told ? s.substring(l.end()) : s), n = plain(LoginCode.asciiDigits(line));
        if (line.split("\\R").length > 1 || OTHER.matcher(n).find() || MORE.matcher(n).find()) return null;
        String words = TOWN.matcher(NEAR.matcher(n).replaceAll(" ")).replaceAll(" ");
        // A sentence has words that begin small.
        if (all(SMALL, words).stream().filter(w -> !USUAL.matcher(w).matches()).count() > 1) return null;
        return adds(n, told) ? new Copied(Kind.ADDRESS, line, line) : null;
    }

    private static boolean known(String line) {
        return KNOWN_PART.matcher(plain(LoginCode.asciiDigits(one(line))).replace(", ", " ")).matches();
    }

    /** Everything in it that matches. Java's own Matcher.results came with Android 14. */
    private static java.util.List<String> all(Pattern p, String s) {
        java.util.List<String> all = new java.util.ArrayList<>();
        for (Matcher m = p.matcher(s); m.find();) all.add(m.group());
        return all;
    }

    private static String one(String s) {
        return s.strip().replaceAll("\\s*,?\\s*\\R\\s*", ", ").replaceAll("\\s*,[\\s,]*", ", ").replaceAll("[ \\t\\u00a0]+", " ").replaceAll("[ ,।]+$", "");
    }

    /** Whether there is enough in it that only addresses have. */
    private static boolean adds(String n, boolean told) {
        boolean street = PLACE.matcher(n).find(), named = false, known = true;
        int areas = (int) Math.min(2, all(NEAR, n).stream().map(w -> w.toLowerCase(java.util.Locale.ROOT)).distinct().count()), town = TOWN.matcher(n).find() ? 1 : 0;
        String[] parts = n.split(", ?");
        for (int i = 0; i < parts.length; i++) {
            if (KNOWN_PART.matcher(parts[i].strip()).matches()) continue;
            known = false;
            named |= i > 0 && !PLACE.matcher(parts[i]).find() && NAME.matcher(parts[i].strip()).matches();
        }
        int sum = (told ? 2 : 0) + (street ? 2 : 0) + Math.min(2, all(INSIDE, n).size()) + areas + town + (POST.matcher(n).find() ? 1 : 0) + (named ? 1 : 0);
        return (areas + town > 0 || street && named) && sum >= (known ? 2 : 3);
    }

    /** An address inside a line: from its first sure part, as long as the parts belong to it. */
    private static Copied part(String line) {
        String n = plain(line);
        if (n.length() > 1000) return null;
        String digits = LoginCode.asciiDigits(n);
        Matcher from = PLACE.matcher(digits);
        int start = from.find() ? from.start() : -1;
        Matcher in = INSIDE.matcher(digits);
        if (in.find() && (start < 0 || in.start() < start)) start = in.start();
        if (start < 0) return null;
        int end = start, at = start;
        while (at < digits.length()) {
            int comma = digits.indexOf(',', at), stop = comma < 0 ? digits.length() : comma;
            String p = digits.substring(at, stop);
            Matcher whole = KNOWN_PART.matcher(p);
            int skip = p.length() - p.stripLeading().length();
            if (KNOWN_PART.matcher(p.strip()).matches()) end = stop;
            else {
                // The last part may have the rest of the sentence behind it.
                if (whole.region(skip, p.length()).lookingAt()) end = at + whole.end();
                break;
            }
            at = stop + 1;
        }
        String s = one(n.substring(start, end)).replaceAll("[ .#-]+$", "");
        return s.length() < 10 || !adds(LoginCode.asciiDigits(s), false) ? null : new Copied(Kind.ADDRESS, s, s);
    }
}
