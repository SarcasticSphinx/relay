package dev.clipbridge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How long every timer is in all. Clock only says how much is left, and takes even that away while it is on the screen
 * itself, so this remembers the timers, also after a restart. Times are in milliseconds, and `now` is the time of day.
 */
final class Lengths {
    private static final long MINUTE = 60_000, CLOSE = 250;
    private static final Pattern NAME = Pattern.compile("(?:(\\d+)\\s?h)?\\s*(?:(\\d+)\\s?m)?\\s*(?:(\\d+)\\s?s)?\\s+Timer");

    /** One timer when it was last seen: `total` is its length now, `base` without the minutes that were added. */
    private record Seen(String name, long total, long base, long left, long at, boolean paused) {
        long leftAt(long now) {
            return paused ? left : Math.max(0, left - (now - at));
        }
    }

    private final List<Seen> all = new ArrayList<>();

    /** The length of the timer with this name, of which this much is left. */
    long of(String name, long left, boolean paused, long now) {
        Seen s = null;
        for (Seen i : all) // several can have the same name
            if (i.name.equals(name) && (s == null || Math.abs(left - i.leftAt(now)) < Math.abs(left - s.leftAt(now)))) s = i;
        long named = named(name), base = s != null ? s.base : named > 0 ? named : up(left, 30_000), total;
        if (s == null) total = more(base, left);
        else {
            long expected = s.leftAt(now), added = left - expected, minutes = Math.round(added / (double) MINUTE);
            boolean exact = Math.abs(added - minutes * MINUTE) <= CLOSE, ended = expected == 0 && left > CLOSE;
            if (Math.abs(added) <= CLOSE) total = s.total;
            else if (Math.abs(left - base) <= CLOSE) total = base; // started again
            else if (exact && minutes > 0 && (!ended || minutes == 1)) total = s.total + minutes * MINUTE;
            else if (!ended && left <= s.left + CLOSE) total = s.total; // it was paused for a while
            else total = more(base, left);
            all.remove(s);
        }
        all.add(0, new Seen(name, total, base, left, now, paused));
        if (all.size() > 12) all.remove(12);
        return total;
    }

    /** Clock adds whole minutes. */
    private static long more(long base, long left) {
        return left <= base + CLOSE ? base : base + up(left - base - CLOSE, MINUTE);
    }

    private static long up(long n, long step) {
        return (n + step - 1) / step * step;
    }

    /** From “15m Timer”, as Clock calls one without a name of its own; 0 if it says nothing. */
    static long named(String name) {
        Matcher m = NAME.matcher(name);
        if (!m.matches()) return 0;
        long n = 0;
        for (int i = 1; i <= 3; i++) n = n * 60 + (m.group(i) == null ? 0 : Long.parseLong(m.group(i)));
        return n * 1000;
    }

    /** To keep it, one timer on each line. */
    String write() {
        StringBuilder b = new StringBuilder();
        for (Seen s : all)
            b.append(s.total).append(' ').append(s.base).append(' ').append(s.left).append(' ').append(s.at).append(' ').append(s.paused)
                    .append(' ').append(s.name.replace('\n', ' ')).append('\n');
        return b.toString();
    }

    static Lengths read(String text) {
        Lengths l = new Lengths();
        for (String line : text.split("\n")) {
            String[] p = line.split(" ", 6);
            if (p.length < 6) continue;
            try {
                l.all.add(new Seen(p[5], Long.parseLong(p[0]), Long.parseLong(p[1]), Long.parseLong(p[2]), Long.parseLong(p[3]), Boolean.parseBoolean(p[4])));
            } catch (NumberFormatException e) {
                // Not from here; the timer is measured again.
            }
        }
        return l;
    }
}
