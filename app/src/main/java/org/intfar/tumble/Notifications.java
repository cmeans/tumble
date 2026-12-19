package org.intfar.tumble;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import org.intfar.tumble.ui.MainActivity;

/** The ongoing notification Android requires while the service is running. */
final class Notifications {
    static final int ONGOING_ID = 1;
    private static final String CHANNEL = "monitoring";

    private Notifications() {
    }

    @SuppressWarnings("deprecation") // Needed before Android 8.
    static Notification ongoing(Context context, String text) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.channel_monitoring),
                    NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(context, CHANNEL);
        } else {
            builder = new Notification.Builder(context);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return builder
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(
                        context, 0, new Intent(context, MainActivity.class), flags))
                .build();
    }

    /** Removes it, in case it was updated after Android had already done that. */
    static void remove(Context context) {
        ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE))
                .cancel(ONGOING_ID);
    }

    static void update(Context context, String text) {
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        manager.notify(ONGOING_ID, ongoing(context, text));
    }
}
