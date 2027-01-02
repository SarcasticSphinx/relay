package dev.relayapp;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;

/** From the offer below the card of a song: says why the ring needs Android's permission to move with the music, and then asks for it. */
public class SoundActivity extends SheetActivity {
    private long since;

    static Intent intent(Context c) {
        return new Intent(c, SoundActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null || ClipService.instance == null || Sound.permitted(this)) {
            finish();
            return;
        }
        ui = new Ui(this);
        build();
        start("Move with the music");
        page.addView(ui.text("To follow the sound of your song, Android wants Relay to have the permission to record audio. Relay only looks at what the phone"
                + " is playing. It doesn’t use the microphone for this, and nothing is recorded or sent.", 16, "variable-body-large", R.color.summary));
        buttons("Not now", v -> {
            answered();
            leave();
        }, "Continue", v -> {
            since = SystemClock.elapsedRealtime();
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
        });
    }

    /** From now on, only the switch in Relay asks. */
    private static void answered() {
        if (ClipService.instance != null) ClipService.instance.prefs().edit().putBoolean("soundAsked", true).apply();
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (names.length == 0) return; // no answer, for example because the phone was locked
        answered();
        if (Sound.permitted(this)) {
            if (ClipService.instance != null) ClipService.instance.ring.setShows(Ring.MOVES, true);
        } else if (SystemClock.elapsedRealtime() - since < 300) {
            // Android has not asked, because the answer was no twice before.
            Toast.makeText(getApplicationContext(), "Allow Microphone for Relay in Settings first", Toast.LENGTH_LONG).show();
        }
        leave();
    }
}
