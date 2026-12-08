package org.communitycomms.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

/**
 * Notification channels (Android 8+). The app icon's dot (badge) shows while any notification of a channel with
 * badges on is posted, so status notifications that stay up (on air, path tracking, camera sharing...) use channels
 * with badges off; messages, files and alerts keep them. A channel's badge setting cannot change once it exists, so
 * those status channels have new ids and the old ones are deleted.
 */
public final class Notifs {
    /** The always-on "on air" notification (was "radio", which had the dot on). */
    public static final String STATUS = "radio_status";
    /** Messages, files and "nobody acknowledged" (before 2026-12-08 they shared the "radio" channel). */
    public static final String MESSAGES = "messages";

    private Notifs() {
    }

    /** Makes the channel if needed (Android 8+; nothing on older phones) and returns its id. */
    public static String channel(Context c, String id, String name, int importance, boolean badge, String... oldIds) {
        if (Build.VERSION.SDK_INT < 26) return id;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return id;
        if (nm.getNotificationChannel(id) == null) {
            NotificationChannel ch = new NotificationChannel(id, name, importance);
            ch.setShowBadge(badge);
            if (importance <= NotificationManager.IMPORTANCE_LOW) ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        for (String old : oldIds) {
            try {
                if (nm.getNotificationChannel(old) != null) nm.deleteNotificationChannel(old);
            } catch (RuntimeException ignored) { // a foreground service still on it: deleted next time
            }
        }
        return id;
    }

    public static String status(Context c) {
        return channel(c, STATUS, "Radio (on air)", NotificationManager.IMPORTANCE_LOW, false, "radio");
    }

    public static String messages(Context c) {
        return channel(c, MESSAGES, "Messages and files", NotificationManager.IMPORTANCE_LOW, true);
    }

    /** A status notification that stays up while something runs: no dot on the app icon. */
    public static String ongoing(Context c, String id, String name, String oldId) {
        return channel(c, id, name, NotificationManager.IMPORTANCE_LOW, false, oldId);
    }

    /**
     * Alerts get a group of their own: otherwise Android bundles them with the "on air" notification under a summary
     * of its own that keeps the alert's channel (and its dot) after the alert itself is gone.
     */
    @SuppressWarnings("deprecation")
    public static android.app.Notification.Builder grouped(android.app.Notification.Builder b) {
        if (Build.VERSION.SDK_INT >= 20) b.setGroup("ycc_alerts");
        return b;
    }

    public static void cancel(Context c, int... ids) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        for (int id : ids) nm.cancel(id);
    }
}
