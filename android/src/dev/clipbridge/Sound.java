package dev.clipbridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.util.Log;

/**
 * How strong the low, middle and high notes are at this moment, of what the phone plays. It is only looked at while the
 * ring shows it, and nothing is stored or sent. Android wants the microphone permission for this, although it never
 * listens to the microphone. Main thread only.
 */
final class Sound {
    /** The last of Android's 512 steps in each group; one step is about 47 Hz. */
    private static final int[] UP_TO = {3, 7, 16, 40, 110};
    static final int GROUPS = UP_TO.length;

    private final Context context;
    private final float[] level = new float[GROUPS], most = new float[GROUPS];
    private byte[] notes;
    private Visualizer reader;
    private boolean failed;

    Sound(Context context) {
        this.context = context;
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void start() {
        if (reader != null || failed || !permitted(context)) return;
        try {
            reader = new Visualizer(0); // Spotify doesn't say which sound is its own, so this is all that plays
            reader.setCaptureSize(Visualizer.getCaptureSizeRange()[1]);
            reader.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED); // the same at any volume
            notes = new byte[reader.getCaptureSize()];
            reader.setEnabled(true);
        } catch (RuntimeException e) {
            Log.w(PhoneLink.TAG, "can't follow the sound: " + e.getMessage());
            stop();
            failed = true; // until the next song, not at every frame
        }
    }

    void stop() {
        failed = false;
        if (reader == null) return;
        reader.release();
        reader = null;
    }

    /** From 0 to 1 for each group, against the strongest of the last seconds. */
    float[] levels(boolean playing, float dt) {
        if (playing) start();
        else stop();
        boolean heard = reader != null && reader.getFft(notes) == Visualizer.SUCCESS;
        for (int g = 0, i = 1; g < GROUPS; g++) {
            float loud = 0;
            for (; i <= UP_TO[g]; i++) if (heard) loud = Math.max(loud, (float) Math.hypot(notes[2 * i], notes[2 * i + 1]));
            most[g] = Math.max(Math.max(loud, 12), most[g] * (float) Math.exp(-dt / 6));
            float to = loud / most[g];
            to *= to; // so that a beat stands out
            // Up at once, down more slowly.
            level[g] += (to - level[g]) * (1 - (float) Math.exp(-dt * (to > level[g] ? 38 : 9)));
        }
        return level;
    }
}
