package dev.relayapp;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import java.util.ArrayList;

/** What Android 12 does in another way than Android 13 and later. */
@SuppressWarnings("deprecation")
final class Old {
    private Old() {}

    static final boolean TWELVE = Build.VERSION.SDK_INT < 33;

    static <T extends Parcelable> T parcelable(Intent i, String key, Class<T> type) {
        return TWELVE ? type.cast(i.getParcelableExtra(key)) : i.getParcelableExtra(key, type);
    }

    static <T extends Parcelable> ArrayList<T> parcelables(Intent i, String key, Class<T> type) {
        return TWELVE ? i.getParcelableArrayListExtra(key) : i.getParcelableArrayListExtra(key, type);
    }

    static <T extends Parcelable> ArrayList<T> parcelables(Bundle b, String key, Class<T> type) {
        return TWELVE ? b.getParcelableArrayList(key) : b.getParcelableArrayList(key, type);
    }

    static Parcelable[] array(Bundle b, String key) {
        return TWELVE ? b.getParcelableArray(key) : b.getParcelableArray(key, Parcelable.class);
    }
}
