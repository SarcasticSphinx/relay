package dev.relayapp;

/**
 * A drop that falls out of the camera, opens into a card, and flows back by itself, the same way as on the Mac (Drop.swift). This is where it is on its
 * way, all of it told by the seconds since it began to come or to go. Lengths are in pixels, from the top of the screen and from the camera's middle. No
 * Android classes, so it can be tested on the Mac.
 */
final class Drop {
    /** How long it takes to come and to rest, how long to go, and until when it can't turn back, in seconds. */
    static final float COMES = 1.1f, GOES = 0.5f, SETTLES = 0.7f;
    /** As it begins, as it falls, and how far the camera reaches after it, in dp. */
    private static final float LEAST = 5, SMALL = 15, HOLD = 30;

    interface Line {
        void from(float x, float y);

        void to(float x, float y);

        void close();
    }

    private final float dp;
    /** The camera, or for a phone without one in the middle, a place behind the edge of the screen. */
    float cameraY, cameraR;
    /** The open card: its upper edge, half its height and width, how round it is, and how far the finger has pulled it. */
    float top, high, half, corner, pulled;
    float time;
    boolean leaves;

    Drop(float dp) {
        this.dp = dp;
    }

    private float ease(double from, double until) {
        float u = (float) Math.max(0, Math.min(1, (time - from) / (until - from)));
        return u * u * (3 - 2 * u);
    }

    /** Up to 1 and back to 0. */
    private float bump(double from, double until) {
        return (float) Math.sin(Math.PI * Math.max(0, Math.min(1, (time - from) / (until - from))));
    }

    boolean still() {
        return !leaves && time >= COMES;
    }

    /** From 0 for a round drop to 1 when it is open; a little more in between, as it swings, but never as far as the edges of the screen. */
    private float open() {
        if (leaves) return 1 - ease(0.03, 0.22);
        double t = time - 0.36, a = 13, b = 14;
        if (t <= 0) return 0;
        float o = (float) (1 - Math.exp(-a * t) * (Math.cos(b * t) + a / b * Math.sin(b * t)));
        return o > 1 ? 1 + (o - 1) / 2 : o;
    }

    float words() {
        return leaves ? 1 - ease(0, 0.07) : ease(0.5, 0.68);
    }

    /** Half its height now. */
    float tall() {
        float least = LEAST * dp, small = SMALL * dp;
        if (!leaves) return least + (small - least) * ease(0, 0.22) + (high - small) * ease(0.34, 0.54);
        return high + (small - high) * ease(0.03, 0.22) + (least - small) * ease(0.36, GOES);
    }

    /** Half as wide as the straight part in its middle is now. */
    float side() {
        return Math.max(0, (half - corner) * open());
    }

    /** How strongly the camera still holds it. */
    private float held() {
        return HOLD * dp * (leaves ? ease(0.14, 0.28) * (1 - ease(0.38, GOES)) : ease(0, 0.12) * (1 - ease(0.3, 0.46)));
    }

    /** Where its middle is. Never pulled up past the camera, which it only ever moves up to. */
    float middle() {
        float rest = Math.max(cameraY, top + high + pulled);
        if (leaves) {
            double u = Math.max(0, Math.min(1, (time - 0.15) / 0.33));
            return (float) (rest + (cameraY - rest) * u * u);
        }
        return cameraY + (rest - cameraY) * ease(-0.06, 0.42) + dp * (3.5f * bump(0.38, 0.62) - 1.2f * bump(0.62, 0.84));
    }

    /** Longer while it falls, and flatter when it stops. */
    private float stretch() {
        return leaves ? 1 + 0.16f * bump(0.18, 0.44) : 1 + 0.16f * bump(0.2, 0.42) - 0.1f * bump(0.4, 0.56);
    }

    /** Its outline and that of the camera while that holds it. The two flow into each other where they are close. */
    void outline(Line to) {
        float tall = tall(), middle = middle(), stretch = stretch(), more = HOLD * dp / 4 + dp; // where the two meet, they are thicker by up to a quarter
        float high = Math.min(cameraY - cameraR, middle - tall * stretch) - more, low = Math.max(cameraY + cameraR, middle + tall * stretch) + more;
        Shape s = new Shape(Math.min(tall, corner), tall, side(), middle, stretch, held());
        int steps = 200;
        float one = (low - high) / steps;
        boolean in = false;
        float from = 0;
        for (int i = 1; i <= steps; i++) {
            float y = high + one * i;
            boolean now = s.far(0, y) < 0;
            if (now && !in) from = s.edge(y - one, y);
            if (!now && in) s.add(to, from, s.edge(y, y - one));
            in = now;
        }
    }

    private final class Shape {
        final float round, straight, side, middle, stretch, narrow, held;

        Shape(float round, float tall, float side, float middle, float stretch, float held) {
            this.round = round;
            this.side = side;
            this.middle = middle;
            this.stretch = stretch;
            this.held = held;
            straight = tall - round;
            narrow = (float) Math.sqrt(stretch);
        }

        /** How far a point is outside; less than 0 inside. */
        float far(float x, float y) {
            float across = Math.max(0, x * narrow - side), down = Math.max(0, Math.abs(y - middle) / stretch - straight), drop = (float) Math.sqrt(across * across + down * down) - round;
            if (held < 0.01f * dp) return drop;
            float camera = (float) Math.sqrt(x * x + (y - cameraY) * (y - cameraY)) - cameraR, near = Math.max(0, held - Math.abs(camera - drop)) / held;
            return Math.min(camera, drop) - near * near * held / 4;
        }

        /** Where it begins, between a height without and one with it. */
        float edge(float without, float with) {
            for (int i = 0; i < 12; i++) {
                float m = (without + with) / 2;
                if (far(0, m) < 0) with = m;
                else without = m;
            }
            return with;
        }

        /** Half its width at this height. */
        float wide(float y) {
            float in = 0, out = side / narrow + round + cameraR + held;
            for (int i = 0; i < 16; i++) {
                float m = (in + out) / 2;
                if (far(m, y) < 0) in = m;
                else out = m;
            }
            return in;
        }

        /** Closer together at both ends, where it is the roundest. */
        void add(Line to, float from, float until) {
            int n = 90;
            float[] x = new float[n + 1], y = new float[n + 1];
            for (int i = 0; i <= n; i++) {
                y[i] = (from + until) / 2 - (until - from) / 2 * (float) Math.cos(Math.PI * i / n);
                x[i] = wide(y[i]);
            }
            to.from(x[0], y[0]);
            for (int i = 1; i <= n; i++) to.to(x[i], y[i]);
            for (int i = n; i >= 0; i--) to.to(-x[i], y[i]);
            to.close();
        }
    }
}
