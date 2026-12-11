package vn.troly.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * Giữ micro cho bản ghi âm ghi chú khi màn hình tắt hoặc anh chuyển app.
 * Thông báo để mức thấp nhất, ẩn trên màn hình khóa, không mở app khi chạm (tránh chạm nhầm trong túi).
 */
public class RecService extends Service {
    private static final int NOTIF_ID = 61;
    private static final String CH = "ghi_am_lang", STOP = "vn.troly.app.REC_STOP";

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, RecService.class)); } catch (Exception ignored) { }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, RecService.class));
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "Đang ghi âm ghi chú", NotificationManager.IMPORTANCE_MIN);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(ch);
        PendingIntent stop = PendingIntent.getService(this, 40, new Intent(this, RecService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action act = new Notification.Action.Builder(null, "Dừng và lưu", stop)
                .setAuthenticationRequired(true).build();
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Đang ghi âm")
                .setOngoing(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis())
                .setVisibility(Notification.VISIBILITY_SECRET)
                .addAction(act)
                .build();
        try {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (Exception e) {
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            Rec.stop(this);
            Rec.buzz(this, new long[]{0, 60, 80, 60});
            stopSelf();
        } else if (!Rec.active()) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }
}
