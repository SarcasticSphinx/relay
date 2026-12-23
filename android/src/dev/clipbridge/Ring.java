package dev.clipbridge;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Region;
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

/**
 * The one thing that matters right now, around the front camera: a login code, the timer, what Spotify plays, or a file
 * whose card was put away. It opens into a slim black shape beside the camera, between the clock and the battery, and is
 * a small ring for the rest of the time. Holding the camera shows it on a card. Nothing is on the screen while there is nothing to show, on a locked phone, in
 * landscape, or after the user swiped the last thing away. Main thread only.
 */
final class Ring {
    static final String CLOCK = "com.google.android.deskclock";
    private static final int BLUE = 0xFF8AB4F8, YELLOW = 0xFFFDD663, RED = 0xFFF28B82, GREEN = 0xFF1ED760, WHITE = 0xFFE8EAED,
            TRACK = 0xFF3A3A3F;
    private static final String SPOTIFY = "com.spotify.music";
    /** Something that is paused can be continued here for a moment, and is then no longer needed. */
    private static final long CODE_LIFE = 30_000, PAUSED_LIFE = 15_000;

    private final ClipService service;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;
    private final Sound sound;
    /** The newest first. */
    private final List<Thing> things = new ArrayList<>();
    private Thing now;
    /** The user swiped past the last one, so nothing is shown until they swipe back or something new comes. */
    private boolean gone;
    private Bar bar;
    /** The card, while the camera was held for it, and what it shows. */
    private Large large;
    private Thing onCard;
    private boolean open;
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
    static final String CODES = "ringCodes", TIMERS = "ringTimers", MUSIC = "ringMusic", FILES = "ringFiles", MOVES = "ringMoves";

    void setShows(String what, boolean on) {
        service.setWants(what, on);
        if (!isOn()) return;
        if (what.equals(MUSIC)) musicChanged();
        else if (what.equals(MOVES)) update();
        else if (!on) {
            for (Thing t : new ArrayList<>(things))
                if (what.equals(CODES) && t instanceof Code || what.equals(TIMERS) && t instanceof Timer || what.equals(FILES) && t instanceof Moving) remove(t);
        } else if (what.equals(TIMERS) && CodeListener.instance != null) CodeListener.instance.lookForTimer(this);
    }

    private boolean moves() {
        return Sound.permitted(service) && service.wants(MOVES);
    }

    boolean takesFiles() {
        return visible() && service.wants(FILES);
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
        if (!things.contains(t)) things.add(0, t);
        now = t;
        gone = false;
        update();
        if (millis > 0 && !service.inFront(t.app())) {
            shrink(); // the card of something else
            open(true, millis);
        }
    }

    private void remove(Thing t) {
        if (t == null || !things.remove(t)) return;
        main.removeCallbacksAndMessages(t);
        if (onCard == t) shrink();
        if (now == t) {
            now = things.isEmpty() ? null : things.get(0);
            open(false, 0);
        }
        if (now == null) gone = false;
        update();
    }

    private void removeLater(Thing t, long millis) {
        main.removeCallbacksAndMessages(t);
        main.postDelayed(() -> remove(t), t, millis);
    }

    private void open(boolean on, long millis) {
        main.removeCallbacks(shut);
        open = on && now != null && !gone;
        if (!open && large == null && quiet(now)) for (Thing t : things) if (!quiet(t)) {
            now = t; // paused music leaves the camera to anything else
            break;
        }
        if (open && millis > 0) main.postDelayed(shut, millis);
        if (bar != null) bar.changed();
    }

    private static boolean quiet(Thing t) {
        return t instanceof Music m && m.quiet;
    }

    /** Paused music waits inside the camera until the camera is tapped. */
    private boolean asleep() {
        return quiet(now) && !open && large == null;
    }

    /** Whether it is on the screen, or would be. */
    boolean visible() {
        return isOn() && service.files.unlocked()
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
        if (bar != null) bar.changed();
    }

