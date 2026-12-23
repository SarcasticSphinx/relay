package dev.clipbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Log;
import java.util.List;

/**
 * What Relay shows in the phone's notifications: a transfer while it runs, and each received file until the user removes
 * it. All are silent, because the card at the top of the screen has already said the same.
 */
final class Notices {
    static final String CANCEL = "dev.clipbridge.CANCEL", FILE = "file";
    private static final String RECEIVED = "received", MOVING = "moving";
    private static final int INCOMING = 1, OUTGOING = 2, PROBLEM = 3, BLUE = 0xFF1F5EFF;

    private final Service context;
    /** The transfer that Android now counts as this service's visible work, so it isn't cut off once the screen is off. */
    private int foreground;

    /** Runs while the service is still being made, so it must not ask Android for anything yet. */
    Notices(Service c) {
        context = c;
    }

    /** Android asks whether Relay may show notifications when this first happens with the app open. False if it already had. */
    static boolean prepare(Context c) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        if (m.getNotificationChannel(RECEIVED) != null) return false;
        NotificationChannel received = new NotificationChannel(RECEIVED, "Received files", NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel moving = new NotificationChannel(MOVING, "Files on their way", NotificationManager.IMPORTANCE_LOW);
        for (NotificationChannel n : List.of(received, moving)) {
            n.setSound(null, null);
            n.enableVibration(false);
            n.setShowBadge(n == received);
        }
        m.createNotificationChannels(List.of(received, moving));
        return true;
    }

    static boolean allowed(Context c) {
        return c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    static void remove(Context c, int id) {
        if (id != 0) c.getSystemService(NotificationManager.class).cancel(id);
    }

    /** A number for the notice of one file. It stays different after a restart, when older notices may still be there. */
    static int newId() {
        return (int) (System.currentTimeMillis() / 10 & 0x3fffffff) + 100;
    }

    void received(int id, Uri file, String name, long size, String from, Bitmap picture) {
        PendingIntent open = activity(OpenActivity.OPEN, file, id), folder = activity(OpenActivity.FOLDER, file, id);
        Notification.Builder b = builder(RECEIVED).setContentTitle(name).setContentText(Popup.size(size) + " · Received from " + from)
                .setContentIntent(open).setAutoCancel(true).setShowWhen(true)
                .addAction(action("Open", open)).addAction(action("Show in folder", folder));
        if (picture != null) b.setLargeIcon(picture).setStyle(new Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon((Bitmap) null));
        post(id, b);
    }

    /** Stays until the file is there: `speed` in bytes per second, or 0 while that is not known yet. */
    void progress(boolean incoming, String file, String name, long moved, long size, double speed, boolean lost) {
        int id = incoming ? INCOMING : OUTGOING;
        Notification.Builder b = builder(MOVING).setContentTitle(name)
                .setContentText(Popup.sizes(moved, size) + (lost ? " · Waiting for Wi-Fi" : speed > 0 ? " · " + Popup.size(speed) + "/s" : ""))
                .setSubText(incoming ? "Receiving" : "Sending").setOngoing(true)
                .setProgress(1000, size == 0 ? 0 : (int) (1000 * moved / size), false).setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(action("Cancel", broadcast(CANCEL, file)));
        if (foreground == 0 || foreground == id) try {
            prepare(context);
            context.startForeground(id, b.build());
            foreground = id;
            return;
        } catch (RuntimeException e) {
            Log.w(PhoneLink.TAG, "not in the foreground: " + e.getClass().getSimpleName());
        }
        post(id, b);
    }

    void progressOver(boolean incoming) {
        int id = incoming ? INCOMING : OUTGOING;
        if (foreground == id) {
            context.stopForeground(Service.STOP_FOREGROUND_REMOVE);
            foreground = 0;
        }
        manager().cancel(id);
    }

    void problem(String message) {
        post(PROBLEM, builder(RECEIVED).setContentTitle("File not transferred").setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message)).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)));
    }

    private NotificationManager manager() {
        return context.getSystemService(NotificationManager.class);
    }

    private Notification.Builder builder(String channel) {
        return new Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_relay).setColor(BLUE).setOnlyAlertOnce(true).setLocalOnly(true);
    }

    private void post(int id, Notification.Builder b) {
        prepare(context);
        manager().notify(id, b.build());
    }

    private static Notification.Action action(String title, PendingIntent does) {
        return new Notification.Action.Builder(null, title, does).build();
    }

    private PendingIntent activity(String action, Uri file, int id) {
        return PendingIntent.getActivity(context, 0, OpenActivity.intent(context, action, file, id), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent broadcast(String action, String file) {
        return PendingIntent.getBroadcast(context, 0, new Intent(action).setPackage(context.getPackageName()).setIdentifier(file).putExtra(FILE, file),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
