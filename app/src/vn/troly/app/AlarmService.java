package vn.troly.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Đổ chuông báo thức rồi đọc to lời nhắc bằng giọng nói tiếng Việt, lặp vài lượt.
 * Hiện màn hình nhắc toàn màn hình (kể cả khi máy đang khóa).
 */
public class AlarmService extends Service {
    static final int NOTIF_ID = 40;
    private static final String CH = "nhac_viec";
    private static final int ROUNDS = 4;
    private static final AudioAttributes ALARM = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    static volatile String currentText = "";
    static volatile long currentId = 0;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final List<String> texts = new ArrayList<>();
    private TextToSpeech tts;
    private boolean ttsOk;
    private Ringtone ring;
    private PowerManager.WakeLock wl;
    private AudioFocusRequest focus;
    private int round;
    private boolean started;

    static void start(Context c, long id, String text) {
        Intent i = new Intent(c, AlarmService.class).putExtra("id", id).putExtra("text", text);
        c.startForegroundService(i);
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, AlarmService.class));
        ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private PendingIntent action(String act, long id, int code) {
        Intent i = new Intent(this, ReminderReceiver.class).setAction(act).putExtra("id", id);
        return PendingIntent.getBroadcast(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification build(long id, String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "Nhắc việc", NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null); // app tự phát chuông và giọng nói
        ch.enableVibration(false);
        ch.setBypassDnd(true);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
        Intent full = new Intent(this, AlarmActivity.class).putExtra("id", id).putExtra("text", text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        PendingIntent fpi = PendingIntent.getActivity(this, 3, full,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⏰ Nhắc việc")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setFullScreenIntent(fpi, true)
                .setContentIntent(fpi)
                .addAction(new Notification.Action.Builder(null, "Tắt", action(ReminderReceiver.DISMISS, id, 4)).build())
                .addAction(new Notification.Action.Builder(null, "Báo lại 10 phút", action(ReminderReceiver.SNOOZE, id, 5)).build())
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        long id = intent == null ? 0 : intent.getLongExtra("id", 0);
        String text = intent == null ? null : intent.getStringExtra("text");
        if (text == null || text.trim().isEmpty()) text = "Anh có một lời nhắc.";
        texts.add(text.trim());
        currentId = id;
        currentText = join();
        Notification n = build(id, currentText);
        try {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } catch (Exception e) {
            // Không lên được dịch vụ nền: vẫn hiện thông báo để không mất lời nhắc.
            Notif.show(this, NOTIF_ID + 1, "⏰ Nhắc việc", currentText, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startActivity(new Intent(this, AlarmActivity.class).putExtra("id", id).putExtra("text", currentText)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
            // máy chặn mở màn hình từ nền thì dùng thông báo toàn màn hình
        }
        AlarmActivity.refresh();
        if (!started) {
            started = true;
            begin();
        } else {
            round = 0; // lời nhắc mới đến giữa chừng: đọc lại từ đầu
        }
        return START_NOT_STICKY;
    }

    private String join() {
        if (texts.size() == 1) return texts.get(0);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) sb.append(i + 1).append(". ").append(texts.get(i)).append('\n');
        return sb.toString().trim();
    }

    private void begin() {
        wl = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "troly:alarm");
        wl.acquire(4 * 60 * 1000L);
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ALARM).build();
        am.requestAudioFocus(focus);
        // Nếu chuông báo thức đang tắt tiếng thì nâng lên mức vừa nghe được.
        int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
        if (am.getStreamVolume(AudioManager.STREAM_ALARM) < max / 2) {
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, (int) Math.ceil(max * 0.6), 0); } catch (Exception ignored) { }
        }
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(new Locale("vi", "VN"));
                ttsOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
                tts.setAudioAttributes(ALARM);
                tts.setSpeechRate(0.95f);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String u) {}
                    @Override public void onDone(String u) { h.postDelayed(AlarmService.this::step, 2500); }
                    @Override public void onError(String u) { h.postDelayed(AlarmService.this::step, 2500); }
                });
            }
        });
        step();
    }

    /** Một lượt: chuông 4 giây rồi đọc lời nhắc. Hết số lượt thì để lại thông báo nhắc thường. */
    private void step() {
        if (round >= ROUNDS) {
            Notif.show(this, NOTIF_ID + 1, "⏰ Nhắc việc lúc " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date()),
                    currentText, false);
            stopSelf();
            return;
        }
        round++;
        playRing();
        vibrate();
        h.postDelayed(() -> {
            stopRing();
            speak();
        }, 4000);
    }

    private void speak() {
        String who = Cfg.owner(this);
        String say = "Nhắc " + who + ". " + currentText.replace('\n', ' ');
        if (tts != null && ttsOk) {
            Bundle p = new Bundle();
            p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
            tts.speak(say, TextToSpeech.QUEUE_FLUSH, p, "r" + round);
        } else {
            // Không có giọng tiếng Việt: kêu chuông lâu hơn thay cho giọng nói.
            playRing();
            h.postDelayed(() -> { stopRing(); h.postDelayed(this::step, 2500); }, 6000);
        }
    }

    private void playRing() {
        try {
            Uri u = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM);
            if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            ring = RingtoneManager.getRingtone(this, u);
            if (ring != null) {
                ring.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                ring.setLooping(true);
                ring.play();
            }
        } catch (Exception ignored) { }
    }

    private void stopRing() {
        try { if (ring != null) ring.stop(); } catch (Exception ignored) { }
        ring = null;
    }

    private void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 600, 400, 600, 400, 600}, -1),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        stopRing();
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Exception ignored) { }
        try { ((AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocusRequest(focus); } catch (Exception ignored) { }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) { }
        currentText = "";
        currentId = 0;
        AlarmActivity.close();
        super.onDestroy();
    }
}
