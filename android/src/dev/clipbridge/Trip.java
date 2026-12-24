package dev.clipbridge;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads what Maps and the delivery and ride apps write in their notifications. Knows nothing of Android, so that it can be tested. */
final class Trip {
    private static final String NUMBER = "(\\d+(?:[.,]\\d+)?)";
    private static final Pattern DISTANCE = Pattern.compile("(?<![\\d.,:])" + NUMBER + "[\\s\\u00a0\\u202f]*(km|mi|ft|yd|m)(?![\\p{L}\\d])", Pattern.CASE_INSENSITIVE);
    private static final Pattern MINUTES = Pattern.compile("(?:(\\d+)[\\s\\u00a0\\u202f]*(?:h|hr|hrs|hour|hours)[\\s\\u00a0\\u202f]*)?(\\d+)(?:[\\s\\u00a0\\u202f]*[-\\u2013][\\s\\u00a0\\u202f]*(\\d+))?[\\s\\u00a0\\u202f]*(?:min|mins|minute|minutes)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)\\d{1,2}:\\d{2}(?:[\\s\\u00a0\\u202f]*[AaPp]\\.?[Mm]\\.?)?(?!\\d)");

    private Trip() {}

    /** The first distance in the text as it is written there, or null. */
    static String distance(String s) {
        Matcher m = s == null ? null : DISTANCE.matcher(s);
        return m != null && m.find() ? m.group(1) + " " + m.group(2) : null;
    }

    /** That distance in metres, or -1. */
    static float metres(String s) {
        Matcher m = s == null ? null : DISTANCE.matcher(s);
        if (m == null || !m.find()) return -1;
        float n = Float.parseFloat(m.group(1).replace(',', '.'));
        return switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "km" -> n * 1000;
            case "mi" -> n * 1609.3f;
            case "ft" -> n * 0.3048f;
            case "yd" -> n * 0.9144f;
            default -> n;
        };
    }

    /** The time that is left, for example “12 min” or “1 h 5 min”, or null. */
    static String minutes(String s) {
        Matcher m = s == null ? null : MINUTES.matcher(s);
        if (m == null || !m.find()) return null;
        return (m.group(1) == null ? "" : m.group(1) + " h ") + m.group(2) + (m.group(3) == null ? "" : "\u2013" + m.group(3)) + " min";
    }

    /** The first time of day, or null. */
    static String clock(String s) {
        Matcher m = s == null ? null : CLOCK.matcher(s);
        return m != null && m.find() ? m.group() : null;
    }

    /** How a direction reads best on two lines: what to do, and the street. The street is null where it is not told apart. */
    static String[] direction(String s) {
        int dot = s.indexOf(" \u00b7 ");
        if (dot >= 0 && metres(s.substring(0, dot)) >= 0) s = s.substring(dot + 3);
        for (String word : new String[] {" onto ", " to stay on ", " to continue on "}) {
            int at = s.indexOf(word);
            if (at > 0 && at + word.length() < s.length()) return new String[] {s.substring(0, at), s.substring(at + word.length())};
        }
        return new String[] {s, null};
    }

    /** From 60 as “60 m” to 5320 as “5.3 km”. */
    static String length(float metres) {
        return metres < 950 ? Math.round(metres / 10) * 10 + " m" : String.format(Locale.ROOT, metres < 9950 ? "%.1f km" : "%.0f km", metres / 1000);
    }

    /** Minutes from `now`, in minutes since midnight, to a time as `clock` finds it; or -1. */
    static int until(String clock, int now) {
        Matcher m = clock == null ? null : Pattern.compile("(\\d{1,2}):(\\d{2})\\W*([AaPp])?.*").matcher(clock);
        if (m == null || !m.matches()) return -1;
        int hour = Integer.parseInt(m.group(1));
        if (m.group(3) != null) hour = hour % 12 + (m.group(3).equalsIgnoreCase("p") ? 12 : 0);
        return Math.floorMod(hour * 60 + Integer.parseInt(m.group(2)) - now, 24 * 60);
    }

    /** “12 min” or “1 h 5 min”. */
    static String time(int minutes) {
        return minutes < 60 ? minutes + " min" : minutes / 60 + " h" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " min");
    }
}
