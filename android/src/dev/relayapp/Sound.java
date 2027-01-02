package dev.relayapp;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.util.Log;

import java.util.Arrays;

/**
 * How strong the low, middle and high notes are at this moment, of what the phone plays. It is only looked at while the
 * ring shows it, and nothing is stored or sent. Android wants the microphone permission for this, although it does not
 * listen to the microphone. Only Ear does that. Main thread only.
 */
final class Sound {
    /** The last of Android's 512 steps in each group; one step is about 47 Hz. */
    private static final int[] UP_TO = {3, 7, 16, 40, 110};
    /** In dB: below this it is silence, and this far below the loudest it no longer counts. */
    private static final float SILENCE = -62, QUIET = -38, RANGE = 26;
    static final int GROUPS = UP_TO.length;
    /** The same in small steps, each about a third of an octave, for what shows every note by itself. */
    private static final int[] FINE = {1, 2, 3, 4, 5, 7, 9, 12, 15, 19, 24, 31, 39, 50, 63, 80, 100, 128, 165, 215};
    static final int NOTES = FINE.length;

    private final Context context;
    private final float[] level = new float[GROUPS], most = new float[GROUPS];
    private final float[] note = new float[NOTES], mostOf = new float[NOTES], leastOf = new float[NOTES];
    private byte[] notes, before;
    private final Visualizer.MeasurementPeakRms measured = new Visualizer.MeasurementPeakRms();
    /** How loud the loudest of the last while was, in dB; and for how long nothing new has been heard. */
    private float top = QUIET, still;
    private Visualizer reader;
    private boolean failed;
    private final AudioManager volume;
    /** The phone's volume is at nothing; what it takes away in dB; and for how long that has not been looked at. */
    private boolean mute;
    private float taken, unlooked = 9;

    Sound(Context context) {
        this.context = context;
        volume = context.getSystemService(AudioManager.class);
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
            reader.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS); // and this is how loud it really is
            notes = new byte[reader.getCaptureSize()];
            before = new byte[notes.length];
            top = QUIET;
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

    private void lookAtVolume() {
        int at = volume.getStreamVolume(AudioManager.STREAM_MUSIC);
        mute = at == 0 || volume.isStreamMute(AudioManager.STREAM_MUSIC);
        taken = 0;
        // Android 12 does not say which one plays, so there it is taken as it is.
        if (Old.TWELVE) return;
        for (AudioDeviceInfo d : volume.getAudioDevicesForAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())) {
            int type = d.getType();
            // Bluetooth devices mostly turn it down themselves, after this.
            if (mute || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) return;
            try {
                float db = volume.getStreamVolumeDb(AudioManager.STREAM_MUSIC, at, type);
                if (db > -90 && db < 0) taken = db;
            } catch (IllegalArgumentException e) {
                // Then it is taken as it is.
            }
            return;
        }
    }

    /**
     * How loud it is now, from 0 to 1, against the loudest of the last while. The notes alone don't tell: Android makes
     * them equally strong at any volume, and so also turns up what is next to silence.
     */
    private float loudness(boolean heard, float dt) {
        // Android repeats the last sound for a while after it has stopped.
        still = heard && !Arrays.equals(notes, before) ? 0 : still + dt;
        if (heard) System.arraycopy(notes, 0, before, 0, notes.length);
        if ((unlooked += dt) > 0.2f) {
            unlooked = 0;
            lookAtVolume();
        }
        if (mute || !heard || still > 0.12f || reader.getMeasurementPeakRms(measured) != Visualizer.SUCCESS || measured.mRms == -9600) return 0; // which is nothing at all
        float now = measured.mRms / 100f - taken; // the same song looks the same at any volume
        top = Math.max(Math.max(now, QUIET), top - dt);
        return now < SILENCE ? 0 : Math.max(0, Math.min(1, 1 - (top - now) / RANGE));
    }

    /** From 0 to 1 for each group, against the strongest of the last seconds. Silence is always 0. */
    float[] levels(boolean playing, float dt) {
        if (playing) start();
        else stop();
        boolean heard = reader != null && reader.getFft(notes) == Visualizer.SUCCESS;
        float loudness = loudness(heard, dt);
        follow(level, most, null, UP_TO, 12, heard, loudness, dt);
        follow(note, mostOf, leastOf, FINE, 5, heard, loudness, dt);
        return level;
    }

    /** Each note by itself, from the lowest to the highest, as `levels` has just heard them. */
    float[] notes() {
        return note;
    }

    /** With `least`, what goes on evenly counts less and less, so that what is new stands out. */
    private void follow(float[] level, float[] most, float[] least, int[] upTo, float floor, boolean heard, float loudness, float dt) {
        for (int g = 0, i = 1; g < level.length; g++) {
            float loud = 0;
            for (; i <= upTo[g]; i++) if (heard) loud = Math.max(loud, (float) Math.hypot(notes[2 * i], notes[2 * i + 1]));
            most[g] = Math.max(Math.max(loud, floor), most[g] * (float) Math.exp(-dt / 6));
            float to = loud / most[g];
            if (least != null) {
                least[g] += (loud - least[g]) * (1 - (float) Math.exp(-dt * (loud < least[g] ? 12 : 0.9f)));
                to = Math.max(0, loud - 0.8f * least[g]) / Math.max(floor, most[g] - 0.8f * least[g]);
            }
            to *= (least == null ? to : (float) Math.sqrt(to)) * loudness; // so that a beat stands out
            if (to < 0.01f) to = 0;
            // Up at once, down more slowly.
            level[g] += (to - level[g]) * (1 - (float) Math.exp(-dt * (to > level[g] ? 38 : least == null ? 9 : 11)));
            if (to == 0 && level[g] < 0.004f) level[g] = 0;
        }
    }
}
