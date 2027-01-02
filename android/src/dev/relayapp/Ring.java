package dev.relayapp;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothLeAudio;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextPaint;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The one thing that matters right now, around the front camera: a login code, the timer, what Spotify plays, or a file
 * whose card was put away. It opens into a slim black shape beside the camera, between the clock and the battery, and is
 * a small ring for the rest of the time. Holding the camera shows it on a card. Nothing is on the screen while there is nothing to show, on a locked phone, in
 * landscape, or after the user swiped the last thing away. Main thread only.
 */
final class Ring {
    static final String CLOCK = "com.google.android.deskclock";
    private static final int BLUE = 0xFF8AB4F8, YELLOW = 0xFFFDD663, RED = 0xFFF28B82, GREEN = 0xFF1ED760, CYAN = 0xFF78D9EC, LIGHT = 0xFFFFE2A8,
            ORANGE = 0xFFFCAD70, MINT = 0xFF81C995, WHITE = 0xFFE8EAED, LILAC = 0xFFA8B8FF,
            TRACK = 0xFF3A3A3F;
    private static final String SPOTIFY = "com.spotify.music";
    /** Something that is paused can be continued here for a moment, and is then no longer needed. */
    private static final long CODE_LIFE = 30_000, PAUSED_LIFE = 15_000;

    private final ClipService service;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;
    private final Sound sound;
    /** The most important first, and of two that are as important the newer one. */
    private final List<Thing> things = new ArrayList<>();
    private Thing now;
    /** The user swiped past the last one, so nothing is shown until they swipe back or something new comes. */
    private boolean gone;
    private Bar bar;
    /** The card, while the camera was held for it, and what it shows. */
    private Large large;
    private Thing onCard;
    private boolean open;
    /** How much of the phone's bar is free when it opens, as ClipService.barRoom says it. */
    private int[] room;
    private final Runnable shut = () -> open(false, 0), again = this::update;

    Ring(ClipService service) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        sound = new Sound(service);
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

    /** What it shows, and whether it moves with the music. All are on until the user turns them off. */
    /** Only since Android 17 does Clock say in its notification when a timer ends. */
    static final boolean TIMES = android.os.Build.VERSION.SDK_INT >= 37;
    static final String CODES = "ringCodes", TIMERS = "ringTimers", MUSIC = "ringMusic", FILES = "ringFiles", MOVES = "ringMoves",
            ROUTES = "ringRoutes", TORCH = "ringTorch", RIDES = "ringRides", POWER = "ringPower", BUDS = "ringBuds", COPIED = "ringCopied", VOICE = "ringVoice";

    void setShows(String what, boolean on) {
        service.setWants(what, on);
        if (!isOn()) return;
        if (what.equals(MUSIC)) musicChanged();
        else if (what.equals(MOVES)) update();
        else if (what.equals(TORCH)) watchTorch();
        else if (!on) {
            for (Thing t : new ArrayList<>(things))
                if (what.equals(CODES) && t instanceof Code || what.equals(TIMERS) && t instanceof Timer || what.equals(FILES) && t instanceof Moving
                        || what.equals(ROUTES) && t instanceof Route || what.equals(RIDES) && t instanceof Ride
                        || what.equals(POWER) && t instanceof Power || what.equals(BUDS) && t instanceof Buds
                        || what.equals(COPIED) && t instanceof Copy || what.equals(VOICE) && t instanceof Voice) remove(t);
        } else if (List.of(TIMERS, ROUTES, RIDES).contains(what) && CodeListener.instance != null) CodeListener.instance.lookAround(this);
    }

    private boolean moves() {
        return Sound.permitted(service) && service.wants(MOVES);
    }

    boolean takesFiles() {
        return visible() && service.wants(FILES);
    }

    private void start() {
        watchMusic();
        watchTorch();
        watchBuds();
        if (CodeListener.instance != null) CodeListener.instance.lookAround(this);
    }

    void stop() {
        forgetMusic();
        forgetTorch();
        forgetBuds();
        align(false);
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

    // ---- Where the camera is

    private static final String SYSTEM_UI = "com.android.systemui";

    /** As Hole finds it, and then as the user moved it. */
    Hole camera() {
        return moved(found());
    }

    private Hole moved(Hole h) {
        SharedPreferences p = service.prefs();
        String on = here();
        return h.by(p.getFloat("cameraRight" + on, 0), p.getFloat("cameraDown" + on, 0), p.getFloat("cameraLarger" + on, 0), dp);
    }

    private Hole found() {
        Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        float width = service.getResources().getDisplayMetrics().widthPixels, real = width;
        for (Display.Mode m : d.getSupportedModes()) real = Math.max(real, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
        DisplayCutout cut = d.getCutout();
        List<float[]> missing = new ArrayList<>();
        if (cut != null && cut.getCutoutPath() != null && !cut.getBoundingRectTop().isEmpty()) {
            RectF top = new RectF(cut.getBoundingRectTop());
            top.inset(-2, -2);
            PathMeasure m = new PathMeasure(cut.getCutoutPath(), true);
            do {
                float[] o = new float[128], at = new float[2];
                for (int i = 0; i < 64 && m.getLength() > 0; i++) {
                    m.getPosTan(m.getLength() * i / 64, at, null);
                    o[2 * i] = at[0];
                    o[2 * i + 1] = at[1];
                }
                RectF b = new RectF(o[0], o[1], o[0], o[1]);
                for (int i = 2; i < 128; i += 2) b.union(o[i], o[i + 1]);
                if (top.contains(b)) missing.add(o);
            } while (m.nextContour());
            if (missing.isEmpty()) {
                Rect r = cut.getBoundingRectTop();
                missing.add(new float[] {r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom});
            }
        }
        return Hole.find(missing, width, real, dp, guarded(), Build.DEVICE, Build.MODEL);
    }

    /** What the phone's own bar keeps free for the camera, which on many phones is more exact than what apps are told. */
    private String guarded() {
        try {
            Resources r = service.getPackageManager().getResourcesForApplication(SYSTEM_UI);
            int id = r.getIdentifier("config_frontBuiltInDisplayCutoutProtection", "string", SYSTEM_UI);
            return id == 0 ? null : r.getString(id);
        } catch (Exception e) {
            return null;
        }
    }

    /** A phone that folds has two screens, each with a camera of its own. */
    private String here() {
        Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        return " " + d.getMode().getPhysicalWidth() + "x" + d.getMode().getPhysicalHeight();
    }

    boolean movedByHand() {
        SharedPreferences p = service.prefs();
        String on = here();
        return p.getFloat("cameraRight" + on, 0) != 0 || p.getFloat("cameraDown" + on, 0) != 0 || p.getFloat("cameraLarger" + on, 0) != 0;
    }

    /** By this much more, in dp; all zeros put it back where Relay found the camera. */
    void moveBy(float right, float down, float larger) {
        SharedPreferences p = service.prefs();
        String on = here();
        boolean back = right == 0 && down == 0 && larger == 0;
        p.edit().putFloat("cameraRight" + on, back ? 0 : limit(p.getFloat("cameraRight" + on, 0) + right, 400))
                .putFloat("cameraDown" + on, back ? 0 : limit(p.getFloat("cameraDown" + on, 0) + down, 60))
                .putFloat("cameraLarger" + on, back ? 0 : limit(p.getFloat("cameraLarger" + on, 0) + larger, 8)).apply();
        if (still != null) still.look();
    }

    private static float limit(float v, float most) {
        return Math.max(-most, Math.min(most, v));
    }

    /** Only a still ring, while it is aligned by hand. */
    void align(boolean on) {
        if (on == (still != null) || on && !visible()) return;
        if (on) {
            hide();
            still = new Still();
            windows.addView(still, layer(still.high()));
        } else {
            windows.removeViewImmediate(still);
            still = null;
        }
        update();
    }

    private Still still;

    /** On a white disc, so that the camera can be seen in it: the ring sits right when the white between the two is as wide everywhere. */
    private final class Still extends View {
        private static final float DISC = 12;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        /** Finding it takes too long to do it again for every move of a finger. */
        private final Hole found = found();
        private Hole hole = moved(found);
        private int high = high();

        Still() {
            super(service);
        }

        int high() {
            return Math.round(hole.y() + 40 * dp);
        }

        void look() {
            hole = moved(found);
            invalidate();
            if (high() == high) return;
            high = high();
            windows.updateViewLayout(this, layer(high));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!Old.TWELVE && getRootSurfaceControl() != null) getRootSurfaceControl().setTouchableRegion(new Region());
        }

        @Override protected void onDraw(Canvas c) {
            c.translate(hole.x(), hole.y());
            c.scale(dp, dp);
            float ring = hole.r() / dp + 3.5f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            c.drawCircle(0, 0, ring + DISC, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.7f);
            paint.setColor(0xFF000000);
            c.drawCircle(0, 0, ring, paint);
        }
    }

    /** As wide as the screen and over the phone's own bar. */
    private WindowManager.LayoutParams layer(int high) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, high,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        p.setTitle("Relay ring");
        if (Old.TWELVE) p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; // see Touch
        return p;
    }

    /** Before Android 13, a window takes touches everywhere or nowhere. These empty ones lie only where the ring wants them, and hand them on. */
    private final class Touch extends View {
        Touch() {
            super(service);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (bar == null) return false;
            MotionEvent there = MotionEvent.obtain(e);
            there.setLocation(e.getRawX(), e.getRawY());
            boolean handled = bar.onTouchEvent(there);
            there.recycle();
            return handled;
        }
    }

    private final List<Touch> touches = new ArrayList<>();

    /** One window for each rectangle, so that everything beside the ring still gets its touches. */
    private void takeTouches(Region where) {
        Region here = new Region(where);
        if (bar == null || !here.op(0, 0, service.getResources().getDisplayMetrics().widthPixels, 10_000, Region.Op.INTERSECT)) here.setEmpty();
        RegionIterator parts = new RegionIterator(here);
        Rect at = new Rect();
        int i = 0;
        for (; parts.next(at); i++) {
            WindowManager.LayoutParams p = layer(at.height());
            p.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            p.width = at.width();
            p.x = at.left;
            p.y = at.top;
            p.setTitle("Relay ring's touches");
            if (i < touches.size()) windows.updateViewLayout(touches.get(i), p);
            else {
                touches.add(new Touch());
                windows.addView(touches.get(i), p);
            }
        }
        while (touches.size() > i) windows.removeViewImmediate(touches.remove(touches.size() - 1));
    }

    // ---- What there is to show

    /**
     * What is new shows itself for a moment. Then the ring goes to what matters most, or to what the user swiped to, if
     * nothing more important has come since.
     */
    private void add(Thing t, long millis) {
        if (!things.contains(t)) things.add(0, t);
        sort();
        if (now instanceof Voice && things.contains(now) && t != now) { // it waits until the user has finished speaking
            update();
            return;
        }
        if (chosen != null && !(t instanceof Brief) && rank(t) > rank(chosen)) chosen = null;
        if (!urgent(t) && now != null && (large != null || open && urgent(now))) { // not over something the user is busy with
            update();
            return;
        }
        now = t;
        gone = false;
        update();
        if (millis > 0 && (stays(t) || !service.inFront(t.app()))) {
            shrink(); // the card of something else
            open(true, millis);
        } else if (!urgent(t)) open(false, 0);
    }

    private void remove(Thing t) {
        if (t == null || !things.remove(t)) return;
        main.removeCallbacksAndMessages(t);
        if (chosen == t) chosen = null;
        if (onCard == t) shrink();
        if (now == t) {
            open(false, 0);
            if (now == t) now = first(); // while there is a card
        }
        if (now == null) gone = false;
        update();
    }

    /** What the user swiped to. */
    private Thing chosen;

    /** Codes and a timer that has ended cannot wait. */
    private static boolean urgent(Thing t) {
        return t instanceof Code || t instanceof Timer i && i.over();
    }

    /** How much it matters while nothing is new. */
    private static int rank(Thing t) {
        return t instanceof Voice ? 10 : t instanceof Timer i ? i.over() ? 9 : 6 : t instanceof Code ? 8 : t instanceof Route ? 7 : t instanceof Ride ? 5
                : t instanceof Moving ? 4 : t instanceof Torch ? 3 : quiet(t) ? 0 : t instanceof Music ? 2 : 1;
    }

    private void sort() {
        things.sort((a, b) -> rank(b) - rank(a));
    }

    /** Directions stay out beside the camera until the user closes them, or pulls the notifications over them. */
    private static boolean stays(Thing t) {
        return t instanceof Route r && !r.closed;
    }

    /** Since when the notifications may be over the top of the screen; 0 if they are not. */
    private long covered;

    private Thing first() {
        sort();
        if (!things.isEmpty() && things.get(0) instanceof Voice v) return v;
        for (Thing t : things) if (stays(t) && !urgent(things.get(0))) return t;
        return chosen != null && !quiet(chosen) && things.contains(chosen) && !(!things.isEmpty() && urgent(things.get(0))) ? chosen
                : things.isEmpty() ? null : things.get(0);
    }

    private void removeLater(Thing t, long millis) {
        main.removeCallbacksAndMessages(t);
        main.postDelayed(() -> remove(t), t, millis);
    }

