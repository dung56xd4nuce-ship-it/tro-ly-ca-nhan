package vn.troly.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/** Nhận báo thức nhắc việc và các nút Tắt / Báo lại. */
public class ReminderReceiver extends BroadcastReceiver {
    static final String FIRE = "vn.troly.app.REMIND";
    static final String DISMISS = "vn.troly.app.REMIND_OFF";
    static final String SNOOZE = "vn.troly.app.REMIND_SNOOZE";

    static final int QUIET_ID = 42;

    /** Lý do cần nhắc lặng lẽ (máy im lặng, rung, Không làm phiền, đang gọi điện), hoặc null nếu được kêu. */
    static String quietReason(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        int mode = am.getMode();
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return "đang có cuộc gọi";
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getCurrentInterruptionFilter() > NotificationManager.INTERRUPTION_FILTER_ALL) return "máy đang Không làm phiền";
        if (am.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return "máy đang im lặng";
        if (am.getRingerMode() == AudioManager.RINGER_MODE_VIBRATE) return "máy đang để rung";
        return null;
    }

    /** Nhắc lặng lẽ: không chuông, không đọc, không bật màn hình; chỉ rung nhẹ (nếu máy để rung) và để lại thông báo. */
    static void showQuiet(Context c, long id, String text, String why) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel("nhac_im_lang", "Nhắc việc khi máy im lặng", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
        Intent open = new Intent(c, MainActivity.class);
        Notification n = new Notification.Builder(c, "nhac_im_lang")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⏰ Nhắc việc")
                .setContentText(text)
                .setSubText("không kêu vì " + why)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, 6, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null, "Đã biết", act(c, DISMISS, id, 7)).build())
                .addAction(new Notification.Action.Builder(null, "Báo lại 10 phút", act(c, SNOOZE, id, 8)).build())
                .build();
        nm.notify(QUIET_ID, n);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am.getRingerMode() == AudioManager.RINGER_MODE_VIBRATE) {
            try {
                ((Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE)).vibrate(
                        VibrationEffect.createWaveform(new long[]{0, 250, 200, 250}, -1),
                        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
            } catch (Exception ignored) { }
        }
    }

    private static PendingIntent act(Context c, String a, long id, int code) {
        return PendingIntent.getBroadcast(c, code, new Intent(c, ReminderReceiver.class).setAction(a).putExtra("id", id),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        long id = i.getLongExtra("id", 0);
        if (FIRE.equals(a)) {
            String text;
            boolean loud = false;
            if (id == Reminders.TEST_ID) {
                text = "Đây là lời nhắc thử. Nếu anh nghe thấy câu này thì nhắc việc đã chạy được.";
            } else {
                JSONObject it = Db.get(c).item(id);
                if (it.length() == 0 || it.optInt("done") == 1) return;
                Db.get(c).markReminded(id);
                text = it.optString("text");
                loud = it.optInt("loud") == 1;
            }
            String why = loud || Cfg.remindInSilent(c) ? null : quietReason(c);
            if (why != null) showQuiet(c, id, text, why);
            else AlarmService.start(c, id, text);
            MainActivity.notifyJs("records");
        } else if (DISMISS.equals(a)) {
            AlarmService.stop(c);
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(QUIET_ID);
        } else if (SNOOZE.equals(a)) {
            AlarmService.stop(c);
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(QUIET_ID);
            long at = System.currentTimeMillis() + 10 * 60000L;
            if (id == Reminders.TEST_ID) Reminders.schedule(c, id, at);
            else Reminders.set(c, id, at);
            Notif.show(c, Notif.ID_SAVED, "Đã báo lại", "Sẽ nhắc lại sau 10 phút.", false);
            MainActivity.notifyJs("records");
        }
    }
}