    /** Shows what there is on a card, which grows out of the camera. */
    private void expand() {
        if (now == null || large != null) return;
        gone = false;
        Thing t = now;
        open(false, 0);
        now = t;
        if (now instanceof Moving m) {
            if (service.files.expand(m.file, m.incoming, m.done, m.see, m.folder)) remove(m);
            return;
        }
        onCard = now;
        large = new Large(service, now, now instanceof Code ? 20_000 : 8000, this::shrunk);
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
        open(false, 0);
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
        windows.removeViewImmediate(b);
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
        if (fresh && paused) return; // it comes back when it goes on
        if (fresh) t = new Timer(posted.getKey());
        boolean rang = t.over();
        t.read(value, posted.getNotification());
        if (fresh) add(t, t.over() ? 0 : 4000);
        if (t.over() && !rang) t.ring(); // Clock posts another notification for a timer that has ended
        if (paused) removeLater(t, PAUSED_LIFE);
        else main.removeCallbacksAndMessages(t);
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

    /** What the user called the timer. */
    private static String label(Notification n) {
        CharSequence s = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        if (s == null || s.toString().isBlank()) {
            ArrayList<Bundle> all = n.extras.getParcelableArrayList("android.metrics", Bundle.class);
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
            if (music != null) main.removeCallbacks(music.search);
            remove(music);
            music = null;
        } else {
            boolean fresh = music == null || !things.contains(music), played = !fresh && music.on;
            if (fresh) music = new Music();
            music.player = on;
            music.look();
            if (music.on) {
                boolean back = music.quiet;
                main.removeCallbacksAndMessages(music);
                music.quiet = false;
                if (fresh) add(music, 4000);
                else if (back) {
                    if (gone || now == null) now = music;
                    gone = false;
                }
            } else if (fresh) {
                music.quiet = true;
                things.add(music);
                if (now == null) now = music;
            } else if (played) {
                // Not at once, because between two songs it stops for a moment as well.
                Music m = music;
                main.postDelayed(() -> {
                    m.quiet = true;
                    if (!open) open(false, 0);
                    update();
                }, m, 700);
            }
            update();
        }
    }

    private final class Music extends Thing {
        private MediaController player;
        /** Paused, and so not shown until the camera is tapped. */
        private boolean quiet, on;
        /** The player said something about the song: only then can it have another picture. */
        private boolean news;
        private int searches;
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
            String t = Ring.title(player), a = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            boolean same = t != null && t.equals(title) && java.util.Objects.equals(a, artist);
            title = t;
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

        @Override float part() {
            PlaybackState s = state;
            if (s == null || all <= 0) return 1; // not known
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

        @Override public String title() {
            return title == null ? "Spotify" : title;
        }

        @Override public String second() {
            return artist == null || artist.isBlank() ? "Spotify" : artist;
        }

        /** How much is left. */
        @Override public String value() {
            if (all <= 0) return "";
            long s = Math.round(all * (1 - part()) / 1000.0);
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
                playing.send(service, 0, null, null, null, null, ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
            } catch (PendingIntent.CanceledException e) {
                Log.i(PhoneLink.TAG, "Spotify took its link back");
            }
        }

        @Override public float progress() {
            return part();
        }

        @Override public float[] notes(float dt) {
            return moves() ? sound.levels(on(), dt) : null;
        }

        @Override public int[] buttons() {
            return new int[] {can(PlaybackState.ACTION_SKIP_TO_PREVIOUS) ? R.drawable.ic_ring_previous : 0, left(), right()};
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

    private final class Bar extends View {
        /** Half as high as the narrow part; the radius of the curves into it; of a button, and of the black around it. */
        private static final float NARROW = 12.5f, CURVE = 6, BUTTON = 13, AROUND = 16;
        /** Where the words start, and how far a finger may be from the camera to mean it. */
        private static final float WORDS = 25, REACH = 26;
        /** For each group of notes, how many waves it makes around the ring, how fast they turn, and how high they can get. */
        private static final int[] WAVES = {7, 9, 11, 14, 18};
        private static final float[] TURN = {0.9f, -1.3f, 1.7f, -2.1f, 2.6f}, HIGH = {1.7f, 1, 0.7f, 0.45f, 0.3f};

        /** One of the two sides: how far out its end is, how fast it moves, and where it should be. */
        private final class Side {
            float out, speed, to, end;

            /** Where the end belongs for these contents. */
            void fit(float words, boolean button) {
                end = button ? AROUND : NARROW;
                to = button ? words > 0 ? WORDS + words + 7 + BUTTON : 42.5f : words > 0 ? WORDS + words + 7.5f - NARROW : 0;
            }

            void step(float goal, float dt) {
                for (int i = 0; i < 4; i++) {
                    speed += ((goal - out) * 300 - speed * (goal > 0 ? 25 : 36)) * dt / 4;
                    out += speed * dt / 4;
                }
                if (out < 0 || Math.abs(goal - out) < 0.05f && Math.abs(speed) < 0.5f) {
                    out = Math.max(0, Math.abs(goal - out) < 0.05f ? goal : 0);
                    speed = 0;
                }
            }

            /** How well its contents can be seen. */
            float seen() {
                return to == 0 ? 0 : Math.max(0, Math.min(1, (out / to - 0.6f) / 0.35f));
            }
        }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        private final Path shape = new Path(), wave = new Path();
        /** The middle of the camera in pixels, and its radius. */
        private float x, y, hole;
        private final float ring;
        /** The black around the ring, which needs more room while the ring moves with the sound. */
        private float body, turned;
        private final Side a = new Side(), b = new Side();
        /** What is drawn: the thing before, until it has gone back into the camera. */
        private Thing shown;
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
            ring = hole + 3.5f;
            body = ring + 3.6f;
            shown = now;
            text.setTypeface(Typeface.create("variable-title-medium", Typeface.NORMAL));
            text.setFontFeatureSettings("tnum");
            text.setTextSize(15);
            text.setColor(0xFFFFFFFF);
        }

        private void findCamera() {
            Display d = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            DisplayCutout cut = d.getCutout();
            Path path = cut == null ? null : cut.getCutoutPath();
            RectF r = new RectF();
            if (path != null) path.computeBounds(r, true);
            float screen = service.getResources().getDisplayMetrics().widthPixels;
            // Without a camera in the middle of the top edge, there would be no room on its two sides.
            if (r.isEmpty() || Math.abs(r.centerX() - screen / 2) > 24 * dp) r.set(screen / 2 - 14 * dp, 12 * dp, screen / 2 + 14 * dp, 40 * dp);
            x = r.centerX();
            y = r.centerY();
            hole = Math.min(r.width(), r.height()) / 2 / dp;
        }

        /** As wide as the screen, but it takes touches only where there is something. */
        WindowManager.LayoutParams place() {
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, Math.round(y + 28 * dp),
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
                postDelayed(this, 1500);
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
            Region r = now == null ? new Region() : new Region(Math.round(x - left * dp), 0, Math.round(x + right * dp), Math.round(y + REACH * dp));
            if (now != null && barThere && !asleep()) r.op(0, 0, 10_000, barHeight, Region.Op.UNION);
            if (getRootSurfaceControl() != null && !r.equals(touchable)) getRootSurfaceControl().setTouchableRegion(touchable = r);
            invalidate();
        }

        private float wide(String s) {
            return s == null ? 0 : text.measureText(s);
        }

        /** Makes room for what `shown` has on its two sides. */
        private void measure() {
            if (shown == null || shown != now) return;
            a.fit(wide(shown.before()), shown.left() != 0);
            b.fit(wide(shown.after()), shown.right() != 0);
        }

        // ---- Drawing

        @Override protected void onDraw(Canvas c) {
            long time = getDrawingTime();
            float dt = last == 0 ? 0.016f : Math.min(0.05f, (time - last) / 1000f);
            last = time;
            if (!ValueAnimator.areAnimatorsEnabled()) dt = 10;
            if (shown != now && a.out < 3 && b.out < 3 && (now != null || there == 0)) shown = now;
            if (shown == null) {
                main.post(Ring.this::update); // all of it is gone
                return;
            }
            measure();
            boolean same = shown == now, out = open && same && !gone;
            settle(a, out ? a.to : 0, dt);
            settle(b, out ? b.to : 0, dt);
            // The ring waits until both sides are nearly back.
            float goal = now != null && !gone && large == null && !asleep() ? 1 : a.out + b.out > 3 ? there : 0;
            come(goal, dt);
            Music m = same && shown instanceof Music i ? i : null;
            boolean sounds = m != null && !gone && large == null && there > 0 && moves();
            float room = ring + (sounds && m.on() ? 5.2f : 3.6f);
            body = near(room, body + (room - body) * (1 - (float) Math.exp(-12 * dt)));

            float[] notes = sounds ? sound.levels(m.on(), Math.min(dt, 0.05f)) : null;
            if (there > 0) {
                c.save();
                c.translate(x + aside * dp, y);
                c.scale(dp, dp);
                draw(c, notes, dt);
                c.restore();
            }
            if (!sounds && !(onCard instanceof Music)) sound.stop();

            boolean moving = a.out != (out ? a.to : 0) || b.out != (out ? b.to : 0) || there != goal || speed != 0 || aside != 0 && !moved || body != room || !same || notes != null && notes[0] > 0.01f;
            if (moving || there > 0 && shown.next() == 1) postInvalidateOnAnimation();
            else if (there > 0) postInvalidateDelayed(shown.next());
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

        private void settle(Side s, float goal, float dt) {
            if (dt > 1) {
                s.out = goal;
                s.speed = 0;
            } else s.step(goal, dt);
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
            half(a, b, 1);
            half(b, a, -1);
            shape.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF000000);
            c.save();
            c.scale(size, size);
            c.drawPath(shape, paint);
            if (a.seen() > 0) side(c, a, shown.before(), shown.left(), -1, 1);
            if (b.seen() > 0) side(c, b, shown.after(), shown.right(), 1, 2);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            float part = shown.part();
            if (gulp >= 0) part += (1 - part) * Math.min(1, gulp / 0.3f); // all of it goes in its colour
            if (notes == null) {
                paint.setStrokeWidth(2.6f);
                paint.setColor(TRACK);
                c.drawCircle(0, 0, ring, paint);
                paint.setStrokeWidth(2.8f);
                paint.setColor(shown.color());
                if (part > 0) c.drawArc(-ring, -ring, ring, ring, -90, 360 * part, false, paint);
            } else {
                turned += dt;
                paint.setStrokeWidth(2.4f);
                paint.setColor(TRACK);
                c.drawPath(waves(notes, part, 1), paint);
                paint.setStrokeWidth(2.7f);
                paint.setColor(shown.color());
                c.drawPath(waves(notes, 0, part), paint);
            }
            c.restore();
        }

        /** A part of the ring, pushed out and in by the notes: low ones make a few wide waves, high ones many small ones. */
        private Path waves(float[] notes, float from, float to) {
            wave.rewind();
            int first = Math.round(from * 180), end = Math.round(to * 180);
            for (int i = first; i <= end; i++) {
                double at = Math.PI * 2 * i / 180, r = ring + 0.8f * notes[0];
                for (int g = 0; g < WAVES.length; g++) r += notes[g] * HIGH[g] * Math.sin(WAVES[g] * at + turned * TURN[g]);
                r = Math.max(hole + 1.3f, Math.min(ring + 3.7f, r));
                float px = (float) (r * Math.sin(at)), py = (float) (-r * Math.cos(at));
                if (i == first) wave.moveTo(px, py);
                else wave.lineTo(px, py);
            }
            return wave;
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
            float h = NARROW, r = s.end;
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

        private void side(Canvas c, Side s, String words, int icon, int way, int number) {
            int alpha = Math.round(255 * s.seen());
            if (words != null) {
                text.setAlpha(alpha);
                text.setTextAlign(way < 0 ? Paint.Align.RIGHT : Paint.Align.LEFT);
                c.drawText(words, way * (WORDS + (s.out - s.to) * 0.6f), -(text.ascent() + text.descent()) / 2, text);
            }
            if (icon == 0) return;
            float at = way * s.out;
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
                pressed = !open ? 0 : at < -22 && at > -a.to - a.end - 6 && now.left() != 0 ? 1 : at > 22 && at < b.to + b.end + 6 && now.right() != 0 ? 2 : 0;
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
                    } else if (dy < -14 * dp) open(false, 0);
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

        private void tap(int button) {
            if (button == 0 && !onCamera) return;
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            // The side of the button gives way, and springs back.
            if (button == 1) {
                a.speed -= 230;
                now.pressLeft();
            } else if (button == 2) {
                b.speed -= 230;
                now.pressRight();
            } else {
                gone = false;
                open(!open, 6000);
            }
        }

        /** 1 goes on, 1 more after the last thing hides it, and -1 comes back. */
        private void turn(int way) {
            boolean hidden = gone || asleep();
            int i = gone ? things.size() - 1 : things.indexOf(now) + (hidden ? 0 : way);
            if (hidden ? way > 0 : i < 0) return;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            gone = i >= things.size();
            if (gone) open(false, 0);
            else {
                now = things.get(i);
                open(true, 4000);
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
                open(!open, 6000);
            } else if (action == LEFT && now.left() != 0) now.pressLeft();
            else if (action == RIGHT && now.right() != 0) now.pressRight();
            else if (action == MORE) {
                gone = false;
                expand();
            } else if (action == OTHER) now = things.get((things.indexOf(now) + 1) % things.size());
            else return super.performAccessibilityAction(action, arguments);
            changed();
            return true;
        }
    }
}