    private void open(boolean on, long millis) {
        main.removeCallbacks(shut);
        if (on && !open) room = service.barRoom();
        open = on && now != null && !gone && !(now instanceof Voice);
        if (!open && large == null) {
            Thing was = now;
            now = first();
            if (was == now && now instanceof Code) for (Thing t : things) if (stays(t)) now = t; // the code has been seen
            if (was instanceof Brief b && b.hidden) gone = true; // as it was before
            if (now != was && urgent(now) && !gone) { // it had to wait
                open = true;
                millis = now instanceof Code ? 8000 : 0;
            } else if (stays(now) && !gone && covered == 0) {
                room = service.barRoom();
                open = true;
                millis = 0;
            }
        }
        if (open && millis > 0) main.postDelayed(shut, millis);
        if (bar != null) bar.changed();
    }

    private static boolean quiet(Thing t) {
        return t instanceof Music m && m.quiet || t instanceof Copy c && c.quiet;
    }

    /** Paused music, and what was copied a moment ago, wait inside the camera until the camera is tapped. */
    private boolean asleep() {
        return quiet(now) && !open && large == null;
    }

    /** Whether it is on the screen, or would be. */
    boolean visible() {
        return isOn() && still == null && service.files.unlocked()
                && service.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE;
    }

    /** After anything that decides whether there is a window. */
    void update() {
        boolean show = visible() && (now != null || bar != null && bar.leaving());
        if (show && bar == null) {
            if (service.files.cardOpen()) { // the card was there first, and would be under it
                main.removeCallbacks(again);
                main.postDelayed(again, 700);
                return;
            }
            bar = new Bar();
            windows.addView(bar, bar.place());
        } else if (!show) hide();
        if (bar != null && stays(now) && !open && !gone && large == null && covered == 0) open(true, 0);
        if (bar != null) bar.changed();
        // Also when the phone was locked as the song began, or something else was there first.
        if (introduces() && !main.hasCallbacks(introduce)) main.postDelayed(introduce, 1200);
    }

    /** Shows what there is on a card, which grows out of the camera. */
    private void expand() {
        if (now == null || large != null || now instanceof Voice) return;
        gone = false;
        open = false;
        main.removeCallbacks(shut);
        if (now instanceof Moving m) {
            if (service.files.expand(m.file, m.incoming, m.done, m.see, m.folder)) remove(m);
            return;
        }
        onCard = now;
        large = new Large(service, camera(), now, now instanceof Code ? 20_000 : 8000, this::shrunk);
        large.show();
        update();
    }

    /** The card goes back into the camera. */
    void shrink() {
        if (large != null) large.leave();
    }

    private void shrunk() {
        if (large != null) large.close();
        large = null;
        onCard = null;
        open(open, 5000); // open if something new came meanwhile
        update();
    }

    /** At once, for example when the screen goes off. */
    void hide() {
        if (large != null) {
            large.close();
            large = null;
            onCard = null;
        }
        sound.stop();
        if (bar == null) return;
        Bar b = bar;
        bar = null;
        open = false;
        covered = 0;
        windows.removeViewImmediate(b);
        takeTouches(new Region());
    }

    private abstract class Thing implements Large.Content {
        /** How full the ring is, from 0 to 1. */
        abstract float part();
        abstract String says();

        // On the card

        @Override public int valueSize() {
            return 28;
        }

        @Override public Bitmap picture() {
            return null;
        }

        @Override public float progress() {
            return -1;
        }

        @Override public String linkSays() {
            return null;
        }

        @Override public void follow() {}

        @Override public void seek(float part) {}

        @Override public void pressHeart() {}

        @Override public void level(float part) {}

        @Override public float[] notes(float dt) {
            return null;
        }

        // Beside the camera

        /** The words on the two sides of the camera, or null. */
        String before() {
            return null;
        }

        String after() {
            return null;
        }

        /** The buttons at the two ends; 0 for none. */
        int left() {
            return 0;
        }

        int right() {
            return 0;
        }

        /** Whether small lines move with the sound on the right, where others have a button. */
        boolean dances() {
            return false;
        }

        /** On the left, without being a button; 0 for none. */
        int sign() {
            return 0;
        }

        /** Whether the words may go to either side of the camera. */
        boolean loose() {
            return sign() != 0;
        }

        /** A picture from the app itself instead of that icon, or null. */
        @Override public Drawable drawing() {
            return null;
        }

        /** Whether the two sides may come out. */
        boolean ready() {
            return true;
        }

        /** Since when the ring shows it. */
        long born;

        /** In seconds. */
        float age() {
            return born == 0 ? 0 : !ValueAnimator.areAnimatorsEnabled() ? 9 : (SystemClock.uptimeMillis() - born) / 1000f;
        }

        /** Draws a ring of its own, and says so. */
        boolean ring(Canvas c, Paint paint, float ring) {
            return false;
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

        /** Milliseconds until it looks different; 1 for all the time. */
        @Override public long next() {
            return 1000;
        }
    }

    // ---- Login codes

    void code(String code, CharSequence from) {
        if (!isOn() || !service.wants(CODES)) return;
        for (Thing t : new ArrayList<>(things)) if (t instanceof Code) remove(t);
        Code c = new Code(code, from == null ? "" : from.toString());
        add(c, 20_000);
        removeLater(c, CODE_LIFE);
    }

    private final class Code extends Thing {
        private final String code, from;
        private boolean fits, done;
        private long looked;

        Code(String code, String from) {
            this.code = code;
            this.from = from.isBlank() ? "Login code" : from;
        }

        @Override public int color() {
            return BLUE;
        }

        @Override float part() {
            return 1;
        }

        @Override String before() {
            return code.substring(0, (code.length() + 1) / 2);
        }

        @Override String after() {
            return code.substring((code.length() + 1) / 2);
        }

        @Override String says() {
            return "Login code " + String.join(" ", code.split(""));
        }

        @Override int right() {
            long t = SystemClock.elapsedRealtime();
            if (!done && (open || onCard == this) && t - looked > 700) {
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
            if (!service.fillIn(code)) service.copyCode(code);
            if (large == null) open(true, 1600);
            removeLater(this, 1500);
        }

        @Override public String title() {
            return from;
        }

        @Override public String second() {
            return done ? "Done" : from.equals("Login code") ? "Just now" : "Login code";
        }

        @Override public String value() {
            return before() + " " + after();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_key;
        }

        @Override public int[] buttons() {
            return new int[] {0, right(), 0};
        }

        @Override public int mainButton() {
            return 1;
        }

        @Override public String buttonSays(int i) {
            return done ? "Done" : rightSays();
        }

        @Override public void press(int i) {
            pressRight();
        }
    }

    // ---- Timers. Android 17's Clock says in its notification when the timer ends, and offers the same buttons.

    void timer(StatusBarNotification posted) {
        if (!isOn() || !service.wants(TIMERS)) return;
        Bundle value = countdown(posted.getNotification());
        Timer t = timer(posted.getKey());
        if (value == null) {
            remove(t);
            return;
        }
        boolean fresh = t == null, paused = !value.containsKey("zeroElapsedRealtime");
        if (fresh) t = new Timer(posted.getKey());
        boolean rang = t.over();
        t.read(value, posted.getNotification());
        if (fresh && paused) return; // it comes back when it goes on
        if (fresh) add(t, t.over() ? 0 : 4000);
        if (t.over() && !rang) t.ring(); // Clock posts another notification for a timer that has ended
        if (paused) removeLater(t, PAUSED_LIFE);
        else main.removeCallbacksAndMessages(t);
        if (bar != null) bar.changed();
    }

    private Lengths lengths;

    /** How long this timer is in all, also if Relay was not there when it started. */
    private long length(String name, long left, boolean paused) {
        SharedPreferences kept = service.getSharedPreferences("timers", Context.MODE_PRIVATE);
        if (lengths == null) lengths = Lengths.read(kept.getString("all", ""));
        long total = lengths.of(name, left, paused, System.currentTimeMillis());
        kept.edit().putString("all", lengths.write()).apply();
        return total;
    }

    private Timer timer(String key) {
        for (Thing t : things) if (t instanceof Timer i && i.key.equals(key)) return i;
        return null;
    }

    private static Bundle countdown(Notification n) {
        ArrayList<Bundle> all = Old.parcelables(n.extras, "android.metrics", Bundle.class);
        if (all == null || all.isEmpty()) return null;
        int first = n.extras.getInt("android.metrics.criticalIndex", 0);
        Bundle value = all.get(first >= 0 && first < all.size() ? first : 0).getBundle("value");
        return value != null && value.getBoolean("countDown") ? value : null;
    }

    /** What the user called the timer. */
    private static String label(Notification n) {
        CharSequence s = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        if (s == null || s.toString().isBlank()) {
            ArrayList<Bundle> all = Old.parcelables(n.extras, "android.metrics", Bundle.class);
            int first = n.extras.getInt("android.metrics.criticalIndex", 0);
            s = all == null || all.isEmpty() ? null : all.get(first >= 0 && first < all.size() ? first : 0).getCharSequence("label");
        }
        return s == null || s.toString().isBlank() ? "Timer" : s.toString();
    }

    private final class Timer extends Thing {
        private final String key;
        private Notification.Action[] actions;
        private String name;
        private long end, rest, total;
        private boolean paused;
        private final Runnable bell = this::ring;

        Timer(String key) {
            this.key = key;
        }

        void read(Bundle value, Notification n) {
            actions = n.actions;
            name = label(n);
            paused = !value.containsKey("zeroElapsedRealtime");
            if (paused) rest = value.getLong("pausedDuration", remains());
            else end = value.getLong("zeroElapsedRealtime");
            if (paused || remains() > 0) total = length(name, remains(), paused);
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
            gone = false;
            update();
            if (onCard == this) return;
            shrink();
            open(true, 0);
        }

        @Override public int color() {
            return remains() <= 10_000 ? RED : YELLOW;
        }

        @Override float part() {
            return total == 0 ? 0 : remains() / (float) total;
        }

        private long seconds() {
            return (remains() + 999) / 1000;
        }

        @Override String before() {
            return two(seconds() / 60);
        }

        @Override String after() {
            return two(seconds() % 60);
        }

        @Override String says() {
            long s = seconds();
            return "Timer, " + s / 60 + " minutes " + s % 60 + " seconds left";
        }

        /**
         * Clock's button to pause, continue or stop, which is its first, or the other one. With several timers Clock has a
         * single button, which resets them all.
         */
        private Notification.Action action(boolean main) {
            boolean alone = actions != null && actions.length == 1 && !over();
            int i = main || alone ? 0 : 1;
            return main && alone || actions == null || actions.length <= i || actions[i].actionIntent == null ? null : actions[i];
        }

        private boolean minute() {
            return action(false).title.chars().anyMatch(Character::isDigit);
        }

        @Override int right() {
            return action(true) == null ? 0 : over() ? R.drawable.ic_ring_close : paused ? R.drawable.ic_ring_play : R.drawable.ic_ring_pause;
        }

        @Override String rightSays() {
            return action(true).title.toString();
        }

        @Override void pressRight() {
            press(0);
        }

        @Override public String title() {
            return name;
        }

        @Override public String second() {
            if (over()) return "Time is up";
            if (paused) return "Paused";
            return "Ends at " + android.text.format.DateFormat.getTimeFormat(service).format(new java.util.Date(System.currentTimeMillis() + remains()));
        }

        @Override public String value() {
            return before() + ":" + after();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_timer;
        }

        @Override public float progress() {
            return part();
        }

        @Override public int[] buttons() {
            return new int[] {right(), action(false) == null ? 0 : minute() ? R.drawable.ic_ring_minute : R.drawable.ic_ring_reset, 0};
        }

        @Override public int mainButton() {
            return 0;
        }

        @Override public String buttonSays(int i) {
            return action(i == 0).title.toString();
        }

        @Override public void press(int i) {
            Notification.Action a = action(i == 0);
            if (a != null) Ring.this.press(a.actionIntent);
        }

        @Override String app() {
            return CLOCK;
        }

