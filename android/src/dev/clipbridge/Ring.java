package dev.clipbridge;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * The one thing that matters right now, around the front camera: a login code, the timer, what is playing, or a file on
 * its way. It opens over the status bar, with the camera as the gap in the code or between minutes and seconds, and is
 * a small ring for the rest of the time. Nothing is on the screen while there is nothing to show, and nothing on a
 * locked phone or in landscape. Main thread only.
 */
final class Ring {
    static final String CLOCK = "com.google.android.deskclock";
    private static final int BLUE = 0xFF8AB4F8, PINK = 0xFFFF8BCB, YELLOW = 0xFFFDD663, RED = 0xFFF28B82, GREEN = 0xFF81C995,
            QUIET = 0xFF303034, TRACK = 0xFF3A3A3F, DETAIL = 0xFFA3A3A9;
    private static final long CODE_LIFE = 3 * 60_000, PAUSED_LIFE = 60_000;

    private final ClipService service;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;
    private final List<Thing> things = new ArrayList<>();
    private Thing now;
    private Bar bar;
    private boolean open;
    private final Runnable shut = () -> open(false, 0);

    Ring(ClipService service) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        dp = service.getResources().getDisplayMetrics().density;
        if (isOn()) start();
    }

    boolean isOn() {
        return service.prefs().getBoolean("ring", false);
    }

    void setOn(boolean on) {
        service.prefs().edit().putBoolean("ring", on).apply();
        if (on) start();
        else stop();
    }

    private void start() {
        watchMusic();
        if (CodeListener.instance != null) CodeListener.instance.lookForTimer(this);
    }

    void stop() {
        forgetMusic();
        main.removeCallbacksAndMessages(null);
        things.clear();
        now = null;
        open = false;
        update();
    }


    /** Notification access was given. */
    void linked() {
        if (isOn()) start();
    }

    // ---- What there is to show

    /** The newest comes first, and stays first until it is over or the user swipes to another one. */
    private void add(Thing t, long millis) {
        if (!things.contains(t)) things.add(t);
        now = t;
        update();
        if (millis > 0 && !service.inFront(t.app())) open(true, millis);
    }

    private void remove(Thing t) {
        if (t == null || !things.remove(t)) return;
        main.removeCallbacksAndMessages(t);
        if (now == t) {
            now = things.isEmpty() ? null : things.get(things.size() - 1);
            open(false, 0);
        }
        update();
    }

    private void removeLater(Thing t, long millis) {
        main.removeCallbacksAndMessages(t);
        main.postDelayed(() -> remove(t), t, millis);
    }

    private void open(boolean on, long millis) {
        main.removeCallbacks(shut);
        open = on && now != null;
        if (open && millis > 0) main.postDelayed(shut, millis);
        if (bar != null) bar.changed();
    }

    /** Whether it is on the screen, or would be. */
    boolean visible() {
        return isOn() && service.files.unlocked()
                && service.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE;
    }

    /** After anything that decides whether there is a window. */
    void update() {
        boolean show = now != null && visible();
        if (show && bar == null) {
            bar = new Bar();
            windows.addView(bar, bar.place());
        } else if (!show && bar != null) {
            Bar b = bar;
            bar = null;
            open = false;
            windows.removeViewImmediate(b);
        }
        if (bar != null) bar.changed();
    }

    /** The screen went off. */
    void hide() {
        if (bar == null) return;
        Bar b = bar;
        bar = null;
        open = false;
        windows.removeViewImmediate(b);
    }

    private abstract class Thing {
        abstract int color();
        /** How full the ring is, from 0 to 1. */
        abstract float part();
        abstract void draw(Canvas c);
        abstract String says();

        /** The buttons at the two ends; 0 for none. */
        int left() {
            return 0;
        }

        int right() {
            return 0;
        }

        /** Said for TalkBack. */
        String leftSays() {
            return null;
        }

        String rightSays() {
            return null;
        }

        void pressLeft() {}

        void pressRight() {}

        /** Its own app, where it need not open by itself. */
        String app() {
            return null;
        }

        /** Milliseconds until it looks different. */
        long next() {
            return 1000;
        }
    }

    // ---- Login codes

    void code(String code, CharSequence from) {
        if (!isOn()) return;
        for (Thing t : new ArrayList<>(things)) if (t instanceof Code) remove(t);
        Code c = new Code(code, from == null ? "" : from.toString());
        add(c, 20_000);
        removeLater(c, CODE_LIFE);
    }

    private final class Code extends Thing {
        private final String code, from;
        private boolean fits, copied, done;
        private long looked;

        Code(String code, String from) {
            this.code = code;
            // A phone number says less than what it is.
            this.from = from.chars().anyMatch(Character::isLetter) ? from : "Code";
        }

        @Override int color() {
            return BLUE;
        }

        @Override float part() {
            return 1;
        }

        @Override void draw(Canvas c) {
            int half = (code.length() + 1) / 2;
            float start = bar.halves(c, code.substring(0, half), code.substring(half), false);
            bar.words(c, done ? copied ? "Copied" : "Filled in" : from, 20, start - 12, false, DETAIL, 14.5f);
        }

        @Override String says() {
            return "Login code " + String.join(" ", code.split(""));
        }

        @Override int right() {
            long t = SystemClock.elapsedRealtime();
            if (!done && open && t - looked > 700) {
                looked = t;
                fits = service.codeField() != null;
            }
            return done ? R.drawable.ic_ring_check : fits ? R.drawable.ic_ring_fill : R.drawable.ic_ring_copy;
        }

        @Override String rightSays() {
            return done ? null : fits ? "Fill in the code" : "Copy the code";
        }

        @Override void pressRight() {
            if (done) return;
            done = true;
            if (!service.fillIn(code)) {
                copied = true;
                service.copyCode(code);
            }
            open(true, 1600);
            removeLater(this, 1500);
        }
    }

    // ---- Timers. Android 17's Clock says in its notification when the timer ends, and offers the same buttons.

    void timer(StatusBarNotification posted) {
        if (!isOn()) return;
        Bundle value = countdown(posted.getNotification());
        Timer t = timer(posted.getKey());
        if (value == null) {
            remove(t);
            return;
        }
        boolean fresh = t == null;
        if (fresh) t = new Timer(posted.getKey());
        boolean rang = t.over();
        t.read(value, posted.getNotification().actions);
        if (fresh) add(t, t.over() ? 0 : 4000);
        if (t.over() && !rang) t.ring(); // Clock posts another notification for a timer that has ended
        if (bar != null) bar.changed();
    }

    void timerGone(String key) {
        remove(timer(key));
    }

    private Timer timer(String key) {
        for (Thing t : things) if (t instanceof Timer i && i.key.equals(key)) return i;
        return null;
    }

    private static Bundle countdown(Notification n) {
        ArrayList<Bundle> all = n.extras.getParcelableArrayList("android.metrics", Bundle.class);
        if (all == null || all.isEmpty()) return null;
        int first = n.extras.getInt("android.metrics.criticalIndex", 0);
        Bundle value = all.get(first >= 0 && first < all.size() ? first : 0).getBundle("value");
        return value != null && value.getBoolean("countDown") ? value : null;
    }

    private final class Timer extends Thing {
        private final String key;
        private Notification.Action[] actions;
        private long end, rest, total;
        private boolean paused;
        private final Runnable bell = this::ring;

        Timer(String key) {
            this.key = key;
        }

        void read(Bundle value, Notification.Action[] actions) {
            this.actions = actions;
            Log.i(PhoneLink.TAG, "timer: " + value.keySet() + ", " + (actions == null ? 0 : actions.length) + " buttons");
            paused = !value.containsKey("zeroElapsedRealtime");
            if (paused) rest = value.getLong("pausedDuration", remains());
            else end = value.getLong("zeroElapsedRealtime");
            total = Math.max(total, remains());
            main.removeCallbacks(bell);
            if (!paused && remains() > 0) main.postDelayed(bell, remains());
        }

        private long remains() {
            return paused ? rest : Math.max(0, end - SystemClock.elapsedRealtime());
        }

        boolean over() {
            return !paused && end > 0 && remains() == 0;
        }

        /** It is over: stays open until it is dealt with. */
        private void ring() {
            if (!things.contains(this)) return;
            now = this;
            update();
            open(true, 0);
        }

        @Override int color() {
            return remains() <= 10_000 ? RED : YELLOW;
        }

        @Override float part() {
            return total == 0 ? 0 : remains() / (float) total;
        }

        @Override void draw(Canvas c) {
            long s = (remains() + 999) / 1000;
            bar.halves(c, two(s / 60), two(s % 60), true);
        }

        @Override String says() {
            long s = (remains() + 999) / 1000;
            return "Timer, " + s / 60 + " minutes " + s % 60 + " seconds left";
        }

        private boolean has(int i) {
            return actions != null && actions.length > i && actions[i].actionIntent != null;
        }

        @Override int left() {
            return !has(0) ? 0 : over() ? R.drawable.ic_ring_close : paused ? R.drawable.ic_ring_play : R.drawable.ic_ring_pause;
        }

        @Override int right() {
            return has(1) ? -1 : 0;
        }

        @Override String leftSays() {
            return actions[0].title.toString();
        }

        @Override String rightSays() {
            return actions[1].title.toString();
        }

        @Override void pressLeft() {
            press(actions[0].actionIntent);
        }

        @Override void pressRight() {
            press(actions[1].actionIntent);
        }

        @Override String app() {
            return CLOCK;
        }

        @Override long next() {
            return paused || over() ? 60_000 : remains() % 1000 + 5;
        }
    }

    private static String two(long n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    private void press(PendingIntent i) {
        try {
            i.send();
        } catch (PendingIntent.CanceledException e) {
            Log.i(PhoneLink.TAG, "the Clock app took this button back");
        }
    }

    // ---- Music, or whatever else is playing

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::playing;
    private final List<MediaController> players = new ArrayList<>();
    private Music music;
    private boolean watching;

    private void watchMusic() {
        if (watching) return;
        MediaSessionManager m = service.getSystemService(MediaSessionManager.class);
        ComponentName listener = new ComponentName(service, CodeListener.class);
        try {
            m.addOnActiveSessionsChangedListener(sessions, listener, main);
            watching = true;
            playing(m.getActiveSessions(listener));
        } catch (SecurityException e) {
            Log.i(PhoneLink.TAG, "no notification access, so no music around the camera");
        }
    }

    private void forgetMusic() {
        if (watching) service.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessions);
        watching = false;
        for (MediaController c : players) c.unregisterCallback(playback);
        players.clear();
        music = null;
    }

    private void playing(List<MediaController> all) {
        for (MediaController c : players) c.unregisterCallback(playback);
        players.clear();
        if (all != null) players.addAll(all);
        for (MediaController c : players) c.registerCallback(playback, main);
        musicChanged();
    }

    private final MediaController.Callback playback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) {
            musicChanged();
        }

        @Override public void onMetadataChanged(MediaMetadata m) {
            musicChanged();
        }
    };

    private static boolean plays(MediaController c) {
        PlaybackState s = c.getPlaybackState();
        if (s == null || title(c) == null) return false;
        int i = s.getState();
        return i == PlaybackState.STATE_PLAYING || i == PlaybackState.STATE_BUFFERING || i == PlaybackState.STATE_SKIPPING_TO_NEXT
                || i == PlaybackState.STATE_SKIPPING_TO_PREVIOUS;
    }

    private static String title(MediaController c) {
        MediaMetadata m = c.getMetadata();
        CharSequence t = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_TITLE);
        return t == null || t.toString().isBlank() ? null : t.toString();
    }

    private void musicChanged() {
        MediaController on = null, same = null;
        for (MediaController c : players) {
            if (on == null && plays(c)) on = c;
            if (music != null && c.getSessionToken().equals(music.player.getSessionToken())) same = c;
        }
        if (same != null && plays(same)) on = same;
        if (on != null) {
            boolean fresh = music == null || !things.contains(music);
            if (fresh) music = new Music();
            music.player = on;
            main.removeCallbacksAndMessages(music);
            music.leaving = false;
            if (fresh) add(music, 4000);
        } else if (music != null) {
            if (same == null || title(same) == null) {
                remove(music);
                music = null;
            } else if (!music.leaving) { // paused: it can be continued here for a while
                music.leaving = true;
                removeLater(music, PAUSED_LIFE);
            }
        }
        if (bar != null) bar.changed();
    }

    private final class Music extends Thing {
        private MediaController player;
        private boolean leaving;
        private float height = 1, phase;

        private boolean on() {
            return plays(player);
        }

        private boolean can(long action) {
            PlaybackState s = player.getPlaybackState();
            return s != null && (s.getActions() & action) != 0;
        }

        @Override int color() {
            return PINK;
        }

        @Override float part() {
            PlaybackState s = player.getPlaybackState();
            MediaMetadata m = player.getMetadata();
            long all = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (s == null || all <= 0) return 1; // live
            float at = s.getPosition();
            if (s.getState() == PlaybackState.STATE_PLAYING) at += (SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed();
            return Math.max(0, Math.min(1, at / all));
        }

        /** The wave only says that something is playing. It does not follow the sound, which would need the microphone permission. */
        @Override void draw(Canvas c) {
            float dt = bar.dt;
            phase += on() ? dt : 0;
            height += ((on() ? 1 : 0) - height) * Math.min(1, dt * 9);
            bar.words(c, title(player), 60, bar.x / dp - bar.away, true, 0xFFFFFFFF, 15);
            bar.wave(c, phase, height, PINK);
        }

        @Override String says() {
            return title(player) + (on() ? ", playing" : ", paused");
        }

        @Override int left() {
            return on() ? R.drawable.ic_ring_pause : R.drawable.ic_ring_play;
        }

        @Override int right() {
            return can(PlaybackState.ACTION_SKIP_TO_NEXT) ? R.drawable.ic_ring_next : 0;
        }

        @Override String leftSays() {
            return on() ? "Pause" : "Play";
        }

        @Override String rightSays() {
            return "Next";
        }

        @Override void pressLeft() {
            if (on()) player.getTransportControls().pause();
            else player.getTransportControls().play();
        }

        @Override void pressRight() {
            player.getTransportControls().skipToNext();
        }

        @Override String app() {
            return player.getPackageName();
        }

        @Override long next() {
            return open && (on() || height > 0.01f) ? 33 : 1000;
        }
    }

    // ---- Files, in both directions

    void file(Files.Item f, boolean incoming) {
        for (Thing t : new ArrayList<>(things)) if (t instanceof Moving m && m.incoming == incoming) remove(m);
        add(new Moving(f, incoming), 5000);
    }

    /** With `see`, there is something to open. */
    void fileDone(Files.Item f, Runnable see) {
        Moving m = moving(f);
        if (m == null) return;
        m.done = true;
        m.see = see;
        now = m;
        update();
        open(true, see == null ? 3000 : 8000);
        removeLater(m, see == null ? 3200 : 8200);
    }

    void fileGone(Files.Item f) {
        remove(moving(f));
    }

    private Moving moving(Files.Item f) {
        for (Thing t : things) if (t instanceof Moving m && m.file == f) return m;
        return null;
    }

    private final class Moving extends Thing {
        private final Files.Item file;
        private final boolean incoming;
        private boolean done;
        private Runnable see;

        Moving(Files.Item file, boolean incoming) {
            this.file = file;
            this.incoming = incoming;
        }

        @Override int color() {
            return GREEN;
        }

        @Override float part() {
            return done ? 1 : file.size == 0 ? 0 : Math.min(1, file.moved / (float) file.size);
        }

        @Override void draw(Canvas c) {
            bar.words(c, file.name, 60, bar.x / dp - bar.away, true, 0xFFFFFFFF, 15);
            if (done) {
                bar.words(c, incoming ? "Saved" : "Sent", bar.x / dp + bar.away, bar.width() - 60, false, 0xFFFFFFFF, 15);
                return;
            }
            float end = bar.percent(c, (int) (part() * 100));
            String left = left(file);
            if (left != null) bar.words(c, left, end + 6, bar.width() - 20, true, DETAIL, 14.5f);
        }

        private static String left(Files.Item f) {
            if (f.speed < 1) return null;
            long s = Math.max(1, Math.round((f.size - f.moved) / f.speed));
            return s < 90 ? s + " s left" : s < 5400 ? Math.round(s / 60f) + " min left" : Math.round(s / 3600f) + " h left";
        }

        @Override String says() {
            return file.name + (done ? incoming ? ", saved" : ", sent" : ", " + (int) (part() * 100) + " percent");
        }

        @Override int left() {
            return done ? 0 : R.drawable.ic_ring_close;
        }

        @Override int right() {
            return see == null ? 0 : R.drawable.ic_ring_open;
        }

        @Override String leftSays() {
            return "Cancel";
        }

        @Override String rightSays() {
            return "Open";
        }

        @Override void pressLeft() {
            service.files.cancel(file);
        }

        @Override void pressRight() {
            see.run();
            remove(this);
        }

        @Override long next() {
            return done ? 60_000 : 200;
        }
    }

    // ---- What it looks like. All distances are in dp, seen from the camera.

    /** Digits drawn with one line each, 100 high: their width, where they start, and the line. */
    private static final int[] WIDE = {60, 28, 57, 56, 62, 56, 58, 57, 58, 58}, FROM = {0, 10, 1, 2, 0, 2, 1, 1, 1, 1};
    private static final String[] LINES = {
        "M30 0C11 0 0 18 0 50C0 82 11 100 30 100C49 100 60 82 60 50C60 18 49 0 30 0",
        "M13 20L36 2L36 100",
        "M3 27C3 10 14 0 30 0C46 0 56 10 56 26C56 40 47 50 35 63L1 100L58 100",
        "M5 20C9 7 18 0 30 0C45 0 54 10 54 24C54 39 44 48 27 48C46 48 58 57 58 73C58 90 46 100 30 100C15 100 5 92 2 79",
        "M42 100L42 0L1 72L61 72",
        "M53 0L13 0L7 45C13 38 21 34 31 34C47 34 58 47 58 66C58 87 46 100 29 100C15 100 5 92 2 80",
        "M48 0C22 16 2 42 2 68C2 88 13 100 30 100C47 100 58 87 58 69C58 51 47 39 31 39C15 39 2 51 2 68",
        "M1 0L58 0C42 28 29 62 24 100",
        "M30 47C15 47 6 38 6 24C6 9 15 0 30 0C45 0 54 9 54 24C54 38 45 47 30 47C13 47 2 57 2 73C2 90 13 100 30 100C47 100 58 90 58 73C58 57 47 47 30 47",
        "M58 32C58 49 45 61 29 61C13 61 2 49 2 31C2 12 13 0 30 0C47 0 58 12 58 32C58 58 38 84 12 100"};
    private static final Path[] DIGITS = new Path[10];

    /** Knows only M, L and C with whole numbers, which is all that is in the lines above. */
    private static Path digit(int d) {
        if (DIGITS[d] != null) return DIGITS[d];
        Path p = new Path();
        for (String s : LINES[d].split("(?=[MLC])")) {
            String[] w = s.substring(1).split(" ");
            float[] n = new float[w.length];
            for (int i = 0; i < n.length; i++) n[i] = Float.parseFloat(w[i]);
            if (s.charAt(0) == 'M') p.moveTo(n[0], n[1]);
            else if (s.charAt(0) == 'L') p.lineTo(n[0], n[1]);
            else p.cubicTo(n[0], n[1], n[2], n[3], n[4], n[5]);
        }
        return DIGITS[d] = p;
    }

    private final class Bar extends View {
        private static final float TALL = 28, GAP = 8.5f, BUTTON = 20, EDGE = 32;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Path wave = new Path();
        /** The middle of the camera and its radius, in pixels; the radius of the ring; how far the shade goes down. */
        private float x, y, hole;
        private final float ring, shade;
        /** From the middle of the camera to the words on both sides. */
        private final float away;
        private LinearGradient fade;
        /** How far it is open, and where the contents are: sideways as a part of the width, and how strong. */
        private float opened, side, strong = 1;
        private float dt;
        private long last;
        private int touchable = -1;

        Bar() {
            super(service);
            findCamera();
            ring = hole + 3.5f * dp;
            away = ring / dp + 15.5f;
            shade = 2 * y + 38 * dp;
            text.setTypeface(Typeface.create("variable-title-medium", Typeface.NORMAL));
        }

        private void findCamera() {
            Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            DisplayCutout cut = d.getCutout();
            Path path = cut == null ? null : cut.getCutoutPath();
            RectF r = new RectF();
            if (path != null) path.computeBounds(r, true);
            float screen = service.getResources().getDisplayMetrics().widthPixels;
            // Without a camera in the middle of the top edge, the words around it would have no room.
            if (r.isEmpty() || Math.abs(r.centerX() - screen / 2) > 24 * dp) r.set(screen / 2 - 14 * dp, 12 * dp, screen / 2 + 14 * dp, 40 * dp);
            x = r.centerX();
            y = r.centerY();
            hole = Math.min(r.width(), r.height()) / 2;
        }

        /** As wide as the screen, but it takes touches only where there is something. */
        WindowManager.LayoutParams place() {
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, Math.round(shade),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.LEFT;
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            p.setFitInsetsTypes(0);
            p.setTitle("Relay ring");
            return p;
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            touchable = -1;
            changed();
        }

        void changed() {
            if (now != null) setContentDescription(now.says());
            if (getRootSurfaceControl() != null && touchable != (open ? 1 : 0)) {
                touchable = open ? 1 : 0;
                int r = Math.round(ring + 4 * dp), cx = Math.round(x), low = Math.round(2 * y);
                getRootSurfaceControl().setTouchableRegion(open ? new Region(0, 0, Math.round(2 * x) + 1, low)
                        : new Region(cx - r, 0, cx + r, Math.round(y) + r));
            }
            invalidate();
        }

        float width() {
            return getWidth() / dp;
        }

        // ---- Drawing

        private static float toward(float a, float b, float k) {
            return Math.abs(b - a) < 0.004f ? b : a + (b - a) * k;
        }

        @Override protected void onDraw(Canvas c) {
            Thing t = now;
            if (t == null) return;
            long time = getDrawingTime();
            dt = last == 0 ? 0.016f : Math.min(0.05f, (time - last) / 1000f);
            last = time;
            float k = ValueAnimator.areAnimatorsEnabled() ? 1 - (float) Math.exp(-20 * dt) : 1;
            opened = toward(opened, open ? 1 : 0, k);
            if (!dragging) {
                side = toward(side, 0, k);
                strong = toward(strong, 1, k);
            }

            if (opened > 0) {
                if (fade == null) fade = fade();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF000000);
                paint.setShader(fade);
                paint.setAlpha(Math.round(255 * opened));
                c.drawRect(0, 0, getWidth(), shade, paint);
                paint.setShader(null);
                int a = Math.round(255 * opened * strong);
                int saved = a == 255 ? c.save() : c.saveLayerAlpha(0, 0, getWidth(), 2 * y, a);
                c.translate(side * getWidth(), 0);
                t.draw(c);
                button(c, t.left(), EDGE * dp, QUIET, 0xFFFFFFFF, pressed == 1);
                button(c, t.right(), getWidth() - EDGE * dp, t.color(), 0xFF000000, pressed == 2);
                c.restoreToCount(saved);
            }

            // Black around the camera, so that camera and ring are one thing on any background.
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF000000);
            c.drawCircle(x, y, ring + 3 * dp, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f * dp);
            paint.setColor(TRACK);
            c.drawCircle(x, y, ring, paint);
            paint.setStrokeWidth(2.8f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(t.color());
            float part = t.part();
            if (part > 0) c.drawArc(x - ring, y - ring, x + ring, y + ring, -90, 360 * part, false, paint);

            boolean moving = opened != (open ? 1 : 0) || !dragging && (side != 0 || strong != 1);
            if (moving) postInvalidateOnAnimation();
            else if (!dragging) postInvalidateDelayed(t.next());
        }

        /** Black behind the status bar, then softly nothing. */
        private LinearGradient fade() {
            int[] colors = new int[12];
            float[] at = new float[12];
            float from = (2 * y - dp) / shade;
            colors[0] = 0xFF000000;
            for (int i = 0; i <= 10; i++) {
                float t = i / 10f;
                at[i + 1] = from + (1 - from) * t;
                colors[i + 1] = Math.round(255 * (1 - t * t * (3 - 2 * t))) << 24;
            }
            return new LinearGradient(0, 0, 0, shade, colors, at, Shader.TileMode.CLAMP);
        }

        /** Always exactly round. `icon` -1 is the timer's extra minute. */
        private void button(Canvas c, int icon, float cx, int color, int on, boolean down) {
            if (icon == 0) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawCircle(cx, y, BUTTON * dp, paint);
            if (down) {
                paint.setColor(on);
                paint.setAlpha(40);
                c.drawCircle(cx, y, BUTTON * dp, paint);
            }
            if (icon == -1) {
                text.setTextSize(16 * dp);
                text.setColor(on);
                text.setTextAlign(Paint.Align.CENTER);
                c.drawText("+1", cx, y - (text.ascent() + text.descent()) / 2, text);
                return;
            }
            Drawable d = service.getDrawable(icon);
            int half = Math.round(11 * dp), ix = Math.round(cx), iy = Math.round(y);
            d.setTint(on);
            d.setBounds(ix - half, iy - half, ix + half, iy + half);
            d.draw(c);
        }

        /** One line of words between two places, shortened if there is no room. */
        void words(Canvas c, String s, float from, float to, boolean right, int color, float size) {
            if (s == null || to - from < 24) return;
            text.setTextSize(size * dp);
            text.setColor(color);
            text.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);
            CharSequence fits = now instanceof Moving && color == 0xFFFFFFFF ? Popup.shorten(s, text, (to - from) * dp)
                    : TextUtils.ellipsize(s, text, (to - from) * dp, TextUtils.TruncateAt.END);
            c.drawText(fits.toString(), (right ? to : from) * dp, y - (text.ascent() + text.descent()) / 2, text);
        }

        /** Something on each side of the camera; returns where the left one starts. With `even`, digits keep their places. */
        float halves(Canvas c, String left, String right, boolean even) {
            float cx = x / dp;
            if (!(left + right).chars().allMatch(ch -> ch >= '0' && ch <= '9')) return letters(c, left, right);
            float at = cx + away;
            for (char d : right.toCharArray()) at = one(c, d - '0', at, even) + GAP;
            float w = -GAP;
            for (char d : left.toCharArray()) w += wide(d - '0', even) + GAP;
            float start = at = cx - away - w;
            for (char d : left.toCharArray()) at = one(c, d - '0', at, even) + GAP;
            return start;
        }

        /** Codes can have letters too. */
        private float letters(Canvas c, String left, String right) {
            text.setTextSize(32 * dp);
            text.setColor(0xFFFFFFFF);
            float room = x - (away + 60) * dp, w = Math.max(text.measureText(left), text.measureText(right));
            if (w > room) text.setTextSize(32 * dp * room / w);
            float base = y - (text.ascent() + text.descent()) / 2;
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText(right, x + away * dp, base, text);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText(left, x - away * dp, base, text);
            return (x - text.measureText(left)) / dp - away;
        }

        /** Returns where it ends. */
        float percent(Canvas c, int n) {
            float at = x / dp + away;
            for (char d : String.valueOf(n).toCharArray()) at = one(c, d - '0', at, false) + GAP;
            text.setTextSize(17 * dp);
            text.setColor(0xFFFFFFFF);
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText("%", (at - 3) * dp, y + TALL / 2 * dp, text);
            return at - 3 + text.measureText("%") / dp;
        }

        private float wide(int d, boolean even) {
            return (even ? 60 : WIDE[d]) * TALL / 100;
        }

        private float one(Canvas c, int d, float at, boolean even) {
            float s = TALL / 100, in = even ? (60 - WIDE[d]) / 2f * s : 0;
            c.save();
            c.translate((at + in - FROM[d] * s) * dp, y - TALL / 2 * dp);
            c.scale(s * dp, s * dp);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(12);
            paint.setColor(0xFFFFFFFF);
            c.drawPath(digit(d), paint);
            c.restore();
            return at + wide(d, even);
        }

        void wave(Canvas c, float phase, float height, int color) {
            wave.rewind();
            float end = Math.min(away + 88, width() - x / dp - 74);
            for (float i = away + 2, first = i; i <= end; i += 2) {
                double up = height * (5.5 + 2.2 * Math.sin(i * 0.05 + phase * 0.6)) * Math.sin(i * 0.3 + phase * 3.2);
                if (i == first) wave.moveTo(x + i * dp, y + (float) up * dp);
                else wave.lineTo(x + i * dp, y + (float) up * dp);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(3 * dp);
            paint.setColor(color);
            c.drawPath(wave, paint);
        }

        // ---- Touch: a tap on the ring opens or closes it, a swipe sideways goes to the next thing, up puts it away, and
        // pulling down still opens the notifications.

        private float downX, downY;
        private boolean dragging, moved, pulled;
        /** The button under the finger: 1 left, 2 right. */
        private int pressed;

        private int buttonAt(float px) {
            if (px < (EDGE + BUTTON + 8) * dp) return now.left() == 0 ? 0 : 1;
            return px > getWidth() - (EDGE + BUTTON + 8) * dp && now.right() != 0 ? 2 : 0;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (now == null) return false;
            float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
            if (a == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                moved = pulled = false;
                pressed = open ? buttonAt(e.getX()) : 0;
                if (open) main.removeCallbacks(shut);
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (!moved && Math.hypot(dx, dy) > ViewConfiguration.get(service).getScaledTouchSlop()) {
                    moved = true;
                    pressed = 0;
                    dragging = open && Math.abs(dx) > Math.abs(dy);
                }
                if (moved && !dragging && dy > 24 * dp) pull();
                if (dragging) {
                    boolean more = neighbour(dx < 0 ? 1 : -1) != null;
                    side = dx * (more ? 0.5f : 0.12f) / getWidth();
                    strong = more ? Math.max(0.2f, 1 - Math.abs(dx) / (160 * dp)) : 1;
                }
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                int b = pressed;
                boolean dragged = dragging;
                dragging = false;
                pressed = 0;
                if (open) open(true, over(now) ? 0 : 6000);
                // Android takes a pull from the top edge away at some point, which can be before it has gone far enough here.
                if (a == MotionEvent.ACTION_CANCEL && !dragged && dy > 8 * dp && dy > Math.abs(dx)) pull();
                if (a == MotionEvent.ACTION_UP) {
                    if (dragged) turn(dx, dy);
                    else if (moved && dy < -18 * dp) open(false, 0);
                    else if (!moved) tap(b, e.getX());
                }
            }
            invalidate();
            return true;
        }

        private void pull() {
            if (pulled) return;
            pulled = true;
            open(false, 0);
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        }

        private boolean over(Thing t) {
            return t instanceof Timer i && i.over();
        }

        private void tap(int button, float px) {
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (button == 1) now.pressLeft();
            else if (button == 2) now.pressRight();
            else if (!open) open(true, 6000);
            else if (Math.abs(px - x) < ring + 8 * dp) open(false, 0);
        }

        private Thing neighbour(int d) {
            int i = things.indexOf(now) + d;
            return i < 0 || i >= things.size() ? null : things.get(i);
        }

        private void turn(float dx, float dy) {
            int d = dx < 0 ? 1 : -1;
            Thing t = neighbour(d);
            if (t == null || Math.abs(dx) < 40 * dp || Math.abs(dx) < Math.abs(dy)) return;
            now = t;
            side = d * 0.14f;
            strong = 0;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            changed();
        }

        // ---- For TalkBack, which cannot see drawn buttons

        private static final int LEFT = 0x01000001, RIGHT = 0x01000002, OTHER = 0x01000003;

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            if (now == null) return;
            i.setClickable(true);
            i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
            if (now.left() != 0) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(LEFT, now.leftSays()));
            if (now.right() != 0 && now.rightSays() != null) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(RIGHT, now.rightSays()));
            if (things.size() > 1) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(OTHER, "Show the next one"));
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            if (now == null) return false;
            if (action == AccessibilityNodeInfo.ACTION_CLICK) open(!open, 6000);
            else if (action == LEFT && now.left() != 0) now.pressLeft();
            else if (action == RIGHT && now.right() != 0) now.pressRight();
            else if (action == OTHER) now = things.get((things.indexOf(now) + 1) % things.size());
            else return super.performAccessibilityAction(action, arguments);
            changed();
            return true;
        }
    }
}
