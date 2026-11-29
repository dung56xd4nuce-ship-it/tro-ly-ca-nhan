package vn.troly.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.IBinder;

/**
 * Giữ micro cho buổi nói chuyện với trợ lý khi anh chuyển sang app khác (Zalo, bản đồ…).
 * Android chỉ cho app chạy nền dùng micro khi có dịch vụ kiểu này.
 * Tự kết thúc buổi nói chuyện khi có cuộc gọi điện hoặc gọi Zalo.
 */
public class LiveService extends Service {
    private static final int NOTIF_ID = 60;
    private static final String CH = "dang_noi_chuyen", END = "vn.troly.app.LIVE_END";
    private AudioManager am;
    private AudioManager.OnModeChangedListener listener;

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, LiveService.class)); } catch (Exception ignored) { }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, LiveService.class));
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "Đang nói chuyện với trợ lý", NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        PendingIntent end = PendingIntent.getService(this, 30, new Intent(this, LiveService.class).setAction(END),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 31, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Trợ lý đang nghe")
                .setContentText("Cứ nói tiếp. Nói \"thôi\" hoặc bấm Kết thúc để dừng.")
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Kết thúc", end).build())
                .build();
        try {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (Exception e) {
            stopSelf();
            return;
        }
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        listener = mode -> {
            boolean phoneCall = mode == AudioManager.MODE_IN_CALL;
            boolean appCall = mode == AudioManager.MODE_IN_COMMUNICATION && NotifService.activeCallApp() != null;
            if (phoneCall || appCall) MainActivity.endLive();
        };
        am.addOnModeChangedListener(getMainExecutor(), listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && END.equals(intent.getAction())) {
            MainActivity.endLive();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (am != null && listener != null) try { am.removeOnModeChangedListener(listener); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