        @Override public long next() {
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

    // ---- What Spotify plays

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::playing;
    private final List<MediaController> players = new ArrayList<>();
    private Music music;
    private boolean watching, arriving;

    private void watchMusic() {
        if (watching) return;
        MediaSessionManager m = service.getSystemService(MediaSessionManager.class);
        ComponentName listener = new ComponentName(service, CodeListener.class);
        try {
            m.addOnActiveSessionsChangedListener(sessions, listener, main);
            watching = true;
            arriving = true;
            playing(m.getActiveSessions(listener));
            arriving = false;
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
        if (all != null) for (MediaController c : all) if (SPOTIFY.equals(c.getPackageName())) players.add(c);
        for (MediaController c : players) c.registerCallback(playback, main);
        musicChanged();
    }

    private final MediaController.Callback playback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) {
            musicChanged();
        }

        @Override public void onMetadataChanged(MediaMetadata m) {
            if (music != null) music.news = true;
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
        List<MediaController> players = service.wants(MUSIC) ? this.players : List.of();
        for (MediaController c : players) {
            if (on == null && plays(c)) on = c;
            if (music != null && c.getSessionToken().equals(music.player.getSessionToken())) same = c;
        }
        if (same != null && plays(same)) on = same;
        for (MediaController c : players) if (on == null && same == null && title(c) != null) same = c;
        if (on == null) on = same;
        if (on == null || title(on) == null) {
            if (music == null) return;
            main.removeCallbacks(music.search);
            // Spotify can start its player anew, above all when it was asleep, and is then away for a moment.
            if (service.wants(MUSIC) && things.contains(music)) {
                if (!music.leaving) removeLater(music, music.starts() ? 8000 : 2000);
                music.leaving = true;
            } else {
                remove(music);
                music = null;
            }
        } else {
            boolean fresh = music == null || !things.contains(music), played = !fresh && music.on;
            if (fresh) music = new Music();
            if (music.leaving) main.removeCallbacksAndMessages(music);
            music.leaving = false;
            music.player = on;
            music.look();
            if (music.on) {
                boolean back = music.quiet;
                main.removeCallbacksAndMessages(music);
                music.quiet = false;
                if (fresh) add(music, arriving ? 0 : 4000); // Relay itself has just started: nothing is new
                else if (back) {
                    if (gone || now == null) now = music;
                    gone = false;
                }
            } else if (fresh) {
                music.quiet = true;
                things.add(music);
                if (now == null) now = music;
            } else if (played || !music.quiet) {
                // Not at once, because between two songs it stops for a moment as well, and it takes a moment to start.
                Music m = music;
                main.postDelayed(() -> {
                    m.quiet = true;
                    if (!open) open(false, 0);
                    update();
                }, m, m.starts() ? 8000 : 700);
            }
            update();
        }
    }

    /** The first time a song plays, its card opens by itself, because nobody would know about the offer that comes with it. */
    private final Runnable introduce = this::introduce;

    private boolean introduces() {
        return music != null && now == music && music.on && large == null && !gone && visible() && !service.prefs().getBoolean("soundShown", false) && music.offer() != null;
    }

    private void introduce() {
        if (!introduces()) return;
        service.prefs().edit().putBoolean("soundShown", true).apply();
        expand();
    }

    private final class Music extends Thing {
        private MediaController player;
        /** Paused, and so not shown until the camera is tapped. */
        private boolean quiet, on;
        /** The player said something about the song: only then can it have another picture. */
        private boolean news;
        private int searches;
        /** Its player is gone, and it will be too unless there is another one soon. */
        private boolean leaving;
        /** When the user last wanted it to play. */
        private long asked;

        /** The user has just pressed play, which can take a while if Spotify was asleep. */
        private boolean starts() {
            return asked != 0 && SystemClock.elapsedRealtime() - asked < 8000;
        }

        private final Runnable search = () -> {
            searches++; // only these count, because Spotify can report a new song thirty times at once
            news = true;
            look();
            if (bar != null) bar.changed();
        };
        /** What the player last said. Asking it again is slow, and gives another copy of the picture each time. */
        private PlaybackState state;
        private String title, artist;
        /** The picture of the song, and of the one before it, which stays for the moment until there is a new one. */
        private Bitmap cover, before;
        private long all;

        void look() {
            MediaMetadata m = player.getMetadata();
            state = player.getPlaybackState();
            on = plays(player);
            lookForHeart();
            String t = Ring.title(player), a = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            boolean same = t != null && t.equals(title) && java.util.Objects.equals(a, artist);
            title = t;
            if (!same) wanted = 0;
            artist = a;
            all = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (!same) {
                if (cover != null) before = cover;
                cover = null;
                searches = 0;
            }
            if (cover != null && !news) return;
            news = false;
            main.removeCallbacks(search);
            Bitmap b = null;
            if (m != null) for (String k : new String[] {MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON})
                if (b == null) b = m.getBitmap(k);
            if (b != null) {
                if (cover == null || !cover.sameAs(b)) cover = b;
                return;
            }
            // Spotify can name a song before it has its picture. Until then, the small one of its notification will do.
            if (cover == null && CodeListener.instance != null) cover = CodeListener.instance.picture(SPOTIFY, title);
            if (searches < 8) main.postDelayed(search, 400L * (searches + 1));
        }

        private boolean on() {
            return on;
        }

        private boolean can(long action) {
            return state != null && (state.getActions() & action) != 0;
        }

        @Override public int color() {
            return GREEN;
        }

        /** Spotify's own button for the user's library, and what the user has just made of it until Spotify says so too. */
        private PlaybackState.CustomAction collect;
        private int liked, wanted;
        private long wantedAt;

        /** Spotify tells whether it has the song only by the picture on that button: a plus, or a tick. */
        private void lookForHeart() {
            collect = null;
            liked = 0;
            if (state == null) return;
            for (PlaybackState.CustomAction i : state.getCustomActions()) {
                String picture = "";
                try {
                    picture = service.getPackageManager().getResourcesForApplication(SPOTIFY).getResourceEntryName(i.getIcon());
                } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
                    // Then the name of the button has to do.
                }
                boolean plus = picture.contains("plus"), tick = picture.contains("check") || picture.contains("heart");
                if (!plus && !tick && !i.getAction().startsWith("ADD_TO")) continue;
                collect = i;
                liked = tick ? 2 : 1;
                if (liked == wanted) wanted = 0;
                return;
            }
        }

        @Override public int heart() {
            if (collect == null) return 0;
            return wanted != 0 && SystemClock.elapsedRealtime() - wantedAt < 4000 ? wanted : liked;
        }

        @Override public void pressHeart() {
            if (collect == null) return;
            wanted = heart() == 2 ? 1 : 2;
            wantedAt = SystemClock.elapsedRealtime();
            player.getTransportControls().sendCustomAction(collect, collect.getExtras());
        }

        /** Where the user sent the song, until the player says where it is. */
        private float sought;
        private long soughtAt;

        @Override public boolean seeks() {
            return can(PlaybackState.ACTION_SEEK_TO) && all > 0;
        }

        @Override public void seek(float part) {
            sought = part * all;
            soughtAt = SystemClock.elapsedRealtime();
            player.getTransportControls().seekTo((long) sought);
        }

        @Override float part() {
            PlaybackState s = state;
            if (s == null || all <= 0) return 1; // not known
            long since = SystemClock.elapsedRealtime() - soughtAt;
            if (soughtAt != 0 && s.getLastPositionUpdateTime() < soughtAt && since < 3000) return Math.max(0, Math.min(1, (sought + (on ? since : 0)) / all));
            float at = s.getPosition();
            if (s.getState() == PlaybackState.STATE_PLAYING) at += (SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed();
            return Math.max(0, Math.min(1, at / all));
        }

        @Override String says() {
            return title() + (on() ? ", playing" : ", paused");
        }

        @Override int left() {
            return on() ? R.drawable.ic_ring_pause : R.drawable.ic_ring_play;
        }

        @Override boolean dances() {
            return moves();
        }

        @Override String leftSays() {
            return on() ? "Pause" : "Play";
        }

        @Override String rightSays() {
            return "Next";
        }

        @Override void pressLeft() {
            if (on()) {
                asked = 0;
                player.getTransportControls().pause();
            } else {
                asked = SystemClock.elapsedRealtime();
                quiet = false; // stays on the screen until it plays
                player.getTransportControls().play();
                main.removeCallbacksAndMessages(this);
                main.postDelayed(() -> { // unless it never does
                    quiet = !on;
                    if (!open) open(false, 0);
                    update();
                }, this, 8000);
            }
        }

        @Override void pressRight() {
            player.getTransportControls().skipToNext();
        }

        @Override String app() {
            return player.getPackageName();
        }

        @Override public String title() {
            return title == null ? "Spotify" : title;
        }

        @Override public String second() {
            return artist == null || artist.isBlank() ? "Spotify" : artist;
        }

        /** How much is left. */
        @Override public String value() {
            return valueAt(part());
        }

        @Override public String valueAt(float part) {
            if (all <= 0) return "";
            long s = Math.round(all * (1 - part) / 1000.0);
            return s / 60 + ":" + two(s % 60);
        }

        @Override public int valueSize() {
            return 16;
        }

        @Override public Bitmap picture() {
            return cover == null && searches < 2 ? before : cover;
        }

        @Override public int icon() {
            return R.drawable.ic_ring_note;
        }

        @Override public String linkSays() {
            return "Open " + title() + " in Spotify";
        }

        /** Opens the page of the song that plays, like Spotify's notification. The link of its session leads to its home page. */
        @Override public void follow() {
            PendingIntent playing = CodeListener.instance == null ? null : CodeListener.instance.link(SPOTIFY);
            if (playing == null) playing = player.getSessionActivity();
            if (playing == null) return;
            try {
                playing.send(service, 0, null, null, null, null, mayOpen());
            } catch (PendingIntent.CanceledException e) {
                Log.i(PhoneLink.TAG, "Spotify took its link back");
            }
        }

        @Override public float progress() {
            return part();
        }

        @Override public float[] notes(float dt) {
            if (!moves()) return null;
            sound.levels(on(), dt);
            return sound.notes();
        }

        /** Until the user has answered once. After that, there is the switch in Relay. */
        @Override public String[] offer() {
            if (!on() || Sound.permitted(service) || !service.wants(MOVES) || service.prefs().getBoolean("soundAsked", false)) return null;
            return new String[] {"Move with the music", "See your song in the ring"};
        }

        @Override public void offer(boolean taken) {
            if (taken) service.startActivity(SoundActivity.intent(service)); // which remembers the answer
            else service.prefs().edit().putBoolean("soundAsked", true).apply();
        }

        @Override public int[] buttons() {
            return new int[] {can(PlaybackState.ACTION_SKIP_TO_PREVIOUS) ? R.drawable.ic_ring_previous : 0, left(), can(PlaybackState.ACTION_SKIP_TO_NEXT) ? R.drawable.ic_ring_next : 0};
        }

        @Override public int mainButton() {
            return 1;
        }

        @Override public String buttonSays(int i) {
            return i == 0 ? "Previous" : i == 1 ? leftSays() : rightSays();
        }

        @Override public void press(int i) {
            if (i == 0) player.getTransportControls().skipToPrevious();
            else if (i == 1) pressLeft();
            else pressRight();
        }

        @Override public long next() {
            return on() && moves() ? 1 : 1000; // the ring moves with the sound
        }
    }

    // ---- What only says something for a moment. What was there before comes back as it was.

    private abstract class Brief extends Thing {
        private final boolean hidden = gone;
    }

    /** Not while the user is in the middle of something, or when nobody would see it. */
    private boolean mayInterrupt() {
        return visible() && large == null && !(open && urgent(now)) && !(now instanceof Voice);
    }

    private void show(Brief b, long millis) {
        add(b, millis);
        end(b, millis + 700);
    }

    private void end(Brief b, long millis) {
        main.removeCallbacksAndMessages(b);
        main.postDelayed(() -> {
            if (onCard == b) end(b, 700);
            else remove(b);
        }, b, millis);
    }

    private <T extends Thing> T find(Class<T> kind) {
        for (Thing t : things) if (kind.isInstance(t)) return kind.cast(t);
        return null;
    }

    private String clock(long millis) {
        return android.text.format.DateFormat.getTimeFormat(service).format(new java.util.Date(millis));
    }

    // ---- The voice, while Keyless listens. There are no words here, only the ring that moves with it.

    void listen() {
        if (!isOn() || !service.wants(VOICE)) return;
        Voice old = find(Voice.class);
        if (old != null) remove(old); // it was still on its way back in
        shrink();
        Voice v = new Voice();
        now = v; // whatever was open closes
        things.add(0, v);
        gone = false;
        open(false, 0);
        update();
    }

    void voice(float loud) {
        Voice v = find(Voice.class);
        if (v != null) v.loud = loud;
    }

    void stopListening() {
        Voice v = find(Voice.class);
        if (v == null) return;
        v.listening = false;
        v.loud = 0;
        update();
    }

    /** The last words are out. Without any, the ring says so in red before it goes. */
    void heard(boolean something) {
        Voice v = find(Voice.class);
        if (v == null) return;
        v.listening = false;
        v.loud = 0;
        v.done = true;
        v.nothing = !something;
        if (!something && bar != null) bar.shake();
        end(v, something ? 0 : 650);
        update();
    }

    private final class Voice extends Brief {
        /** Half as wide as the ring, how much a loud voice adds, and how much of the ring turns until the words are out. */
        private static final float HALF = 1.35f, HIGH = 2.9f, PIECE = 0.28f;
        private final Swell swell = new Swell();
        private boolean listening = true, done, nothing;
        private float loud, piece = 1, spin;

        @Override public int color() {
            return nothing ? RED : WHITE;
        }

        @Override float part() {
            return 1;
        }

        @Override boolean ring(Canvas c, Paint paint, float ring) {
            boolean moves = ValueAnimator.areAnimatorsEnabled();
            // It grows only once the ring has closed over what was there before.
            float dt = swell.step(moves && age() > 0.45f ? loud : 0, SystemClock.uptimeMillis());
            boolean calm = swell.most() < 0.04f, waits = !listening && !done && calm;
            if (!waits && !listening && piece == 1 || listening) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(color());
                c.drawPath(swell.ring(ring, HALF, HIGH), paint);
                paint.setStyle(Paint.Style.STROKE);
                return true;
            }
            piece = done ? Math.min(1, piece + dt * 5) : piece + (PIECE - piece) * (1 - (float) Math.exp(-9 * dt));
            spin += dt * 415 * Math.min(1, (1 - piece) / (1 - PIECE) + 0.2f);
            circle(c, paint, ring, color());
            c.drawArc(-ring, -ring, ring, ring, spin - 90, 360 * piece, false, paint);
            return true;
        }

        @Override String says() {
            return listening ? "Keyless is listening" : nothing ? "Keyless heard nothing" : "Keyless is writing";
        }

        // It has no card.

        @Override public String title() {
            return "Keyless";
        }

        @Override public String second() {
            return says();
        }

        @Override public String value() {
            return "";
        }

        @Override public int icon() {
            return R.drawable.ic_ring_mic;
        }

        @Override public int[] buttons() {
            return new int[3];
        }

        @Override public int mainButton() {
            return -1;
        }

        @Override public String buttonSays(int i) {
            return null;
        }

        @Override public void press(int i) {}

        @Override public long next() {
            return 1;
        }
    }

