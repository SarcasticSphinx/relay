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

    /** What finding computers nearby and a network of the phone's own need. Until Android 12, that was the location. */
    static String[] nearby(Context c) {
        return play(c) ? new String[] {Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.BLUETOOTH_SCAN}
                : new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    /** Relay can't work without Bluetooth. From Google Play, the same question of Android's covers the direct connection as well. */
    static String[] setup(Context c) {
        String[] own = {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE};
        if (!play(c)) return own;
        String[] all = Arrays.copyOf(own, 4);
        System.arraycopy(nearby(c), 0, all, 2, 2);
        return all;
    }

    static boolean has(Context c, String permission) {
        return c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
