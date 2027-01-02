package dev.relayapp;

import java.util.Arrays;

/**
 * Leaves out voices that are much quieter than the user's: other people, a television. In their place comes the noise of the room, as the models hear worse
 * next to dead silence. Sound near the user's voice stays as it is. Someone who whispers all the time is heard as well, as only the difference within one
 * dictation counts. The Mac has the same, KeylessNear.swift.
 */
final class KeylessNear {
    /**
     * How much quieter than the user, in decibels, still counts as the user: before the first word, and then. People get quieter while they think and at
     * the end of a sentence, but hardly when they begin.
     */
    private static final float FIRST = 11, DEPTH = 15;
    /** 20 ms. */
    private static final int STEP = 320;
    /** So many steps before and after something loud stay, as words begin and end softly. */
    private static final int AROUND = 15;
    /** And so many as long as the voice doesn't stop, which it does when it is that much quieter than the user for more than a few steps. */
    private static final int REACH = 25, BREAK = 5;
    private static final float SOFT = 30;
    /** As long as nothing as loud as the user usually is was heard, it waits for so many steps to see whether it comes. */
    private static final int PATIENCE = 200;
    /** So many more steps tell how loud the user is today, and so what was before the first word. */
    private static final int SETTLE = 25;
    /** How many of the last steps count for how loud the user is. */
    private static final int LAST = 250;
    /** How loud the Bangla pack knows voices best, and how much louder than it was it hears the user's voice at most. */
    private static final float LOUD = -10, MOST = 45;

    private final float usual;
    private final boolean only;
    private final float[] recent = new float[LAST], energy = new float[5];
    private short[] waiting = new short[STEP * (PATIENCE + 50)];
    private float[] levels = new float[PATIENCE + 50];
    private int samples, steps, seen, kept, came = -1;
    /** How many steps ago something was loud, for how many it has been still, and whether the voice has stopped since. */
    private int since = LAST, still;
    private boolean known, began, stopped;
    /** How loud the user is, and the room. */
    private float near, room;
    /** The loudest of what was given last. */
    private float loudest;
    private int noise = 1;

    /** `usual` is what near() was after the last dictation, or NaN. `only` the user is heard, or all voices. */
    KeylessNear(float usual, boolean only) {
        this.usual = usual;
        this.only = only;
        known = Float.isNaN(usual);
        near = known ? -120 : usual;
    }

    /** How loud the user is, in decibels. */
    float near() {
        return near;
    }

    /** How many times louder the Bangla pack should hear what was given last. The first time ever nobody knows yet how loud the user will be. */
    float louder() {
        return Float.isNaN(usual) ? 1 : (float) Math.pow(10, Math.max(0, Math.min(MOST, LOUD - Math.max(near, loudest))) / 20);
    }

    /** What is decided by now, which may be nothing yet. */
    short[] hear(short[] s) {
        loudest = -120;
        if (samples + s.length > waiting.length) waiting = Arrays.copyOf(waiting, 2 * (samples + s.length));
        System.arraycopy(s, 0, waiting, samples, s.length);
        samples += s.length;
        short[] out = new short[0];
        while (samples >= (steps + 1) * STEP) {
            measure();
            out = give(out, false);
        }
        return out;
    }

    short[] finish() {
        loudest = -120;
        short[] out = give(new short[0], true);
        int had = out.length;
        out = Arrays.copyOf(out, had + samples);
        System.arraycopy(waiting, 0, out, had, samples);
        samples = 0;
        return out;
    }

    private void measure() {
        float sum = 0;
        for (int i = steps * STEP; i < (steps + 1) * STEP; i++) sum += waiting[i] / 32768f * (waiting[i] / 32768f);
        // Over a tenth of a second, so that a click or a single loud sound of someone else doesn't count.
        energy[seen % energy.length] = sum / STEP;
        float all = 0;
        for (float e : energy) all += e;
        float level = (float) (10 * Math.log10(all / Math.min(seen + 1, energy.length) + 1e-12));
        if (steps == levels.length) levels = Arrays.copyOf(levels, 2 * steps);
        levels[steps++] = level;
        seen++;
        if (kept > 0 || level > -100) recent[kept++ % LAST] = level; // before that, the microphone isn't on
        int n = Math.min(kept, LAST);
        float[] sorted = Arrays.copyOf(recent, n);
        Arrays.sort(sorted);
        // A bang is short: it takes a tenth of a second and more to count as a voice.
        float loud = n == 0 ? -120 : sorted[n - 1 - Math.min(n - 1, Math.max(6, n / 20))];
        room = n > 1 ? Math.min(sorted[n / 20], room + 0.01f) : loud;
        if (!known && came < 0 && loud > usual - FIRST) came = seen;
        if (known) near = Math.max(loud, near - 0.01f);
        else if (came >= 0 && seen >= came + SETTLE) {
            known = true;
            near = Math.max(loud, usual - 6);
        } else if (seen >= PATIENCE) {
            known = true;
            near = loud;
        }
    }

    private short[] give(short[] before, boolean all) {
        if (!known) {
            if (!all) return before;
            known = true;
            near = -120;
            for (int i = 0; i < Math.min(kept, LAST); i++) near = Math.max(near, recent[i]);
        }
        short[] out = Arrays.copyOf(before, before.length + steps * STEP);
        int n = 0;
        for (; n < steps; n++) {
            began |= levels[n] > near - FIRST;
            float least = near - (began ? DEPTH : FIRST);
            boolean loud = levels[n] > least, soft = levels[n] > near - SOFT, keep = loud || since < AROUND || since < REACH && !stopped && (soft || still < BREAK);
            if (!keep) {
                // It may be how something loud begins.
                int k = n, quiet = 0, last = n + REACH;
                for (; k < steps && k <= last && levels[k] <= least; k++) {
                    quiet = levels[k] > near - SOFT ? 0 : quiet + 1;
                    if (quiet > BREAK) last = n + AROUND;
                }
                if (k == steps && k <= last && !all) break; // that can't be told yet
                keep = k < steps && k <= last;
            }
            since = loud ? 0 : since + 1;
            still = loud || soft ? 0 : still + 1;
            stopped = !loud && (stopped || still > BREAK);
            loudest = Math.max(loudest, levels[n]);
            if (keep || !only) System.arraycopy(waiting, n * STEP, out, before.length + n * STEP, STEP);
            else still(out, before.length + n * STEP);
        }
        steps -= n;
        samples -= n * STEP;
        System.arraycopy(levels, n, levels, 0, steps);
        System.arraycopy(waiting, n * STEP, waiting, 0, samples);
        return Arrays.copyOf(out, before.length + n * STEP);
    }

    /** A step of nothing but the room. */
    private void still(short[] out, int at) {
        double loud = Math.pow(10, room / 20) * Math.sqrt(3);
        for (int i = at; i < at + STEP; i++) {
            noise = noise * 1103515245 + 12345;
            out[i] = (short) Math.round(loud * noise / 65536);
        }
    }
}
