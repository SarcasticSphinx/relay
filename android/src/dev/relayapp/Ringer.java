package dev.relayapp;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Rings like an alarm, so it is heard in silent mode, and shows a “Found it” screen over whatever is open. */
final class Ringer {
    private static final int MAX_MS = 60_000;
    private static final String OLD_VOLUME = "alarmVolume";

    private final AccessibilityService service;
    private final SharedPreferences prefs;
    private final AudioManager audio;
    private final WindowManager windows;
    private final Runnable onChange;
    private final java.util.function.Supplier<String> macName;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stop;
    private MediaPlayer player;
    private ToneGenerator tone;
    private LinearLayout screen;

    Ringer(AccessibilityService service, SharedPreferences prefs, java.util.function.Supplier<String> macName, Runnable onChange) {
        this.macName = macName;
        this.service = service;
        this.prefs = prefs;
        this.onChange = onChange;
        audio = service.getSystemService(AudioManager.class);
        windows = service.getSystemService(WindowManager.class);
        restoreVolume(); // in case the phone was switched off while ringing
    }

    boolean ringing() {
        return screen != null;
    }

    void start() {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, MAX_MS);
        if (ringing()) return;
        showScreen();
        prefs.edit().putInt(OLD_VOLUME, audio.getStreamVolume(AudioManager.STREAM_ALARM)).commit();
        audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        playSound();
        Log.i(PhoneLink.TAG, "ringing");
        onChange.run();
    }

    void stop() {
        main.removeCallbacks(timeout);
        if (!ringing()) return;
        if (player != null) player.release();
        if (tone != null) tone.release();
        player = null;
        tone = null;
        restoreVolume();
        windows.removeViewImmediate(screen);
        screen = null;
        Log.i(PhoneLink.TAG, "stopped ringing");
        onChange.run();
    }

    private void restoreVolume() {
        int old = prefs.getInt(OLD_VOLUME, -1);
        if (old < 0) return;
        audio.setStreamVolume(AudioManager.STREAM_ALARM, old, 0);
        prefs.edit().remove(OLD_VOLUME).apply();
    }

    private void playSound() {
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            player.setDataSource(service, Settings.System.DEFAULT_ALARM_ALERT_URI);
            player.setLooping(true);
            player.prepare();
            player.start();
        } catch (java.io.IOException | RuntimeException e) {
            // The user's alarm sound is missing or not readable: use a plain tone.
            Log.w(PhoneLink.TAG, "alarm sound: " + e);
            player.release();
            player = null;
            try {
                tone = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
                tone.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, MAX_MS);
            } catch (RuntimeException e2) {
                Log.w(PhoneLink.TAG, "tone: " + e2);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void showScreen() {
        screen = view(service, macName.get(), this::stop);
        // Not focusable, so typing or a clipboard read in progress is not disturbed.
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED, PixelFormat.OPAQUE);
        // Over the phone's own bars and around the camera, too.
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        windows.addView(screen, p);
    }

    static LinearLayout view(Context context, String mac, Runnable found) {
        Ui ui = new Ui(context);
        LinearLayout screen = new LinearLayout(context);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setGravity(Gravity.CENTER);
        screen.setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24));
        screen.setBackgroundColor(ui.color(R.color.primary_container));
        TextView title = ui.text(mac + " is looking for this phone", 32, "variable-headline-large-emphasized", R.color.on_primary_container);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, ui.dp(40));
        screen.addView(title);
        TextView button = ui.button("Found it", true, v -> found.run());
        button.setTextSize(24);
        screen.addView(button, new LinearLayout.LayoutParams(ui.dp(240), ui.dp(96)));
        for (View v : new View[] {title, button}) {
            v.setAlpha(0);
            v.setTranslationY(ui.dp(24));
            v.animate().alpha(1).translationY(0).setStartDelay(v == title ? 50 : 120).setDuration(450).setInterpolator(Ui.EASE);
        }
        return screen;
    }
}