    // ---- A link, a phone number or an address that was copied, on the Mac or here

    /** How long it is there by itself, and how long a tap on the camera still brings it back. */
    private static final long COPY_LIFE = 8000, COPY_KEPT = 60_000;

    boolean wantsCopies() {
        return isOn() && service.wants(COPIED);
    }

    /** Apps on the phone often copy a whole message, so there it can also be a part of the text. */
    void copied(String text, boolean onMac) {
        Copy old = find(Copy.class);
        if (old != null && onCard != old) remove(old); // it is no longer what was copied last
        Copied what = !wantsCopies() ? null : onMac ? Copied.of(text) : Copied.in(text);
        if (what == null || !mayInterrupt()) return;
        Copy c = new Copy(what, onMac);
        c.wake();
        add(c, COPY_LIFE);
    }

    private final class Copy extends Brief {
        private final Copied what;
        private final boolean onMac;
        private boolean quiet;
        private long until;

        Copy(Copied what, boolean onMac) {
            this.what = what;
            this.onMac = onMac;
        }

        /** It is there for a moment, from now on. */
        void wake() {
            quiet = false;
            until = SystemClock.elapsedRealtime() + COPY_LIFE;
            main.removeCallbacksAndMessages(this);
            main.postDelayed(() -> {
                quiet = true;
                if (now == this && large == null) open(false, 0);
                update();
                forget();
            }, this, COPY_LIFE);
        }

        private void forget() {
            main.postDelayed(() -> {
                if (onCard == this) forget();
                else remove(this);
            }, this, COPY_KEPT);
        }

        @Override public int color() {
            return LILAC;
        }

        @Override float part() {
            return Math.max(0, Math.min(1, (until - SystemClock.elapsedRealtime()) / (float) COPY_LIFE));
        }

        /** On the left, unless there is not enough room for it and more on the right. */
        private boolean onRight() {
            return bar != null && !bar.away && room != null && bar.x - room[0] < 60 * dp && room[1] - bar.x > bar.x - room[0];
        }

        @Override int left() {
            return onRight() ? 0 : icon();
        }

        @Override int right() {
            return onRight() ? icon() : 0;
        }

        @Override String leftSays() {
            return buttonSays(0);
        }

        @Override String rightSays() {
            return buttonSays(0);
        }

        @Override void pressLeft() {
            press(0);
        }

        @Override void pressRight() {
            press(0);
        }

        @Override String says() {
            return (what.kind() == Copied.Kind.LINK ? "Link" : what.kind() == Copied.Kind.NUMBER ? "Phone number" : "Address") + (onMac ? " copied on your computer, " : " copied, ") + title();
        }

        @Override public String title() {
            return what.title();
        }

        @Override public String second() {
            return onMac ? "Copied on your computer" : "Copied just now";
        }

        @Override public String value() {
            return "";
        }

        @Override public int icon() {
            return what.kind() == Copied.Kind.LINK ? R.drawable.ic_ring_link : what.kind() == Copied.Kind.NUMBER ? R.drawable.ic_ring_phone : R.drawable.ic_ring_pin;
        }

        @Override public String linkSays() {
            return buttonSays(0);
        }

        @Override public void follow() {
            press(0);
        }

        @Override public int[] buttons() {
            return switch (what.kind()) {
                case LINK -> new int[] {R.drawable.ic_ring_open, R.drawable.ic_ring_share, 0};
                case NUMBER -> new int[] {R.drawable.ic_ring_phone, R.drawable.ic_ring_message, 0};
                case ADDRESS -> new int[] {R.drawable.ic_ring_way, R.drawable.ic_ring_pin, 0};
            };
        }

        @Override public int mainButton() {
            return 0;
        }

        @Override public String buttonSays(int i) {
            return switch (what.kind()) {
                case LINK -> i == 0 ? "Open the link" : "Share the link";
                case NUMBER -> i == 0 ? "Open the dialer" : "Write a message";
                case ADDRESS -> i == 0 ? "Show the way in Google Maps" : "Show it on the map";
            };
        }

