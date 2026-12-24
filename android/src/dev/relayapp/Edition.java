package dev.relayapp;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Arrays;

/**
 * There are two: Relay from GitHub has everything and targets Android 11 (see ClipService.closePopup). Google Play only takes apps for the
 * newest Android, and none that read text messages or all photos without Google's approval, so Relay from there leaves those two out. play.py
 * makes its manifest; the code is the same.
 */
final class Edition {
    private Edition() {}

    /** Whether this is the one from Google Play. */
    static boolean play(Context c) {
        return c.getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.TIRAMISU;
    }

    /**
     * Whether Android asks for the location before finding computers nearby and making a network of the phone's own. Since Android 13, apps
     * made for it can say that they don't want to know the place.
     */
    static boolean wantsPlace(Context c) {
        return !play(c) || Old.TWELVE;
    }

    /** What finding computers nearby and a network of the phone's own need. */
    static String[] nearby(Context c) {
        if (!wantsPlace(c)) return new String[] {Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.BLUETOOTH_SCAN};
        return play(c) ? new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.BLUETOOTH_SCAN}
                : new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    /** Relay can't work without Bluetooth. From Google Play, the same question of Android's covers the direct connection as well,
     * except on Android 12, where it would be about the location. */
    static String[] setup(Context c) {
        String[] own = {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE};
        if (!play(c)) return own;
        String[] all = Arrays.copyOf(own, Old.TWELVE ? 3 : 4);
        all[2] = Manifest.permission.BLUETOOTH_SCAN;
        if (!Old.TWELVE) all[3] = Manifest.permission.NEARBY_WIFI_DEVICES;
        return all;
    }

    static boolean has(Context c, String permission) {
        return c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
