package dev.relayapp;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** The English words there are. What was heard and is none of them was misheard, so nobody meant it. */
final class Words {
    /** In alphabetical order, one on each line. The common ones are there once more, with a star before them. */
    private final byte[] list;

    Words(byte[] list) {
        this.list = list;
    }

    /** Whether people use it a lot, so that its capital letter says little: Copied, but not Keyless. */
    boolean often(String word) {
        return has("*" + word);
    }

    boolean has(String word) {
        byte[] w = word.getBytes(StandardCharsets.UTF_8);
        for (int low = 0, high = list.length; low < high; ) {
            int from = (low + high) >>> 1, to = from;
            while (from > low && list[from - 1] != '\n') from--;
            while (to < high && list[to] != '\n') to++;
            int c = Arrays.compareUnsigned(list, from, to, w, 0, w.length);
            if (c == 0) return true;
            if (c < 0) low = to + 1;
            else high = from;
        }
        return false;
    }
}
