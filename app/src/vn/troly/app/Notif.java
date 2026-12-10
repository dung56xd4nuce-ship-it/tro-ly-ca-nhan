package vn.troly.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Thông báo của app: đang ghi âm, đã lưu, tổng hợp cuối ngày. */
final class Notif {
    static final int ID_REC = 1, ID_SAVED = 2, ID_DAILY = 3, ID_ZALO = 4;
    private static final String CH = "troly";

    private Notif() {}

    static void show(Context c, int id, String title, String text, boolean ongoing) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CH, "Trợ lý", NotificationManager.IMPORTANCE_LOW));
            PendingIntent pi = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, CH)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setOngoing(ongoing)
                    .setAutoCancel(!ongoing)
                    .setContentIntent(pi)
                    .build();
            nm.notify(id, n);
        } catch (Exception e) {
            // chưa có quyền thông báo thì bỏ qua
        }
    }

    static void cancel(Context c, int id) {
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(id);
        } catch (Exception e) {
            // bỏ qua
        }
    }
}
