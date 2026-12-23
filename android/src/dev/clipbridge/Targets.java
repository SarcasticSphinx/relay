package dev.clipbridge;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The user's Macs as people-like targets at the top of Android's share sheet: one tap, without Relay's own list. */
final class Targets {
    static final String PAIRED = "paired";
    private static final String CATEGORY = "dev.clipbridge.MAC";

    static void update(ClipService service) {
        List<ShortcutInfo> all = new ArrayList<>();
        if (service.loadKey() != null) all.add(target(service, PAIRED, service.macName(), 0));
        for (Nearby.Kept k : Nearby.kept(service.prefs(), Nearby.RECEIVERS)) if (all.size() < 4) all.add(target(service, k.id, k.name, all.size()));
        try {
            manager(service).setDynamicShortcuts(all);
        } catch (IllegalArgumentException | IllegalStateException e) {
            Log.w(PhoneLink.TAG, "share targets: " + e);
        }
    }

    /** Android puts what is used often further to the front. */
    static void used(Context c, String id) {
        manager(c).reportShortcutUsed(id);
    }

    private static ShortcutInfo target(Context c, String id, String name, int rank) {
        return new ShortcutInfo.Builder(c, id).setShortLabel(name).setLongLived(true).setRank(rank).setCategories(Set.of(CATEGORY))
                .setIcon(Icon.createWithResource(c, R.mipmap.mac)).setIntent(new Intent(Intent.ACTION_MAIN).setClass(c, MainActivity.class)).build();
    }

    private static ShortcutManager manager(Context c) {
        return c.getSystemService(ShortcutManager.class);
    }
}
