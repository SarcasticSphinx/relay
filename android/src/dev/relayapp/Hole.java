package dev.relayapp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the front camera is, in pixels: its middle and its radius. `below` is true where there is no single camera to go
 * around, but a wide notch, and the ring has to go under it.
 *
 * Android says which part of the screen is missing. On many phones that is the camera itself. On about as many it is a box
 * from the top edge down to somewhere below the camera, whose middle is too high. Then there is a list of phones; many others
 * know the camera better in another place, though with room around it; and if neither helps, the camera is where it would
 * touch the end of the box. Neither the list nor the place is believed if the camera would not fit into the box.
 */
record Hole(float x, float y, float r, boolean below) {
    /** Where the ring goes without a camera to go around, how large the camera of most phones is, and the smallest and largest that can be. */
    private static final float ALONE = 26, USUAL = 12.4f, LEAST = 7, MOST = 17;

    /**
     * `missing` has the outlines of what is missing at the top, as x and y in turn. `width` is the width of the screen now,
     * and `real` what it has at its full resolution, which `guarded` and the list are about.
     */
    static Hole find(List<float[]> missing, float width, float real, float dp, String guarded, String... names) {
        float[] round = null, box = null;
        for (float[] o : missing) {
            float[] b = bounds(o);
            if (b[2] - b[0] < 2 * dp || b[3] - b[1] < 2 * dp) continue;
            if (round(b)) {
                if (round == null || b[2] - b[0] > round[2] - round[0]) round = b;
            } else if (box == null || area(b) > area(box)) box = b;
        }
        if (round != null) return new Hole((round[0] + round[2]) / 2, (round[1] + round[3]) / 2, size((round[2] - round[0]) / 2, dp), false);
        if (box == null) return alone(width, dp);

        float w = box[2] - box[0], h = box[3] - box[1], edge = 1.5f * dp;
        boolean corner = box[0] <= edge || box[2] >= width - edge, left = box[0] <= edge;
        if (box[1] > edge && w > 1.3f * h) return alone(width, dp); // two cameras beside each other
        if (corner && (w > 1.75f * h || h > 72 * dp)) return alone(width, dp); // also two of them
        if (!corner && w > Math.max(1.15f * h, 88 * dp)) return new Hole(width / 2, box[3] + (USUAL + 3) * dp, USUAL * dp, true);

        for (float[] c : new float[][] {Cameras.of(names), circle(guarded)}) {
            if (c == null) continue;
            // The list has thousandths of the width.
            float s = c.length == 4 ? width / 1000 : width / real, x = c[0] * s, y = c[1] * s, r = Math.min(c[2] * s, Math.min(w, h) / 2);
            float down = y + (c.length == 4 ? r : w / 2); // the other place has some room around the camera
            boolean fits = corner ? x > box[0] + LEAST * dp && x < box[2] - LEAST * dp && y > LEAST * dp && y < box[3] - LEAST * dp
                    : Math.abs(x - (box[0] + box[2]) / 2) < 3 * dp && down <= box[3] + dp && down > box[3] - 7 * dp;
            if (fits) return new Hole(x, y, size(r, dp), false);
        }
        float r = size(corner ? Math.min(USUAL * dp, Math.min(w, h) / 2) : Math.min(w, h) / 2, dp);
        float x = !corner ? (box[0] + box[2]) / 2 : left ? box[2] - r : box[0] + r;
        return new Hole(x, box[3] - r, r, false);
    }

    /** For a phone that has its camera under the screen, or two of them. */
    static Hole alone(float width, float dp) {
        return new Hole(width / 2, ALONE * dp, 14 * dp, false);
    }

    /** Moved and resized by hand, in dp. */
    Hole by(float right, float down, float larger, float dp) {
        return new Hole(x + right * dp, y + down * dp, size(r + larger * dp, dp), below);
    }

    private static float size(float r, float dp) {
        return Math.max(LEAST * dp, Math.min(MOST * dp, r));
    }

    /** As high as it is wide, and not at the edge. */
    private static boolean round(float[] b) {
        float w = b[2] - b[0], h = b[3] - b[1];
        return b[1] > 0.02f * h && Math.abs(w - h) <= 0.15f * Math.max(w, h);
    }

    private static float area(float[] b) {
        return (b[2] - b[0]) * (b[3] - b[1]);
    }

