package dev.relayapp;

import java.util.Arrays;

/** From the sound to how far the ring moves. It gets used to the room and the voice, because every microphone and everyone speaks at another loudness. */
final class Loudness {
    /** How often a second it wants to know. */
    static final int RATE = 40;
    /** In decibels: what a room may do by itself, and how much louder than the room a voice is at least. */
    private static final float STILL = 8, VOICE = 20;
    /** The last seconds; the quietest moment in them is the room. */
    private final float[] was = new float[RATE * 5 / 2];
    private int at;
    private float even, top;

    Loudness() {
        // Until it knows the room, a quiet one.
        Arrays.fill(was, 34);
        even = 34;
    }

    /** From 0 for the room to 1 for the loudest of the last moments. */
    float of(short[] s, int from, int count) {
        double sum = 0;
        for (int i = from; i < from + count; i++) sum += (double) s[i] * s[i];
        float now = (float) (20 * Math.log10(Math.sqrt(sum / Math.max(1, count)) + 1)), room = Float.MAX_VALUE;
        was[at = (at + 1) % was.length] = even += (now - even) * 0.4f;
        for (float w : was) room = Math.min(room, w);
        top = Math.max(Math.max(now, room + VOICE), top - 4f / RATE);
        // Not only the very loudest moment moves it all the way.
        return Math.max(0, Math.min(1, (now - room - STILL) / (top - 4 - room - STILL)));
    }
}
