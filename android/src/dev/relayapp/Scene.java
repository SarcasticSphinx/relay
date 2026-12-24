package dev.relayapp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Draws one picture of the guide from guide/scenes.txt, in the phone's own colours. */
final class Scene extends View {
    private static final float WIDTH = 320, HEIGHT = 180;
    private static Map<String, List<String[]>> scenes;

    private final Ui ui;
    private final List<String[]> scene;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.LINEAR_TEXT_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    Scene(Context c, Ui ui, String name) {
        super(c);
        this.ui = ui;
        if (scenes == null) scenes = load(c);
        scene = scenes.get(name);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); // the step's words say the same
    }

    /** The phone's steps: app, picture, title, text. */
    static List<String[]> steps(Context c) {
        List<String[]> steps = new ArrayList<>();
        for (String line : read(c, "steps.txt")) if (line.startsWith("phone|")) steps.add(line.split("\\|"));
        return steps;
    }

    private static Map<String, List<String[]>> load(Context c) {
        Map<String, List<String[]>> all = new HashMap<>();
        List<String[]> current = null;
        for (String line : read(c, "scenes.txt")) {
            String[] w = line.trim().split(" ");
            if (w[0].isEmpty() || w[0].equals("#")) continue;
            if (w[0].equals("def") || w[0].equals("scene")) all.put(w[1], current = new ArrayList<>());
            else current.add(w);
        }
        return all;
    }

    private static String[] read(Context c, String file) {
        try (var in = c.getAssets().open(file)) {
            var all = new java.io.ByteArrayOutputStream();
            android.os.FileUtils.copy(in, all);
            return new String(all.toByteArray(), StandardCharsets.UTF_8).split("\n");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w, Math.round(w * HEIGHT / WIDTH));
    }

    @Override protected void onDraw(Canvas c) {
        c.clipRect(0, 0, getWidth(), getHeight());
        c.scale(getWidth() / WIDTH, getWidth() / WIDTH);
        draw(c, scene);
    }

    private void draw(Canvas c, List<String[]> shapes) {
        for (String[] w : shapes) {
            paint.setStyle(Paint.Style.FILL);
            switch (w[0]) {
                case "rect" -> {
                    paint.setColor(color(w[6]));
                    c.drawRoundRect(f(w[1]), f(w[2]), f(w[1]) + f(w[3]), f(w[2]) + f(w[4]), f(w[5]), f(w[5]), paint);
                }
                case "ring" -> {
                    stroke(w[6], w[7]);
                    c.drawRoundRect(f(w[1]), f(w[2]), f(w[1]) + f(w[3]), f(w[2]) + f(w[4]), f(w[5]), f(w[5]), paint);
                }
                case "dot" -> {
                    paint.setColor(color(w[4]));
                    c.drawCircle(f(w[1]), f(w[2]), f(w[3]), paint);
                }
                case "line" -> {
                    stroke(w[1], w[2]);
                    Path p = new Path();
                    p.moveTo(f(w[3]), f(w[4]));
                    for (int i = 5; i < w.length; i += 2) p.lineTo(f(w[i]), f(w[i + 1]));
                    c.drawPath(p, paint);
                }
                case "text", "left" -> {
                    paint.setColor(color(w[4]));
                    paint.setTextSize(f(w[3]));
                    paint.setTypeface(Typeface.create("variable-title-medium", Typeface.NORMAL));
                    paint.setTextAlign(w[0].equals("text") ? Paint.Align.CENTER : Paint.Align.LEFT);
                    c.drawText(String.join(" ", java.util.Arrays.copyOfRange(w, 5, w.length)), f(w[1]), f(w[2]) + 0.35f * f(w[3]), paint);
                }
                case "use" -> {
                    c.save();
                    c.translate(f(w[2]), f(w[3]));
                    c.scale(f(w[4]), f(w[4]));
                    draw(c, scenes.get(w[1]));
                    c.restore();
                }
            }
        }
    }

    private void stroke(String width, String color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(f(width));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color(color));
    }

    private static float f(String s) {
        return Float.parseFloat(s);
    }

    private int color(String name) {
        return switch (name) {
            case "frame" -> ui.color(R.color.outline);
            case "screen" -> ui.color(R.color.page);
            case "bar" -> ui.color(R.color.secondary_container);
            case "ink" -> ui.color(R.color.title);
            case "soft" -> ui.color(R.color.outline) & 0xFFFFFF | 0x99000000;
            case "primary" -> ui.color(R.color.primary);
            case "onprimary" -> ui.color(R.color.on_primary);
            case "brand" -> 0xFF1F5EFF;
            case "trail" -> 0xFFBCCFFF;
            case "trailend" -> 0xFF749BFF;
            case "mark" -> 0xFFE8710A;
            default -> 0xFFFFFFFF;
        };
    }
}