    private static float[] bounds(float[] o) {
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i + 1 < o.length; i += 2) {
            b[0] = Math.min(b[0], o[i]);
            b[1] = Math.min(b[1], o[i + 1]);
            b[2] = Math.max(b[2], o[i]);
            b[3] = Math.max(b[3], o[i + 1]);
        }
        return b;
    }

    /** The middle and radius of a camera that is written down as a path, or null if that is no circle. */
    private static float[] circle(String path) {
        float[] best = null;
        for (float[] o : outlines(path)) {
            float[] b = bounds(o);
            if (b[2] > b[0] && round(b) && (best == null || area(b) > area(best))) best = b;
        }
        return best == null ? null : new float[] {(best[0] + best[2]) / 2, (best[1] + best[3]) / 2, (best[2] - best[0]) / 2};
    }

    private static final Pattern STEP = Pattern.compile("([MmLlHhVvCcSsQqTtAaZz])([^MmLlHhVvCcSsQqTtAaZz]*)"), NUMBER = Pattern.compile("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?");

    /** The outlines of a path as Android writes them, as points close to each other. */
    static List<float[]> outlines(String path) {
        List<float[]> all = new ArrayList<>();
        if (path == null) return all;
        List<Float> now = new ArrayList<>();
        double x = 0, y = 0, startX = 0, startY = 0;
        Matcher m = STEP.matcher(path.replaceAll("@\\w+", " "));
        while (m.find()) {
            char step = m.group(1).toUpperCase(Locale.ROOT).charAt(0);
            boolean from = Character.isLowerCase(m.group(1).charAt(0));
            if (step == 'Z') {
                x = startX;
                y = startY;
                continue;
            }
            List<Double> n = new ArrayList<>();
            Matcher number = NUMBER.matcher(m.group(2));
            while (number.find()) n.add(Double.parseDouble(number.group()));
            int each = step == 'A' ? 7 : step == 'C' ? 6 : step == 'S' || step == 'Q' ? 4 : step == 'H' || step == 'V' ? 1 : 2;
            for (int i = 0; i + each <= n.size(); i += each) {
                double toX = step == 'V' ? x : (from ? x : 0) + n.get(step == 'H' ? i : i + each - 2 + (each == 1 ? 1 : 0));
                double toY = step == 'H' ? y : (from ? y : 0) + n.get(i + each - 1);
                if (step == 'M' && i == 0) {
                    if (now.size() > 4) all.add(array(now));
                    now.clear();
                    startX = toX;
                    startY = toY;
                } else if (step == 'A') arc(now, x, y, Math.abs(n.get(i)), Math.abs(n.get(i + 1)), n.get(i + 3) != 0, n.get(i + 4) != 0, toX, toY);
                else if (step == 'C' || step == 'S' || step == 'Q') // near enough for bounds
                    for (int k = i; k < i + each - 2; k += 2) add(now, (x + toX) / 2 * 0.25 + 0.75 * ((from ? x : 0) + n.get(k)), (y + toY) / 2 * 0.25 + 0.75 * ((from ? y : 0) + n.get(k + 1)));
                add(now, toX, toY);
                x = toX;
                y = toY;
            }
        }
        if (now.size() > 4) all.add(array(now));
        return all;
    }

    /** None of the paths here has a turned ellipse. */
    private static void arc(List<Float> to, double x1, double y1, double rx, double ry, boolean large, boolean clockwise, double x2, double y2) {
        if (rx == 0 || ry == 0 || x1 == x2 && y1 == y2) return;
        double a = (x1 - x2) / 2 / rx, b = (y1 - y2) / 2 / ry, far = a * a + b * b;
        if (far > 1) {
            rx *= Math.sqrt(far);
            ry *= Math.sqrt(far);
            a /= Math.sqrt(far);
            b /= Math.sqrt(far);
            far = 1;
        }
        double k = Math.sqrt(1 / far - 1) * (large == clockwise ? -1 : 1), u = k * b, v = -k * a;
        double from = Math.atan2(b - v, a - u), turn = Math.atan2(-b - v, -a - u) - from, cx = (x1 + x2) / 2 + u * rx, cy = (y1 + y2) / 2 + v * ry;
        if (clockwise && turn < 0) turn += 2 * Math.PI;
        if (!clockwise && turn > 0) turn -= 2 * Math.PI;
        for (int i = 1; i < 48; i++) add(to, cx + rx * Math.cos(from + turn * i / 48), cy + ry * Math.sin(from + turn * i / 48));
    }

    private static void add(List<Float> to, double x, double y) {
        to.add((float) x);
        to.add((float) y);
    }

    private static float[] array(List<Float> l) {
        float[] a = new float[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }
}
