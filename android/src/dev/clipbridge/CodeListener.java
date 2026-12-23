package dev.clipbridge;

import android.app.Notification;
import android.content.res.Resources;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds login codes in new WhatsApp messages. Notifications from other apps are ignored without looking at their
 * contents, and so are group chats. Nothing is stored, and nothing but the code is sent.
 */
public class CodeListener extends NotificationListenerService {
    private static final List<String> APPS = Arrays.asList("com.whatsapp", "com.whatsapp.w4b");
    private static final long MAX_AGE_MS = 2 * 60 * 1000;

    /** Time of the newest message handled per chat: WhatsApp posts the same message again when anything changes. */
    private final Map<String, Long> handled = new HashMap<>();

    @Override public void onNotificationPosted(StatusBarNotification posted) {
        ClipService service = ClipService.instance;
        if (posted == null || !APPS.contains(posted.getPackageName()) || service == null || !service.sendsWhatsAppCodes()) return;
        Notification n = posted.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) return;

        CharSequence text = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT, n.extras.getCharSequence(Notification.EXTRA_TEXT));
        long time = posted.getPostTime();
        Parcelable[] bundles = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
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
        if (code != null) service.link.sendCode(code);
    }

    private static boolean hiddenByAndroid(CharSequence text) {
        int id = Resources.getSystem().getIdentifier("redacted_notification_message", "string", "android");
        return id != 0 && Resources.getSystem().getString(id).contentEquals(text);
    }
}
