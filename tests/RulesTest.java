package dev.relayapp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Writes down what the phone's rules make of each line, for rules.swift to do the same: the Mac has them in Swift. */
public class RulesTest {
    static byte[] list(String folder, String name) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(Path.of(folder, name + ".bin")))) { return in.readAllBytes(); }
    }

    /** A voice that is made up: the same words always fit as well, and some can't be told. */
    static double fit(Learned.Said from, Learned.Said until, List<String> words) {
        int h = mix(from.text() + until.text() + String.join("\n", words));
        return h % 13 == 0 ? Double.NaN : -(h % 120) / 10.0;
    }

    static int mix(String s) {
        int h = 7;
        for (char c : s.toCharArray()) h = (h * 31 + c) % 10007;
        return h;
    }

    public static void main(String[] a) throws Exception {
        Set<String> everyday = new HashSet<>(List.of(new String(list(a[0], "everyday"), StandardCharsets.UTF_8).split("\n")));
        Roman r = new Roman(list(a[0], "roman"), list(a[0], "letters"), list(a[0], "english"));
        Details d = new Details();
        d.all.put("address", "House 7");
        d.all.put("bank account", "12 34");
        d.all.put("email", "sam@example.com");
        d.all.put("name", "Samira Rahmatullah");
        d.all.put("phone", "0123");
        Learned l = new Learned(everyday);
        l.names.own.addAll(d.names());
        Words english = new Words(list(a[0], "words"));
        Marks m = new Marks();
        Ends ends = new Ends();
        PrintStream out = new PrintStream(new BufferedOutputStream(System.out), false, StandardCharsets.UTF_8);
        int n = 0;
        String last = "";
        for (String s : Files.readAllLines(Path.of(a[1]))) {
            r.sign = n % 3 == 0 ? "ch" : n % 3 == 1 ? "s" : "c";
            r.spoken = n % 5 != 0;
            r.brief = n % 7 == 0;
            if (n % 50 == 0) { m = new Marks(); ends = new Ends(); }
            String clean = Slips.clean(s), marked = d.mark(clean), next = m.next(marked), mine;
            if (next.isEmpty()) ends.nothing();
            String behind = new String[] {null, "", "।", ",", ".", "?"}[(n + s.length()) % 6];
            // Some were said a while after the last one.
            if (n % 7 == 3) {
                ends.later(ends.mark(), n % 4 == 0 ? "?" : ends.mark(), behind);
                next = ends.first(next);
            } else ends.know(behind);
            boolean on = ends.on();
            String before = ends.mark() + (on ? "+" : ""), body = next.isEmpty() ? "" : ends.next(next), proper = Proper.text(body), latin = r.text(proper, on), text = n % 2 == 0 ? proper : latin;
            // Half of them by how they sound.
            l.english = english;
            l.roman = n % 2 == 0 ? null : r;
            if (n % 4 < 2) mine = l.apply(text);
            else {
                List<Learned.Said> words = new ArrayList<>();
                for (String w : s.split(" ")) words.add(new Learned.Said(w, words.size(), words.size() + 1, n % 5 == 0));
                l.said.addAll(l.hear(words, RulesTest::fit));
                mine = l.write(text);
            }
            // Some lines are put right in a way that depends only on them.
            String[] w = mine.split(" "), t = text.split(" ");
            if (t.length == w.length) for (int i = 0; i < w.length; i++) if ((i + n) % 2 == 0) w[i] = t[i];
            for (int i = 0; i < w.length; i++) if (w[i].length() > 4 && (w[i].length() + i + n) % 9 == 0) w[i] = w[i].substring(0, 3) + (n % 4 == 0 ? "" : "a") + w[i].substring(4);
            String field = String.join(" ", w) + (n % 11 == 0 ? " and Karima" : "");
            List<String> now = List.of();
            if (n % 3 == 0) {
                List<Learned.Change> all = l.changes(mine, field);
                if (n % 4 > 1) l.judge(all, RulesTest::fit);
                now = l.learn(all);
            }
            int kept = 0;
            if (n % 20 == 0) for (Map.Entry<String, Learned.Right> e : l.words.entrySet()) kept += mix(e.getKey() + "\t" + e.getValue());
            l.look(mine, field);
            String there = Ends.between(mine + new String[] {"", ".", " ", "। ", "?", "\n", "s"}[n % 7], mine.substring(mine.lastIndexOf(' ') + 1));
            out.println(String.join("\t", clean, next, before, ends.mark(), proper, latin, mine, d.fill(mine), "" + there, String.join(",", now), String.join(",", l.once), "" + l.words.size(), "" + l.names.all.size(), "" + kept, "" + r.english(s)).replace("\n", "\\n"));
            if (++n % 400 == 0) { l = new Learned(everyday); l.names.own.addAll(d.names()); }
        }
        out.flush();
    }
}
