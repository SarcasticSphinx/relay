package dev.relayapp;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;

/** Asks for what the ring needs to move with the music, from its card. Shows nothing itself, because only an activity may ask. */
public class SoundActivity extends Activity {
    private long since;

    static Intent intent(Context c) {
        return new Intent(c, SoundActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        since = SystemClock.elapsedRealtime();
        // Turned with the phone while Android asks, it still gets the answer.
        if (saved == null) requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        // Without an answer, for example because the phone was locked, the card may offer it again.
        if (names.length > 0 && ClipService.instance != null) ClipService.instance.prefs().edit().putBoolean("soundAsked", true).apply();
        if (Sound.permitted(this)) {
            if (ClipService.instance != null) ClipService.instance.ring.setShows(Ring.MOVES, true);
        } else if (SystemClock.elapsedRealtime() - since < 300 && names.length > 0) {
            // Android has not asked, because the answer was no twice before.
            Toast.makeText(getApplicationContext(), "Allow Microphone for Relay in Settings first", Toast.LENGTH_LONG).show();
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