        /** The dialer opens with the number, but only the user can call it. */
        @Override public void press(int i) {
            String v = what.value();
            Intent go = switch (what.kind()) {
                case LINK -> i == 0 ? new Intent(Intent.ACTION_VIEW, Uri.parse(v)).addCategory(Intent.CATEGORY_BROWSABLE)
                        : Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v), null)
                                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {new ComponentName(service, ShareActivity.class)});
                case NUMBER -> i == 0 ? new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", v, null)) : new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", v, null));
                case ADDRESS -> new Intent(Intent.ACTION_VIEW, Uri.parse((i == 0 ? "https://www.google.com/maps/dir/?api=1&destination=" : "geo:0,0?q=") + Uri.encode(v))).setPackage(MAPS);
            };
            remove(this);
            if (!start(go) && what.kind() == Copied.Kind.ADDRESS) start(go.setPackage(null)); // another app for maps, or the browser
        }

        private boolean start(Intent go) {
            try {
                service.startActivity(go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            } catch (android.content.ActivityNotFoundException | SecurityException e) {
                Log.i(PhoneLink.TAG, "no app for what was copied");
                return false;
            }
        }

        @Override public long next() {
            return quiet || onCard == this ? 1000 : 1; // the ring runs down
        }
    }

    // ---- Charging

    private Boolean plugged;
    private int percent;

    void power(boolean in, int level) {
        boolean fresh = in && Boolean.FALSE.equals(plugged);
        plugged = in;
        percent = level;
        Power p = find(Power.class);
        if (!in) remove(p);
        else if (p != null) p.look();
        else if (fresh && isOn() && service.wants(POWER) && mayInterrupt()) show(new Power(), 4500);
        if (bar != null) bar.changed();
    }

    /** The ring fills from the bottom, on both sides at once. */
    private final class Power extends Brief {
        private long full;

        Power() {
            look();
            main.postDelayed(this::look, 1500); // Android needs a moment to know
        }

        void look() {
            long left = service.getSystemService(BatteryManager.class).computeChargeTimeRemaining();
            full = left <= 0 ? 0 : System.currentTimeMillis() + left;
        }

        @Override public int color() {
            return MINT;
        }

        @Override float part() {
            return percent / 100f;
        }

        @Override boolean ring(Canvas c, Paint paint, float ring) {
            float t = Math.max(0, Math.min(1, (age() - 0.25f) / 1.1f)), half = 180 * part() * (1 - (1 - t) * (1 - t) * (1 - t));
            circle(c, paint, ring, color());
            if (half > 0) c.drawArc(-ring, -ring, ring, ring, 90 - half, 2 * half, false, paint);
            return true;
        }

        @Override int sign() {
            return icon();
        }

        @Override String after() {
            return percent + "%";
        }

        @Override String says() {
            return "Charging, " + percent + " percent";
        }

        @Override public String title() {
            return percent >= 100 ? "Fully charged" : "Charging";
        }

        @Override public String second() {
            return percent >= 100 || full == 0 ? "Plugged in" : "Full at " + clock(full);
        }

        @Override public String value() {
            return after();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_bolt;
        }

        @Override public float progress() {
            return part();
        }

        @Override public int[] buttons() {
            return new int[3];
        }

        @Override public int mainButton() {
            return -1;
        }

        @Override public String buttonSays(int i) {
            return null;
        }

        @Override public void press(int i) {}

        @Override public long next() {
            return age() < 1.5f ? 1 : 1000;
        }
    }

    // ---- Earbuds and headphones, when they connect

    private static final String BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private boolean watchingBuds;
    private String newest;
    private long newestAt;

    private void watchBuds() {
        if (watchingBuds) return;
        IntentFilter f = new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothLeAudio.ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED);
        f.addAction(BATTERY);
        service.registerReceiver(buds, f, Old.TWELVE ? 0 : Context.RECEIVER_EXPORTED); // only Android itself can send these
        watchingBuds = true;
    }

    private void forgetBuds() {
        if (watchingBuds) service.unregisterReceiver(buds);
        watchingBuds = false;
    }

    private final BroadcastReceiver buds = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            BluetoothDevice d = Old.parcelable(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            Buds b = find(Buds.class);
            if (d == null) return;
            if (BATTERY.equals(i.getAction())) {
                if (b != null && b.device.equals(d)) b.look();
                if (bar != null) bar.changed();
                return;
            }
            int state = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            if (state == BluetoothProfile.STATE_DISCONNECTED && b != null && b.device.equals(d)) remove(b);
            if (state != BluetoothProfile.STATE_CONNECTED || !worn(d)) return;
            // Some connect in two ways, one after the other.
            long t = SystemClock.elapsedRealtime();
            if (d.getAddress().equals(newest) && t - newestAt < 10_000) return;
            newest = d.getAddress();
            newestAt = t;
            connected(d, 0);
        }
    };

    /** On the ears, and not a speaker or a car. */
    private static boolean worn(BluetoothDevice d) {
        BluetoothClass c = d.getBluetoothClass();
        return c != null && List.of(BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET, BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE).contains(c.getDeviceClass());
    }

    /** They say how full they are a moment after they connect, or never. */
    private void connected(BluetoothDevice d, int tries) {
        if (!isOn() || !service.wants(BUDS)) return;
        if (battery(d) < 0 && tries < 6) main.postDelayed(() -> connected(d, tries + 1), 400);
        else if (find(Buds.class) == null && mayInterrupt()) show(new Buds(d), 4500);
    }

    /** From 0 to 100, or less than 0 if it is not known. Android has this only for its own apps to see, but lets others ask. */
    private static int battery(BluetoothDevice d) {
        try {
            return (int) BluetoothDevice.class.getMethod("getBatteryLevel").invoke(d);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /** Two dots come in from the sides and close the ring. */
    private final class Buds extends Brief {
        private static final float COME = 0.55f;
        private final BluetoothDevice device;
        private final String name;
        private int level;

        Buds(BluetoothDevice d) {
            device = d;
            String s = d.getAlias();
            name = s == null || s.isBlank() ? "Earbuds" : s;
            look();
        }

        void look() {
            level = battery(device);
        }

        @Override public int color() {
            return WHITE;
        }

        @Override float part() {
            return level < 0 ? 1 : level / 100f;
        }

        @Override boolean ready() {
            return age() > COME + 0.05f;
        }

        @Override boolean ring(Canvas c, Paint paint, float ring) {
            float in = Math.min(1, age() / COME), on = Math.max(0, Math.min(1, (age() - COME) / 0.7f));
            circle(c, paint, ring, color());
            if (in < 1) {
                float away = ring + (70 - ring) * (1 - in) * (1 - in) * (1 - in);
                paint.setStyle(Paint.Style.FILL);
                for (int way = -1; way < 2; way += 2) {
                    paint.setColor(0xFF000000); // also seen on a white app
                    c.drawCircle(way * away, 0, 6.5f, paint);
                    paint.setColor(color());
                    c.drawCircle(way * away, 0, 4.5f, paint);
                }
                paint.setStyle(Paint.Style.STROKE);
                return true;
            }
            // From where each one arrived, both ways, until the ring is as full as they are.
            float grown = 1 - (1 - on) * (1 - on) * (1 - on), end = 360 * part();
            for (int from = 0; from <= 180; from += 180) {
                float a = 90 * (1 - grown) + from, b = Math.min(end, from + 90 + 90 * grown);
                if (b > a) c.drawArc(-ring, -ring, ring, ring, a - 90, b - a, false, paint);
            }
            return true;
        }

        @Override int sign() {
            return icon();
        }

        @Override String after() {
            return level < 0 ? null : level + "%";
        }

        @Override String says() {
            return name + " connected" + (level < 0 ? "" : ", " + level + " percent");
        }

        @Override public String title() {
            return name;
        }

        @Override public String second() {
            return "Connected";
        }

        @Override public String value() {
            return level < 0 ? "" : after();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_buds;
        }

        @Override public float progress() {
            return level < 0 ? -1 : part();
        }

        @Override public int[] buttons() {
            return new int[3];
        }

        @Override public int mainButton() {
            return -1;
        }

        @Override public String buttonSays(int i) {
            return null;
        }

        @Override public void press(int i) {}

        @Override public long next() {
            return age() < 1.5f ? 1 : 1000;
        }
    }

    // ---- The flashlight, while it is on

    private boolean watchingTorch;

    private void watchTorch() {
        forgetTorch();
        if (!isOn() || !service.wants(TORCH)) return;
        service.getSystemService(CameraManager.class).registerTorchCallback(light, main);
        watchingTorch = true;
    }

    private void forgetTorch() {
        if (watchingTorch) service.getSystemService(CameraManager.class).unregisterTorchCallback(light);
        watchingTorch = false;
        remove(find(Torch.class));
    }

    private final CameraManager.TorchCallback light = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String camera, boolean on) {
            Torch t = find(Torch.class);
            if (!on && t != null && t.camera.equals(camera)) remove(t);
            if (on && t == null) add(new Torch(camera), 4000);
        }

        @Override public void onTorchStrengthLevelChanged(String camera, int level) {
            Torch t = find(Torch.class);
            if (t != null && t.camera.equals(camera)) t.strength = level;
            if (bar != null) bar.changed();
        }
    };

    /** The brighter it is, the thicker the ring. */
    private final class Torch extends Thing {
        private final String camera;
        private final CameraManager cameras = service.getSystemService(CameraManager.class);
        private final long since = SystemClock.elapsedRealtime();
        /** From 1 to `most`; not every phone can do more than on and off. */
        private int strength = 1, most = 1;

        Torch(String camera) {
            this.camera = camera;
            try {
                Integer n = Old.TWELVE ? null : cameras.getCameraCharacteristics(camera).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                most = n == null ? 1 : n;
                strength = most > 1 ? cameras.getTorchStrengthLevel(camera) : 1;
            } catch (CameraAccessException | RuntimeException e) {
                Log.i(PhoneLink.TAG, "no strength of the flashlight: " + e);
            }
        }

        @Override public int color() {
            return LIGHT;
        }

        @Override float part() {
            return Math.max(0, Math.min(1, strength / (float) most));
        }

        @Override boolean ring(Canvas c, Paint paint, float ring) {
            paint.setStrokeWidth(1.4f + 3 * part());
            paint.setColor(color());
            c.drawCircle(0, 0, ring, paint);
            return true;
        }

        @Override int sign() {
            return icon();
        }

        @Override String after() {
            return most > 1 ? Math.round(100 * part()) + "%" : "On";
        }

        @Override String says() {
            return "Flashlight on";
        }

        @Override public String title() {
            return "Flashlight";
        }

        @Override public String second() {
            long m = (SystemClock.elapsedRealtime() - since) / 60_000;
            return m < 1 ? "Just turned on" : m < 60 ? "On for " + m + " min" : "On for " + m / 60 + " h " + m % 60 + " min";
        }

        @Override public String value() {
            return after();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_torch;
        }

        @Override public float level() {
            return most > 1 ? part() : -1;
        }

        @Override public void level(float part) {
            int want = Math.max(1, Math.round(part * most));
            if (want == strength) return;
            strength = want;
            try {
                cameras.turnOnTorchWithStrengthLevel(camera, want);
            } catch (CameraAccessException | RuntimeException e) {
                Log.i(PhoneLink.TAG, "the flashlight did not change: " + e);
            }
        }

        @Override public int[] buttons() {
            return new int[] {R.drawable.ic_ring_power, 0, 0};
        }

        @Override public int mainButton() {
            return 0;
        }

        @Override public String buttonSays(int i) {
            return "Turn off";
        }

        @Override public void press(int i) {
            try {
                cameras.setTorchMode(camera, false);
            } catch (CameraAccessException | RuntimeException e) {
                Log.i(PhoneLink.TAG, "the flashlight stayed on: " + e);
            }
        }
    }

    /** The grey ring under what a thing draws, with the paint then ready for its colour. */
    private static void circle(Canvas c, Paint paint, float ring, int color) {
        paint.setStrokeWidth(2.6f);
        paint.setColor(TRACK);
        c.drawCircle(0, 0, ring, paint);
        paint.setStrokeWidth(2.8f);
        paint.setColor(color);
    }

    // ---- Directions from Maps, and food, parcels and rides on their way. Both come from what these apps show in the notifications.

    static final String MAPS = "com.google.android.apps.maps";
    /** The apps that bring something, and what they are called. */
    static final Map<String, String> BRING = Map.of("com.ubercab", "Uber", "com.pathao.user", "Pathao",
            "com.global.foodpanda.android", "foodpanda", "com.foodiBd", "Foodi");

    /** Whether Relay looks into the notifications of this app. */
    static boolean reads(String app) {
        return CLOCK.equals(app) || MAPS.equals(app) || BRING.containsKey(app);
    }

    void noticed(StatusBarNotification n) {
        if (CLOCK.equals(n.getPackageName())) timer(n);
        else if (isOn() && MAPS.equals(n.getPackageName()) && service.wants(ROUTES)) route(n);
        else if (isOn() && BRING.containsKey(n.getPackageName()) && service.wants(RIDES)) ride(n);
    }

    void noticeGone(StatusBarNotification n) {
        for (Thing t : new ArrayList<>(things))
            if (t instanceof Timer i && i.key.equals(n.getKey()) || t instanceof Posted p && p.key.equals(n.getKey())) remove(t);
    }

    private static String text(Notification n, String key) {
        CharSequence s = n.extras.getCharSequence(key);
        return s == null || s.toString().isBlank() ? null : s.toString().trim();
    }

    /** Follows a notification. A tap on the card opens what a tap on that would. */
    private abstract class Posted extends Thing {
        final String key, app;
        Notification notice;

        Posted(StatusBarNotification n) {
            key = n.getKey();
            app = n.getPackageName();
            notice = n.getNotification();
        }

        @Override String app() {
            return app;
        }

        @Override int sign() {
            return onBar() && after() != null ? 0 : icon();
        }

        /** Android shows its icon next to the clock already, as it does with what goes on live. */
        boolean onBar() {
            return (notice.flags & Notification.FLAG_PROMOTED_ONGOING) != 0;
        }

        /** Its words go where they fit, also without the icon. */
        @Override boolean loose() {
            return true;
        }

        @Override public void follow() {
            PendingIntent i = notice.contentIntent;
            if (i == null) return;
            try {
                i.send(service, 0, null, null, null, null, mayOpen());
            } catch (PendingIntent.CanceledException e) {
                Log.i(PhoneLink.TAG, "the app took its link back");
            }
        }
    }

    /** Since Android 14, whoever follows a link has to say that it may open an app. */
    private static android.os.Bundle mayOpen() {
        return Build.VERSION.SDK_INT < 34 ? null : ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
    }

    private void route(StatusBarNotification posted) {
        Notification n = posted.getNotification();
        Route r = find(Route.class);
        String says = text(n, Notification.EXTRA_TITLE);
        // Before the first direction, Maps only says that it starts.
        if (says == null || n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) <= 0) return;
        if (r != null && !r.key.equals(posted.getKey())) {
            remove(r);
            r = null;
        }
        boolean fresh = r == null;
        if (fresh) r = new Route(posted);
        String before = r.what + r.street;
        r.read(n);
        boolean turned = !before.equals(r.what + r.street), near = r.metres >= 0 && r.metres <= 100 && !r.told;
        if (turned) r.told = false;
        if (fresh) add(r, 4000);
        else if ((turned || near) && large == null && !service.inFront(MAPS) && !(open && urgent(now))) {
            // Right before a turn, and after it with the next one.
            now = r;
            gone = false;
            update();
            open(true, near ? 7000 : 4000);
        }
        if (near) r.told = true;
        if (bar != null) bar.changed();
    }

    private final class Route extends Posted {
        private String what = "", street, far;
        private float metres, left, part;
        /** How far the turn was when Maps first spoke of it. */
        private float from;
        /** It has come out for the turn that is near. */
        private boolean told;
        /** The user has closed it; then it only comes out for the turns. */
        private boolean closed;
        private String arrive;
        private Drawable arrow;

        Route(StatusBarNotification n) {
            super(n);
        }

        void read(Notification n) {
            notice = n;
            String title = text(n, Notification.EXTRA_TITLE), sub = text(n, Notification.EXTRA_SUB_TEXT);
            far = Trip.distance(text(n, "android.shortCriticalText"));
            if (far == null) far = Trip.distance(title);
            metres = Trip.metres(far);
            String[] two = Trip.direction(title);
            if (!what.equals(two[0]) || !java.util.Objects.equals(street, two[1])) from = 0;
            from = Math.max(from, metres);
            what = two[0];
            street = two[1];
            arrive = sub == null ? null : sub;
            float all = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX), done = n.extras.getInt(Notification.EXTRA_PROGRESS);
            part = Math.max(0, Math.min(1, done / all));
            left = all - done;
            arrow = n.getLargeIcon() == null ? null : n.getLargeIcon().loadDrawable(service);
            if (arrow != null) arrow = arrow.mutate();
        }

        @Override public int color() {
            return CYAN;
        }

        /** The way to the next turn, always with a little of its colour; the card has the whole way. */
        @Override float part() {
            return metres < 0 || from <= 0 ? Math.max(0.06f, part) : Math.max(0.06f, 1 - metres / from);
        }

        /** Before the first turn Maps names no distance. Without the arrow there would be nothing then. */
        @Override String after() {
            if (far != null || !onBar()) return far;
            int minutes = minutes();
            return minutes < 0 ? null : minutes < 60 ? minutes + " min" : Math.round(minutes / 60f) + " h";
        }

        /** Until it arrives, or -1. */
        private int minutes() {
            java.time.LocalTime t = java.time.LocalTime.now();
            int minutes = Trip.until(Trip.clock(arrive), t.getHour() * 60 + t.getMinute());
            return minutes > 20 * 60 ? -1 : minutes;
        }

        @Override String says() {
            return (far == null ? "" : "In " + far + ", ") + what + (street == null ? "" : " onto " + street);
        }

        @Override public String title() {
            return what;
        }

        @Override public String second() {
            return street == null ? "Google Maps" : street;
        }

        @Override public String value() {
            return far == null ? "" : far;
        }

        @Override public int icon() {
            return R.drawable.ic_ring_straight;
        }

        @Override public Drawable drawing() {
            return arrow;
        }

        @Override public float progress() {
            return part;
        }

        @Override public String[] foot() {
            int minutes = minutes();
            String way = Trip.length(left) + " left";
            return new String[] {arrive, minutes < 0 ? way : Trip.time(minutes) + ", " + way};
        }

        /** Maps has a single button there, which ends the directions. */
        private PendingIntent end() {
            return notice.actions == null || notice.actions.length == 0 ? null : notice.actions[notice.actions.length - 1].actionIntent;
        }

        @Override public int[] buttons() {
            return new int[] {end() == null ? 0 : R.drawable.ic_ring_close, 0, 0};
        }

        @Override public int mainButton() {
            return -1;
        }

        @Override public String buttonSays(int i) {
            return "End the directions";
        }

        @Override public void press(int i) {
            if (end() != null) Ring.this.press(end());
        }

        @Override public String linkSays() {
            return "Open Google Maps";
        }
    }

    private void ride(StatusBarNotification posted) {
        Notification n = posted.getNotification();
        Ride r = null;
        for (Thing t : things) if (t instanceof Ride i && i.key.equals(posted.getKey())) r = i;
        boolean fresh = r == null;
        if (fresh) r = new Ride(posted);
        String before = r.title;
        // Offers and the like do not stay, and have neither a time nor a progress.
        if ((n.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_GROUP_SUMMARY)) != Notification.FLAG_ONGOING_EVENT || !r.read(n)) {
            if (!fresh) remove(r);
            return;
        }
        if (fresh) add(r, 4000);
        else if (!r.title.equals(before) && large == null && !gone && !(open && urgent(now)) && !service.inFront(r.app)) {
            now = r; // the next step
            open(true, 4000);
        }
        if (bar != null) bar.changed();
    }

    /** The ring has as many parts as the way of the order has steps, if the app says so. */
    private final class Ride extends Posted {
        private String title = "", minutes;
        /** From 0 to 1, or -1. */
        private float part;
        private int steps;

        Ride(StatusBarNotification n) {
            super(n);
        }

        boolean read(Notification n) {
            notice = n;
            String t = text(n, Notification.EXTRA_TITLE), more = text(n, Notification.EXTRA_TEXT);
            minutes = null;
            for (String s : new String[] {text(n, "android.shortCriticalText"), t, more, text(n, Notification.EXTRA_SUB_TEXT)})
                if (minutes == null) minutes = Trip.minutes(s);
            title = t != null ? t : more != null ? more : BRING.get(app);
            int all = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX), done = n.extras.getInt(Notification.EXTRA_PROGRESS);
            boolean known = !n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE);
            steps = 0;
            ArrayList<Bundle> parts = Old.parcelables(n.extras, "android.progressSegments", Bundle.class);
            if (parts != null && !parts.isEmpty()) {
                all = 0;
                for (Bundle b : parts) all += b.getInt("length");
            }
            part = known && all > 0 ? Math.max(0, Math.min(1, done / (float) all)) : -1;
            if (part >= 0 && parts != null && parts.size() > 1 && parts.size() <= 6) {
                // Every step is drawn equally long, however long it takes.
                steps = parts.size();
                float at = 0;
                for (Bundle b : parts) {
                    float one = Math.max(1, b.getInt("length"));
                    at += Math.max(0, Math.min(1, done / one));
                    done -= (int) one;
                }
                part = at / steps;
            }
            return minutes != null || part >= 0;
        }

        @Override public int color() {
            return ORANGE;
        }

        @Override float part() {
            return part < 0 ? 1 : part;
        }

        @Override boolean ring(Canvas c, Paint paint, float ring) {
            if (steps < 2) return false;
            float one = 360f / steps, gap = 9.4f, at = part * steps;
            for (int i = 0; i < steps; i++) {
                float from = -90 + i * one + gap, whole = one - 2 * gap, on = Math.max(0, Math.min(1, at - i));
                paint.setStrokeWidth(2.6f);
                paint.setColor(TRACK);
                c.drawArc(-ring, -ring, ring, ring, from, whole, false, paint);
                if (on == 0) continue;
                paint.setStrokeWidth(on < 1 && open ? 2.8f + 0.7f * (float) Math.sin(age() * 3) : 2.8f);
                paint.setColor(color());
                c.drawArc(-ring, -ring, ring, ring, from, whole * on, false, paint);
            }
            return true;
        }

        @Override String after() {
            return minutes;
        }

        @Override String says() {
            return BRING.get(app) + ", " + title + (minutes == null ? "" : ", " + minutes);
        }

        @Override public String title() {
            return title;
        }

        @Override public String second() {
            return BRING.get(app);
        }

        @Override public String value() {
            return minutes == null ? "" : minutes;
        }

        @Override public int icon() {
            return app.equals("com.ubercab") ? R.drawable.ic_ring_car : R.drawable.ic_ring_scooter;
        }

        @Override public float progress() {
            return part;
        }

        @Override public int steps() {
            return steps;
        }

        @Override public int[] buttons() {
            return new int[3];
        }

        @Override public int mainButton() {
            return -1;
        }

        @Override public String buttonSays(int i) {
            return null;
        }

        @Override public void press(int i) {}

        @Override public String linkSays() {
            return "Open " + BRING.get(app);
        }

        @Override public long next() {
            return steps > 1 && open ? 1 : 1000; // the step it is at breathes, but only while it is open
        }
    }

    // ---- Files whose card was put away, in both directions

    void file(Files.Item f, boolean incoming) {
        boolean hidden = false;
        for (Thing t : new ArrayList<>(things)) if (t instanceof Moving m && m.incoming == incoming) {
            hidden = gone; // one more of the files the user has swiped away
            remove(m);
        }
        add(new Moving(f, incoming), hidden ? 0 : 5000);
        if (hidden) {
            gone = true;
            update();
        }
    }

    /** With `see`, there is something to open. */
    void fileDone(Files.Item f, Runnable see, Runnable folder) {
        Moving m = moving(f);
        if (m == null) return;
        m.done = true;
        m.see = see;
        m.folder = folder;
        if (!gone) now = m;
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
        private Runnable see, folder;

        Moving(Files.Item file, boolean incoming) {
            this.file = file;
            this.incoming = incoming;
        }

        @Override public int color() {
            return WHITE;
        }

        // Its card is the one of Files, not this one.

        @Override public String title() {
            return file.name;
        }

        @Override public String second() {
            return "";
        }

        @Override public String value() {
            return before();
        }

        @Override public int icon() {
            return R.drawable.ic_ring_open;
        }

        @Override public int[] buttons() {
            return new int[3];
        }

        @Override public int mainButton() {
            return 0;
        }

        @Override public String buttonSays(int i) {
            return null;
        }

        @Override public void press(int i) {}

        @Override float part() {
            return done ? 1 : file.size == 0 ? 0 : Math.min(1, file.moved / (float) file.size);
        }

        @Override String before() {
            return done ? incoming ? "Saved" : "Sent" : (int) (part() * 100) + "%";
        }

        @Override String says() {
            return file.name + (done ? incoming ? ", saved" : ", sent" : ", " + (int) (part() * 100) + " percent");
        }

        @Override int right() {
            return !done ? R.drawable.ic_ring_close : see == null ? 0 : R.drawable.ic_ring_open;
        }

        @Override String rightSays() {
            return done ? "Open" : "Cancel";
        }

        @Override void pressRight() {
            if (!done) {
                service.files.cancel(file);
                return;
            }
            see.run();
            remove(this);
        }

        @Override public long next() {
            return done ? 60_000 : 200;
        }
    }

    // ---- What it looks like. All distances are in dp, seen from the middle of the camera.

    /** A small ring with music that isn't there, for the card that offers it. `t` is in seconds. */
    static void demo(Canvas c, Paint paint, Path path, float t, int color) {
        float[] notes = new float[Bar.WAVES.length];
        for (int g = 0; g < notes.length; g++) {
            // A beat every half second: the low notes on it, the high ones between two.
            float since = (t * 2 + g * 0.37f) % 1;
            notes[g] = Math.min(1, since / 0.12f) * (float) Math.exp(-2.6f * since) * (0.75f + 0.25f * (float) Math.sin(t * 1.9f + g));
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        // As with a song: its colour as far as it has played, and grey for the rest.
        int played = Math.round(180 * (0.55f + t / 60 % 0.4f));
        for (int half = 0; half < 2; half++) {
            path.rewind();
            for (int i = half == 0 ? played : 0; i <= (half == 0 ? 180 : played); i++) {
                double at = Math.PI * 2 * i / 180, r = 14 + 0.8f * notes[0];
                for (int g = 0; g < notes.length; g++) r += notes[g] * Bar.HIGH[g] * Math.sin(Bar.WAVES[g] * at + t * Bar.TURN[g]);
                float x = (float) (r * Math.sin(at)), y = (float) (-r * Math.cos(at));
                if (path.isEmpty()) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            paint.setStrokeWidth(half == 0 ? 2.4f : 2.7f);
            paint.setColor(half == 0 ? TRACK : color);
            c.drawPath(path, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private final class Bar extends View {
        /** Half as high as the narrow part; the radius of the curves into it; of a button, and of the black around it. */
        private static final float NARROW = 12.5f, CURVE = 6, BUTTON = 13, AROUND = 16;
        /** Where the words start, and how far a finger may be from the camera to mean it. */
        private static final float WORDS = 25, REACH = 26, SIGN = 34;
        /** For each group of notes, how many waves it makes around the ring, how fast they turn, and how high they can get. */
        /** Where a button is; and the lines that move with the sound in its place: from one to the next, how thick, and how long at rest and at most. */
        private static final float PLACE = 42.5f, NEXT = 3.2f, THICK = 1.8f, SHORT = 3, LONG = 17;
        private static final int[] WAVES = {7, 9, 11, 14, 18};
        private static final float[] TURN = {0.9f, -1.3f, 1.7f, -2.1f, 2.6f}, HIGH = {1.7f, 1, 0.7f, 0.45f, 0.3f};

        /** One of the two sides: how far out its end is, how fast it moves, and where it should be. */
        private final class Side {
            float out, speed, to, end, narrow = NARROW;
            boolean back;

            /** Where the end belongs for these contents. */
            void fit(float words, boolean button, boolean sign) {
                end = button ? AROUND : NARROW;
                to = sign && !button ? SIGN : button ? words > 0 ? WORDS + words + 7 + BUTTON : PLACE : words > 0 ? WORDS + words + 7.5f - NARROW : 0;
            }

            /** Out with a small bounce, and back in as softly. Returns whether it has just run into the camera. */
            boolean step(float goal, float dt) {
                back = goal == 0;
                float fast = speed, was = out;
                for (int i = 0; i < 4; i++) {
                    speed += ((goal - out) * (back ? 150 : 300) - speed * (back ? 19 : 25)) * dt / 4;
                    out += speed * dt / 4;
                }
                boolean hit = back && was > 0 && out <= 0 && fast < -20;
                if (out < 0 || Math.abs(goal - out) < 0.05f && Math.abs(speed) < 0.5f) {
                    out = Math.max(0, Math.abs(goal - out) < 0.05f ? goal : 0);
                    speed = 0;
                }
                return hit;
            }

            /** Where its contents are: in the drop they stay in their place, and it opens around them. */
            float at() {
                return away ? to - closer : out;
            }

            /** How well its contents can be seen. */
            float seen() {
                if (away) return to == 0 ? 0 : Math.max(0, Math.min(1, (drop - 0.78f) / 0.2f)); // only once they fit into it
                return to == 0 ? 0 : Math.max(0, Math.min(1, back ? (out / to - 0.45f) / 0.45f : (out / to - 0.6f) / 0.35f));
            }
        }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        private final Path shape = new Path(), wave = new Path();
        /** The middle of the camera in pixels, and its radius. */
        private float x, y, hole;
        private float ring, width;
        private boolean away;
        /** The black around the ring, which needs more room while the ring moves with the sound. */
        private float body, turns, small = 1;
        /** The words are on the left of the camera, and the sign on its right. */
        private boolean turned, flipped;
        /** How high each of the lines is, from 0 to 1. */
        private final float[] line = new float[7];
        private final Side a = new Side(), b = new Side();
        /** Beside a camera in a corner: how far the drop is on its way to its place, from 0 to 1, and how fast it moves. */
        private float drop, hurry;
        /** The two ends of the drop, as if the camera were in it; how much closer its two sides are then; and its middle on the screen. */
        private float from, until, closer, middle;
        /** What is drawn: the thing before, until it has gone back into the camera. */
        private Thing shown;
        /** What the ring showed before, while the new one goes around it; and how far that is, from 0 to 1. */
        private Thing old;
        private float change;
        private final Path slice = new Path();
        /** How full the ring is drawn, and the last waves of the music. */
        private float full;
        private float[] calm;
        /** 0 while it is hidden, 1 while there is a ring; and how fast that changes. */
        private float there, speed;
        /** How far it is on its way into the camera, from 0 to 1, or -1. */
        private float gulp = -1;
        /** How far the finger has pulled the ring to the side, and how fast it swings back. */
        private float aside, swing;
        /** The phone's own bar, which is missing in full screen; its height. */
        private boolean barThere;
        private int barHeight;
        private long last;
        private Region touchable;

        Bar() {
            super(service);
            findCamera();
            shown = now;
            full = now == null ? 0 : now.part();
            text.setTypeface(Typeface.create("variable-title-medium", Typeface.NORMAL));
            text.setFontFeatureSettings("tnum");
            text.setTextSize(15);
            text.setColor(0xFFFFFFFF);
        }

        /** Beside a camera in a corner there is no room, so what it shows goes to the free part of the phone's bar. */
        private void findCamera() {
            Hole h = camera();
            width = service.getResources().getDisplayMetrics().widthPixels;
            x = h.x();
            y = h.y();
            hole = h.r() / dp;
            ring = hole + 3.5f;
            body = ring + 3.6f;
            away = Math.min(x, width - x) < 110 * dp;
        }

        /** It takes touches only where there is something. */
        WindowManager.LayoutParams place() {
            return layer(Math.round(y + 28 * dp));
        }

        /** Another screen of a phone that folds, or another resolution. */
        @Override protected void onConfigurationChanged(Configuration c) {
            super.onConfigurationChanged(c);
            float was = x, high = y;
            findCamera();
            if (was == x && high == y || !isAttachedToWindow()) return;
            a.out = b.out = drop = 0;
            room = service.barRoom();
            windows.updateViewLayout(this, place());
            touchable = null;
            changed();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            touchable = null;
            changed();
        }

        /**
         * Whether the phone's bar is there, or an app fills the whole screen and needs its top for itself. Android does not
         * tell this to a window above the bar, so it is asked now and then, for as long as there is something to swipe.
         */
        private final Runnable lookAtBar = new Runnable() {
            @Override public void run() {
                removeCallbacks(this);
                if (now == null || asleep()) {
                    looking = false;
                    return;
                }
                WindowInsets i = windows.getMaximumWindowMetrics().getWindowInsets();
                boolean was = barThere;
                barThere = i.isVisible(WindowInsets.Type.statusBars());
                barHeight = i.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
                looking = true;
                if (covered != 0 && SystemClock.uptimeMillis() - covered > 700 && !service.notificationsOpen()) {
                    covered = 0;
                    main.post(Ring.this::update);
                }
                // What stays there makes room for new icons.
                if (open && stays(now)) {
                    int[] free = service.barRoom();
                    if (free != null && !java.util.Arrays.equals(free, room)) {
                        room = free;
                        changed();
                    }
                }
                postDelayed(this, covered != 0 ? 400 : 1500);
                if (was != barThere) changed();
            }
        };
        private boolean looking;

        /** Whether the last thing is still on its way back into the camera. */
        boolean leaving() {
            return there > 0 || a.out > 0 || b.out > 0;
        }

        void changed() {
            if (now != null) setContentDescription(now.says());
            if (!looking && isAttachedToWindow()) lookAtBar.run();
            measure();
            // The camera itself takes touches while there is anything, also when it is hidden: a tap or a swipe brings it
            // back. The rest of the phone's bar takes swipes, but not for music that is only paused.
            float left = REACH, right = REACH;
            if (open && now != null) {
                left = Math.max(left, a.to + a.end + 6);
                right = Math.max(right, b.to + b.end + 6);
            }
            if (away) left = right = REACH;
            Region r = now == null ? new Region() : new Region(Math.round(x - left * dp), 0, Math.round(x + right * dp), Math.round(y + REACH * dp));
            if (away && open && now != null && a.to + b.to > 0) {
                float half = ((until - from) / 2 + 6) * dp;
                r.op(Math.round(middle - half), 0, Math.round(middle + half), Math.round(y + REACH * dp), Region.Op.UNION);
            }
            if (now != null && barThere && !asleep()) r.op(0, 0, 10_000, barHeight, Region.Op.UNION);
            if (Old.TWELVE && !r.equals(touchable)) {
                touchable = r;
                main.post(() -> takeTouches(r));
            } else if (!Old.TWELVE && getRootSurfaceControl() != null && !r.equals(touchable)) getRootSurfaceControl().setTouchableRegion(touchable = r);
            invalidate();
        }

        private float wide(String s) {
            return s == null ? 0 : text.measureText(s);
        }

        /** The buttons as they are drawn: the only one goes to the left where icons are in its way on the right. */
        private int left() {
            return flipped ? shown.right() : shown.left();
        }

        private int right() {
            return flipped ? 0 : shown.right();
        }

        /** Makes room for what `shown` has on its two sides. */
        private void measure() {
            if (shown == null || shown != now) return;
            if (away) {
                apart();
                return;
            }
            if (shown.loose()) {
                boolean sign = shown.sign() != 0;
                // The words go where they fit, and get a little smaller where they do not.
                float words = wide(shown.after()), need = WORDS + words + 7.5f + 3;
                float left = room == null ? 100 : (x - room[0]) / dp, right = room == null ? 100 : (room[1] - x) / dp;
                if (a.out < 3 && b.out < 3) turned = need > right && left > right && (!sign || right > SIGN + NARROW + 3);
                small = words == 0 ? 1 : Math.max(0.75f, Math.min(1, 1 - (need - (turned ? left : right)) / words));
                // What stays there must not cover an icon.
                if (stays(shown) && WORDS + words * small + 7.5f > (turned ? left : right) + 1) words = 0;
                (turned ? b : a).fit(0, false, sign);
                (turned ? a : b).fit(words * small, false, false);
                return;
            }
            small = 1;
            turned = false;
            float first = WORDS + wide(shown.before()), second = WORDS + wide(shown.after()), button = 7 + BUTTON + AROUND + 2;
            if (a.out < 3 && b.out < 3) flipped = room != null && shown.left() == 0 && shown.right() != 0 && shown.after() != null
                    && second + button > (room[1] - x) / dp && first + button <= (x - room[0]) / dp;
            a.fit(wide(shown.before()), left() != 0, false);
            if (shown.dances()) {
                // The place of a button; where the icons begin before its end, all there is up to them, or nothing.
                float from = ring + 2.2f, free = room == null ? 100 : (room[1] - x) / dp - 0.5f, middle = Math.min(PLACE, (from + free) / 2);
                b.end = Math.min(AROUND, free - middle);
                b.to = middle;
                if (b.end < 10.5f) b.fit(0, false, false);
            } else b.fit(wide(shown.after()), right() != 0, false);
            if (shown instanceof Copy && room != null) { // closer to the camera where an icon would be under it, or not at all
                Side s = left() != 0 ? a : b;
                float free = (s == a ? x - room[0] : room[1] - x) / dp - 0.5f - s.end;
                if (free < ring + 2.2f + AROUND) s.fit(0, false, false);
                else s.to = Math.min(s.to, free);
            }
        }

        /** The same for the drop, which has no camera between its two sides. */
        private void apart() {
            turned = flipped = false;
            // Without a way to ask, there is a clock on the left and some icons on the right.
            float start = room != null ? room[0] : (x < width / 2 ? 110 : 80) * dp, stop = room != null ? room[1] : width - (x < width / 2 ? 90 : 120) * dp;
            if (x < width / 2) start = Math.max(start, x + (body + 4) * dp);
            else stop = Math.min(stop, x - (body + 4) * dp);
            float free = (stop - start) / dp - 6;
            small = 1;
            for (int i = 0; i < 2; i++) { // again if the words have to get smaller
                if (shown.loose()) {
                    a.fit(0, false, shown.sign() != 0);
                    b.fit(wide(shown.after()) * small, false, false);
                } else {
                    a.fit(wide(shown.before()) * small, shown.left() != 0, false);
                    b.fit(wide(shown.after()) * small, shown.right() != 0 || shown.dances(), false);
                }
                if (shown.loose() && shown.sign() != 0) a.end = AROUND; // the sign needs some room in a round end
                boolean words = shown.after() != null || shown.before() != null;
                closer = words ? 20 : PLACE - 17;
                from = a.to > 0 ? -a.to - a.end + closer : inner(b) - closer;
                until = b.to > 0 ? b.to + b.end - closer : -inner(a) + closer;
                float letters = wide(shown.before()) + wide(shown.after());
                if (until - from <= free || letters == 0) break;
                small = Math.max(0.75f, 1 - (until - from - free) / letters);
            }
            // What stays there must not cover an icon.
            if (stays(shown) && until - from > free + 1) a.to = b.to = 0;
            float half = (until - from) / 2 * dp;
            middle = Math.max(start + 3 * dp + half, Math.min(stop - 3 * dp - half, width / 2));
            if (2 * half > free * dp) middle = (start + stop) / 2;
        }

        /** Where the contents of a side begin, with the black around them. */
        private float inner(Side s) {
            return s.to == PLACE || s.to == SIGN ? s.to - AROUND : WORDS - 8;
        }

        // ---- Drawing

        @Override protected void onDraw(Canvas c) {
            long time = getDrawingTime();
            // After a rest, the first step is as small as any other, or the movement would start with a jump.
            float dt = last == 0 || time - last > 100 ? 0.016f : Math.min(0.05f, (time - last) / 1000f);
            last = time;
            if (!ValueAnimator.areAnimatorsEnabled()) dt = 10;
            if (shown != now && a.out < 3 && b.out < 3 && (now != null && !gone && !asleep() || there == 0)) {
                old = there > 0.5f && gulp < 0 ? shown : null;
                change = 0;
                shown = now;
                full = shown == null ? 0 : shown.part();
            }
            if (old != null && (change += dt / 0.45f) >= 1) old = null;
            if (shown == null) {
                main.post(Ring.this::update); // all of it is gone
                return;
            }
            measure();
            boolean same = shown == now, out = open && same && !gone && shown.ready();
            boolean hit = away ? go(out && a.to + b.to > 0, dt) : settle(a, out ? a.to : 0, dt) | settle(b, out ? b.to : 0, dt);
            // The ring waits until both sides are nearly back.
            if (same && shown.born == 0 && !gone && large == null) shown.born = SystemClock.uptimeMillis();
            float goal = now != null && !gone && large == null && !asleep() ? 1 : a.out + b.out > 3 ? there : 0;
            // What comes back in gives the ring a small push.
            if (hit && goal == 1 && there > 0.5f && speed < 1) speed += 2.4f;
            come(goal, dt);
            Music m = shown instanceof Music i ? i : null;
            boolean sounds = m != null && !gone && large == null && there > 0 && moves();
            float room = ring + (sounds && m.on() ? 5.2f : shown instanceof Voice v && v.listening ? 5.4f : 3.6f);
            body = near(room, body + (room - body) * (1 - (float) Math.exp(-12 * dt)));

            float[] notes = sounds ? sound.levels(m.on(), Math.min(dt, 0.05f)) : null;
            if (notes != null) calm = notes.clone();
            else if (calm != null) { // the waves lie down before they are gone
                for (int i = 0; i < calm.length; i++) calm[i] *= (float) Math.exp(-9 * dt);
                if (calm[0] < 0.01f) calm = null;
            }
            // A jump, like another song or a minute more, is a quick movement.
            float part = shown.part();
            full = Math.abs(part - full) < 0.003f ? part : full + (part - full) * (1 - (float) Math.exp(-9 * dt));
            if (there > 0) {
                c.save();
                c.translate(x + aside * dp, y);
                c.scale(dp, dp);
                draw(c, notes, dt);
                c.restore();
            }
            if (!sounds && !(onCard instanceof Music)) sound.stop();

            boolean moving = away && (drop != (out && a.to + b.to > 0 ? 1 : 0)) || a.out != (out ? a.to : 0) || b.out != (out ? b.to : 0) || there != goal || speed != 0 || aside != 0 && !moved || body != room || !same || old != null || calm != null && calm[0] > 0.01f || full != part || sounds && dancing();
            if (moving || there > 0 && shown.next() == 1) postInvalidateOnAnimation();
            else if (there > 0) postInvalidateDelayed(shown.next());
        }

        /** Once to the side and back. */
        void shake() {
            if (ValueAnimator.areAnimatorsEnabled()) swing += 170;
            invalidate();
        }

        /** Whether the lines have not come to rest yet. */
        private boolean dancing() {
            for (float n : sound.notes()) if (n > 0) return true;
            for (float n : line) if (n > 0 && b.out > 0) return true;
            return false;
        }

        /** The ring springs out of the camera. On its way back it stretches a little first, and is then pulled in. */
        private void come(float goal, float dt) {
            if (dt > 1) {
                there = goal;
                speed = aside = swing = 0;
                gulp = -1;
                return;
            }
            for (int i = 0; i < 4 && !moved; i++) {
                swing += (-aside * 520 - swing * 26) * dt / 4;
                aside += swing * dt / 4;
            }
            if (!moved && Math.abs(aside) < 0.05f && Math.abs(swing) < 1) aside = swing = 0;
            if (goal == 1) {
                gulp = -1;
                for (int i = 0; i < 4; i++) {
                    speed += ((1 - there) * 420 - speed * 23) * dt / 4;
                    there += speed * dt / 4;
                }
                if (Math.abs(1 - there) < 0.01f && Math.abs(speed) < 0.1f) {
                    there = 1;
                    speed = 0;
                }
            } else if (goal == 0 && there > 0) {
                speed = 0;
                if (large != null) there = Math.max(0, there - dt * 9); // the card grows out of it
                else {
                    gulp = Math.max(0, gulp) + dt / 0.45f;
                    if (gulp >= 1) {
                        there = 0;
                        gulp = -1;
                    }
                }
            }
        }

        private boolean settle(Side s, float goal, float dt) {
            if (dt <= 1) return s.step(goal, dt);
            s.out = goal;
            s.speed = 0;
            return false;
        }

        /** The drop leaves the camera and comes back into it. Its two sides come out of it on the way. */
        private boolean go(boolean out, float dt) {
            float goal = out ? 1 : 0, fast = hurry, was = drop;
            if (dt > 1) {
                drop = goal;
                hurry = 0;
            } else for (int i = 0; i < 4; i++) {
                hurry += ((goal - drop) * 170 - hurry * (out ? 21 : 26)) * dt / 4;
                drop += hurry * dt / 4;
            }
            if (drop < 0 || Math.abs(goal - drop) < 0.001f && Math.abs(hurry) < 0.02f) {
                drop = drop < 0 ? 0 : goal;
                hurry = 0;
            }
            for (Side s : new Side[] {a, b}) {
                s.back = !out;
                s.speed = 0;
                s.out = s.to * Math.min(1, drop);
            }
            return !out && was > 0 && drop == 0 && fast < -0.3f;
        }

        private static float near(float goal, float v) {
            return Math.abs(goal - v) < 0.01f ? goal : v;
        }

        private void draw(Canvas c, float[] notes, float dt) {
            // While it comes and goes, the ring slides out of the camera and back behind it.
            float size = hole / body + (1 - hole / body) * (there > 1 ? 1 + (there - 1) * 1.6f : there);
            if (gulp >= 0) {
                float back = (gulp - 0.35f) / 0.65f;
                size *= back < 0 ? 1 + 0.2f * (float) Math.sin(gulp / 0.35f * Math.PI / 2) : 1.2f + (0.7f * hole / body - 1.2f) * back * back * back;
            }
            shape.rewind();
            if (away) neck();
            else {
                half(a, b, 1);
                half(b, a, -1);
            }
            shape.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF000000);
            c.save();
            c.scale(size, size);
            c.drawPath(shape, paint);
            if (away) {
                c.save();
                c.scale(1 / size, 1 / size);
                drop(c);
            }
            if (shown.loose()) {
                Side sign = turned ? b : a, words = turned ? a : b;
                if (shown.sign() != 0 && sign.seen() > 0) {
                    Drawable d = shown.drawing() != null ? shown.drawing() : service.getDrawable(shown.sign()).mutate();
                    d.setTint(shown.color());
                    d.setAlpha(Math.round(255 * sign.seen()));
                    d.setBounds(-85, -85, 85, 85);
                    c.save();
                    c.translate((turned ? 1 : -1) * (sign.at() - 0.5f), 0);
                    c.scale(0.1f, 0.1f);
                    d.draw(c);
                    c.restore();
                }
                if (words.seen() > 0) side(c, words, shown.after(), 0, turned ? -1 : 1, 0);
            } else {
                if (a.seen() > 0) side(c, a, shown.before(), left(), -1, flipped ? 2 : 1);
                if (b.seen() > 0) side(c, b, shown.after(), right(), 1, 2);
                if (b.seen() > 0 && shown.dances()) lines(c, b, dt);
            }
            if (away) c.restore();

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            turns += dt;
            float e = change < 0.5f ? 2 * change * change : 1 - 2 * (1 - change) * (1 - change);
            if (old == null) ring(c, shown, notes != null ? notes : shown instanceof Music ? calm : null, full);
            else if (shown instanceof Buds) { // it has a way of its own to come
                ring(c, shown, null, full);
                c.saveLayerAlpha(-30, -30, 30, 30, Math.round(255 * (1 - e)));
                ring(c, old, old instanceof Music ? calm : null, old.part());
                c.restore();
            } else {
                // The new one goes once around the camera, over the one before.
                slice.rewind();
                slice.moveTo(0, 0);
                slice.arcTo(-40, -40, 40, 40, -90, Math.min(359.9f, 360 * e), false);
                slice.close();
                c.save();
                c.clipOutPath(slice);
                ring(c, old, old instanceof Music ? calm : null, old.part());
                c.restore();
                c.save();
                c.clipPath(slice);
                ring(c, shown, notes, full);
                c.restore();
            }
            c.restore();
        }

        private void ring(Canvas c, Thing t, float[] notes, float part) {
            if (gulp >= 0) part += (1 - part) * Math.min(1, gulp / 0.3f); // all of it goes in its colour
            if (notes == null && (gulp < 0 || t instanceof Voice) && t.ring(c, paint, ring)) return; // it has drawn itself
            if (notes == null) {
                circle(c, paint, ring, t.color());
                if (part > 0) c.drawArc(-ring, -ring, ring, ring, -90, 360 * part, false, paint);
            } else {
                paint.setStrokeWidth(2.4f);
                paint.setColor(TRACK);
                c.drawPath(waves(notes, part, 1), paint);
                paint.setStrokeWidth(2.7f);
                paint.setColor(t.color());
                c.drawPath(waves(notes, 0, part), paint);
            }
        }

        /** A part of the ring, pushed out and in by the notes: low ones make a few wide waves, high ones many small ones. */
        private Path waves(float[] notes, float from, float to) {
            wave.rewind();
            int first = Math.round(from * 180), end = Math.round(to * 180);
            for (int i = first; i <= end; i++) {
                double at = Math.PI * 2 * i / 180, r = ring + 0.8f * notes[0];
                for (int g = 0; g < WAVES.length; g++) r += notes[g] * HIGH[g] * Math.sin(WAVES[g] * at + turns * TURN[g]);
                r = Math.max(hole + 1.3f, Math.min(ring + 3.7f, r));
                float px = (float) (r * Math.sin(at)), py = (float) (-r * Math.cos(at));
                if (i == first) wave.moveTo(px, py);
                else wave.lineTo(px, py);
            }
            return wave;
        }

        /** The black around the ring, and a neck to the drop while that is close. */
        private void neck() {
            Side to = new Side(), none = new Side();
            float far = Math.abs((middle - x) / dp * drop);
            none.end = to.end = NARROW;
            to.narrow = 0.5f; // it gets thinner until it breaks
            if (far > 0 && far < reach(body, to.narrow) + reach(AROUND, to.narrow)) {
                to.end = AROUND;
                to.out = far;
            }
            half(middle < x ? to : none, middle < x ? none : to, 1);
            half(middle < x ? none : to, middle < x ? to : none, -1);
        }

        /** It is round on its way, and as wide as what it has to show once it is nearly there. Everything after this is drawn in it. */
        private void drop(Canvas c) {
            float half = AROUND + ((until - from) / 2 - AROUND) * Math.max(0, Math.min(1, (drop - 0.35f) / 0.45f));
            c.translate((middle - x) / dp * drop, 0);
            if (drop > 0) c.drawRoundRect(-half, -AROUND, half, AROUND, AROUND, AROUND, paint);
            slice.rewind();
            slice.addRoundRect(-half, -AROUND, half, AROUND, AROUND, AROUND, Path.Direction.CW);
            c.clipPath(slice);
            c.translate(-(from + until) / 2, 0);
        }

        /**
         * Half of the black shape, clockwise: from the camera along a curve into the narrow part, around the end, and
         * back. `way` is 1 for the left side and -1 for the right one, which is the same turned around.
         */
        private void half(Side s, Side other, int way) {
            float[] f = curves(s), o = curves(other);
            float h = f[0], r = f[1], in = f[2], near = f[3], turn = way == 1 ? 180 : 0, g = -way;
            float start = deg(h + CURVE, in), end = deg(h + CURVE, near);
            bend(g * in, -g * (h + CURVE), CURVE, turn + 180 - start, start - 90);
            bend(g * (s.out - near), -g * (h + CURVE), CURVE, turn + 90, end - 90);
            bend(g * s.out, 0, r, turn + 180 + end, 360 - 2 * end);
            bend(g * (s.out - near), g * (h + CURVE), CURVE, turn - end, end - 90);
            bend(g * in, g * (h + CURVE), CURVE, turn - 90, start - 90);
            bend(0, 0, body, turn + start, 180 - start - deg(o[0] + CURVE, o[2]));
        }

        private void bend(float cx, float cy, float r, float from, float sweep) {
            if (shape.isEmpty()) shape.arcTo(cx - r, cy - r, cx + r, cy + r, from, sweep, true);
            else shape.arcTo(cx - r, cy - r, cx + r, cy + r, from, sweep, false);
        }

        private static float deg(float up, float along) {
            return (float) Math.toDegrees(Math.atan2(up, along));
        }

        /** Half the height of the narrow part, the radius of the end, and how much of the way the two curves take. */
        private float[] curves(Side s) {
            float h = s.narrow, r = s.end;
            if (s.out < reach(body, r)) {
                // Not far enough out for a narrow part: a round end that grows out of the camera.
                h = r = (float) Math.sqrt((body + CURVE) * (body + CURVE) - s.out * s.out) - CURVE;
            } else if (reach(body, h) + reach(r, h) > s.out) {
                float low = h, high = r;
                for (int i = 0; i < 16; i++) {
                    h = (low + high) / 2;
                    if (reach(body, h) + reach(r, h) > s.out) low = h;
                    else high = h;
                }
                h = high;
            }
            return new float[] {h, r, reach(body, h), reach(r, h)};
        }

        /** How far from the middle of a circle the curve from it to a line `h` away ends. */
        private static float reach(float r, float h) {
            return (float) Math.sqrt(Math.max(0, (r + CURVE) * (r + CURVE) - (h + CURVE) * (h + CURVE)));
        }

        /** Every line is a part of the sound, the lowest in the middle, and glides to how loud that is. */
        private void lines(Canvas c, Side s, float dt) {
            float[] notes = sound.notes();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float size = s.end / AROUND;
            paint.setStrokeWidth(THICK * size);
            paint.setColor(shown.color());
            paint.setAlpha(Math.round(255 * s.seen()));
            for (int i = 0; i < line.length; i++) {
                int from = i - 3, part = from == 0 ? 0 : 2 * Math.abs(from) - (from < 0 ? 1 : 0), first = part * notes.length / 7, end = (part + 1) * notes.length / 7;
                float loud = 0;
                for (int n = first; n < end; n++) loud += notes[n] / (end - first);
                loud = Math.min(1, 1.6f * loud);
                line[i] += (loud - line[i]) * (1 - (float) Math.exp(-dt * (loud > line[i] ? 16 : 7)));
                if (loud == 0 && line[i] < 0.01f) line[i] = 0;
            }
            for (int i = 0; i < line.length; i++) {
                // Each takes a little of the ones beside it, so that they move like one wave.
                float high = 0.6f * line[i] + 0.2f * (line[Math.max(0, i - 1)] + line[Math.min(6, i + 1)]);
                float half = size * (SHORT + (LONG - SHORT) * high - THICK) / 2, at = s.at() + (i - 3) * NEXT * size;
                c.drawLine(at, -half, at, half, paint);
            }
        }

        private void side(Canvas c, Side s, String words, int icon, int way, int number) {
            int alpha = Math.round(255 * s.seen());
            if (words != null) {
                text.setTextSize(15 * small);
                text.setAlpha(alpha);
                text.setTextAlign(way < 0 ? Paint.Align.RIGHT : Paint.Align.LEFT);
                c.drawText(words, way * (WORDS - (away ? closer : (s.to - s.out) * 0.6f)), -(text.ascent() + text.descent()) / 2, text);
                text.setTextSize(15);
            }
            if (icon == 0) return;
            float at = way * s.at();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(shown.color());
            paint.setAlpha(alpha);
            c.drawCircle(at, 0, BUTTON, paint); // always exactly round
            if (pressed == number) {
                paint.setColor(0xFF000000);
                paint.setAlpha(50);
                c.drawCircle(at, 0, BUTTON, paint);
            }
            Drawable d = service.getDrawable(icon).mutate(); // or the card would get this strength as well
            d.setTint(0xFF000000);
            d.setAlpha(alpha);
            d.setBounds(-80, -80, 80, 80);
            c.save();
            c.translate(at, 0);
            c.scale(0.1f, 0.1f);
            d.draw(c);
            c.restore();
        }

        // ---- Touch: a tap on the camera opens or closes it, and holding it shows the card. Anywhere along the phone's bar,
        // swiping right goes to the next thing, and past the last one hides it all; swiping left goes back. Pulling down
        // still opens the notifications.

        private final Runnable held = () -> {
            moved = true; // so that letting go does nothing more
            pressed = 0;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            expand();
        };
        private float downX, downY;
        private boolean moved, pulled, onCamera;
        /** The button under the finger: 1 left, 2 right. */
        private int pressed;

        @Override public boolean onTouchEvent(MotionEvent e) {
            int what = e.getActionMasked();
            if (now == null) return false;
            float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
            if (what == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                moved = pulled = false;
                float at = (e.getX() - x) / dp;
                if (away) {
                    float in = (e.getX() - middle) / dp + (from + until) / 2;
                    pressed = !open || shown != now || in < from - 6 || in > until + 6 ? 0
                            : left() != 0 && Math.abs(in + a.to - closer) < 22 ? 1 : right() != 0 && Math.abs(in - b.to + closer) < 22 ? 2 : 0;
                } else pressed = !open || shown != now ? 0 : at < -22 && at > -a.to - a.end - 6 && left() != 0 ? flipped ? 2 : 1 : at > 22 && at < b.to + b.end + 6 && right() != 0 ? 2 : 0;
                onCamera = pressed == 0 && Math.abs(at) <= REACH;
                if (open) main.removeCallbacks(shut);
                if (onCamera) postDelayed(held, 500);
            } else if (what == MotionEvent.ACTION_MOVE) {
                if (!moved && Math.hypot(dx, dy) > ViewConfiguration.get(service).getScaledTouchSlop()) {
                    moved = true;
                    pressed = 0;
                    removeCallbacks(held);
                }
                if (moved && large == null && Math.abs(dx) > Math.abs(dy)) aside = 6 * (float) Math.tanh(dx / dp / 60);
                if (moved && large == null && dy > 24 * dp && dy > Math.abs(dx)) pull();
            } else if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) {
                int button = pressed;
                pressed = 0;
                removeCallbacks(held);
                boolean swiped = moved;
                moved = false; // lets the ring swing back
                if (large != null) return true;
                if (open) open(true, now instanceof Timer i && i.over() ? 0 : 6000);
                // Android takes a pull from the top edge away at some point, which can be before it has gone far enough here.
                if (what == MotionEvent.ACTION_CANCEL && dy > 8 * dp && dy > Math.abs(dx)) pull();
                if (what == MotionEvent.ACTION_UP && !pulled) {
                    if (!swiped) tap(button);
                    else if (Math.abs(dx) > Math.abs(dy)) {
                        if (Math.abs(dx) > 20 * dp) turn(dx > 0 ? 1 : -1);
                    } else if (dy < -14 * dp) byHand(false);
                }
            }
            invalidate();
            return true;
        }

        private void pull() {
            if (pulled) return;
            pulled = true;
            covered = SystemClock.uptimeMillis();
            open(false, 0);
            postDelayed(lookAtBar, 900);
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        }

        private void tap(int button) {
            if (button == 0 && !onCamera) return;
            if (now instanceof Voice) return;
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            // The side of the button gives way, and springs back.
            if (away && button != 0) hurry -= 1.4f;
            if (button == 1) {
                a.speed -= 230;
                now.pressLeft();
            } else if (button == 2) {
                (flipped ? a : b).speed -= 230;
                now.pressRight();
            } else {
                gone = false;
                byHand(!open);
            }
        }

        private void byHand(boolean on) {
            if (now instanceof Route r) r.closed = !on;
            if (on && now instanceof Copy c) c.wake();
            open(on, now instanceof Copy ? COPY_LIFE : 6000);
        }

        /** 1 goes on, 1 more after the last thing hides it, and -1 comes back. */
        private void turn(int way) {
            if (now instanceof Voice) return;
            boolean hidden = gone || asleep();
            int i = gone ? things.size() - 1 : things.indexOf(now) + (hidden ? 0 : way);
            if (hidden ? way > 0 : i < 0) return;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            gone = i >= things.size();
            if (gone) {
                for (Thing t : things) if (t instanceof Route r) r.closed = true;
                open(false, 0);
            } else {
                now = chosen = things.get(i);
                if (now instanceof Route r) r.closed = false;
                if (now instanceof Copy c) c.wake();
                open(true, now instanceof Copy ? COPY_LIFE : 4000);
            }
            changed();
        }

        // ---- For TalkBack, which cannot see drawn buttons

        private static final int LEFT = 0x01000001, RIGHT = 0x01000002, OTHER = 0x01000003, MORE = 0x01000004;

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            if (now == null) return;
            i.setClickable(true);
            i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
            if (now.left() != 0) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(LEFT, now.leftSays()));
            if (now.right() != 0 && now.rightSays() != null) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(RIGHT, now.rightSays()));
            i.addAction(new AccessibilityNodeInfo.AccessibilityAction(MORE, "Show the card"));
            if (things.size() > 1) i.addAction(new AccessibilityNodeInfo.AccessibilityAction(OTHER, "Show the next one"));
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            if (now == null) return false;
            if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                gone = false;
                byHand(!open);
            } else if (action == LEFT && now.left() != 0) now.pressLeft();
            else if (action == RIGHT && now.right() != 0) now.pressRight();
            else if (action == MORE) {
                gone = false;
                expand();
            } else if (action == OTHER) now = chosen = things.get((things.indexOf(now) + 1) % things.size());
            else return super.performAccessibilityAction(action, arguments);
            changed();
            return true;
        }
    }
}
