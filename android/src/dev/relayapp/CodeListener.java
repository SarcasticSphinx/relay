package dev.relayapp;

import android.app.Notification;
import android.content.res.Resources;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Finds login codes in new WhatsApp messages and, for the ring around the camera, the Clock app's timer, directions from
 * Maps, and what the delivery and ride apps in Ring.BRING have on its way. Notifications from other apps are ignored without looking at their contents, and so are group chats. Nothing is stored, and nothing
 * but the code is sent.
 */
public class CodeListener extends NotificationListenerService {
    private static final List<String> APPS = Arrays.asList("com.whatsapp", "com.whatsapp.w4b");
    private static final long MAX_AGE_MS = 2 * 60 * 1000;

    /** Set while Android lets this read notifications. */
    static CodeListener instance;

    /** Time of the newest message handled per chat: WhatsApp posts the same message again when anything changes. */
    private final Map<String, Long> handled = new HashMap<>();

    @Override public void onListenerConnected() {
        instance = this;
        if (ClipService.instance != null) ClipService.instance.ring.linked();
    }

    /** Android only looks at the link with the computer, without which it hides login codes, when this starts. */
    static void again(android.content.Context c) {
        if (instance == null) return;
        instance.requestUnbind();
        requestRebind(new android.content.ComponentName(c, CodeListener.class));
    }

    @Override public void onListenerDisconnected() {
        instance = null;
    }

    /** The notifications of some apps. Android hands over only those, so nothing of any other app is even looked at. */
    private StatusBarNotification[] from(Predicate<String> apps) {
        List<String> keys = new ArrayList<>();
        for (String k : getCurrentRanking().getOrderedKeys()) {
            String[] parts = k.split("\\|"); // the user, the app, and which one
            if (parts.length > 1 && apps.test(parts[1])) keys.add(k);
        }
        StatusBarNotification[] all = keys.isEmpty() ? null : getActiveNotifications(keys.toArray(new String[0]));
        return all == null ? new StatusBarNotification[0] : all;
    }

    /** A timer or directions that were already running. */
    void lookAround(Ring ring) {
        for (StatusBarNotification n : from(Ring::reads)) ring.noticed(n);
    }

    /** The picture of the song in the notification of a player, if it is for this song. */
    android.graphics.Bitmap picture(String app, String title) {
        try {
            for (StatusBarNotification n : from(app::equals)) {
                CharSequence t = n.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE);
                android.graphics.drawable.Icon i = n.getNotification().getLargeIcon();
                if (i == null || t == null || !t.toString().equals(title)) continue;
                if (i.loadDrawable(this) instanceof android.graphics.drawable.BitmapDrawable d) return d.getBitmap();
            }
        } catch (RuntimeException e) {
            android.util.Log.i(PhoneLink.TAG, "no picture from the notification: " + e);
        }
        return null;
    }

    /** What a tap on the notification of a player opens, or null. */
    android.app.PendingIntent link(String app) {
        try {
            for (StatusBarNotification n : from(app::equals)) {
                boolean player = n.getNotification().extras.containsKey(Notification.EXTRA_MEDIA_SESSION);
                if (player && n.getNotification().contentIntent != null) return n.getNotification().contentIntent;
            }
        } catch (RuntimeException e) {
            android.util.Log.i(PhoneLink.TAG, "no link from the notification: " + e);
        }
        return null;
    }

    @Override public void onNotificationRemoved(StatusBarNotification gone) {
        if (gone != null && Ring.reads(gone.getPackageName()) && ClipService.instance != null) ClipService.instance.ring.noticeGone(gone);
    }

    @Override public void onNotificationPosted(StatusBarNotification posted) {
        ClipService service = ClipService.instance;
        if (posted != null && Ring.reads(posted.getPackageName()) && service != null) {
            service.ring.noticed(posted);
            return;
        }
        if (posted == null || !APPS.contains(posted.getPackageName()) || service == null || !service.sendsWhatsAppCodes()) return;
        Notification n = posted.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) return;

        CharSequence text = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT, n.extras.getCharSequence(Notification.EXTRA_TEXT));
        long time = posted.getPostTime();
        Parcelable[] bundles = Old.array(n.extras, Notification.EXTRA_MESSAGES);
        if (bundles != null && bundles.length > 0) {
            List<Notification.MessagingStyle.Message> messages = Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles);
            if (!messages.isEmpty()) {
                Notification.MessagingStyle.Message last = messages.get(messages.size() - 1);
                if (last.getSenderPerson() == null) return; // the user's own reply
                text = last.getText();
                time = last.getTimestamp();
            }
        }
        if (text == null || System.currentTimeMillis() - time > MAX_AGE_MS) return;
        Long before = handled.get(posted.getKey());
        if (before != null && before >= time) return;
        if (handled.size() > 200) handled.clear();
        handled.put(posted.getKey(), time);

        String code = LoginCode.find(text.toString());
        Log.i(PhoneLink.TAG, "WhatsApp message: " + (code != null ? "login code found" : hiddenByAndroid(text) ? "hidden by Android" : "no login code"));
        if (code == null) return;
        if (ClipService.paired(service)) service.link.sendCode(code);
        service.ring.code(code, n.extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    private static boolean hiddenByAndroid(CharSequence text) {
        int id = Resources.getSystem().getIdentifier("redacted_notification_message", "string", "android");
        return id != 0 && Resources.getSystem().getString(id).contentEquals(text);
    }
}
