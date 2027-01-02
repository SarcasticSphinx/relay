package dev.relayapp;

import android.graphics.Path;

/** A ring that the voice makes thicker from below, for the one under the keys and the one around the camera. Everything is in dp. */
final class Swell {
    private static final int SIDES = 120;
    /** How loud it was over the last moments, the newest last. */
    private final float[] was = new float[24];
    private final Path path = new Path();
    private long last;

    /** Goes on to `loud` for this frame, and returns the seconds since the one before. */
    float step(float loud, long now) {
        float dt = last == 0 || now - last > 100 ? 0.016f : (now - last) / 1000f, newest = was[was.length - 1];
        last = now;
        // Every sixtieth of a second one step, however often the screen is drawn.
        for (int i = 0, steps = Math.max(1, Math.round(dt * 60)); i < steps; i++) {
            System.arraycopy(was, 1, was, 0, was.length - 1);
            newest += (loud - newest) * (loud > newest ? 0.34f : 0.17f);
            was[was.length - 1] = newest = newest < 0.004f ? 0 : newest;
        }
        return dt;
    }

    /** The most of it that can still be seen. */
    float most() {
        float most = 0;
        for (float w : was) most = Math.max(most, w);
        return most;
    }

    /** Between two moments as well, or the edge would have steps. */
    private float at(float i) {
        int before = (int) i;
        float part = i - before;
        return was[before] * (1 - part) + was[Math.min(before + 1, was.length - 1)] * part;
    }

    /** Around the middle: `half` is half of its width at rest, and `high` how much a loud voice adds at the bottom. */
    Path ring(float radius, float half, float high) {
        path.rewind();
        path.setFillType(Path.FillType.EVEN_ODD);
        for (int i = 0; i < SIDES; i++) { // from below up both sides
            double turn = Math.PI * 2 * i / SIDES;
            float up = (1 - (float) Math.cos(turn)) / 2, r = radius + half + high * at((1 - up) * (was.length - 1)) * (1 - 0.8f * up);
            if (i == 0) path.moveTo(0, r);
            else path.lineTo((float) (r * Math.sin(turn)), (float) (r * Math.cos(turn)));
        }
        path.close();
        path.addCircle(0, 0, radius - half, Path.Direction.CW);
        return path;
    }
}
