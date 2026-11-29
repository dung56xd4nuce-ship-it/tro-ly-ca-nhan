package vn.troly.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.IBinder;
import android.provider.Settings;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Chế độ nghe từ khóa: nhận dạng giọng nói tiếng Việt ngay trên máy (Vosk, không cần mạng).
 * Nghe thấy từ khóa bắt đầu thì lặng lẽ ghi âm; nghe thấy từ khóa dừng thì lưu và chuyển đi chép lời.
 * Không phát ra âm thanh nào; chỉ rung nhẹ (có thể tắt).
 */
public class KeywordService extends Service {
    static final int NOTIF_ID = 50;
    private static final String CH = "nghe_tu_khoa";
    static final String STOP_CAPTURE = "vn.troly.app.KW_STOP_CAPTURE";
    static final String TURN_OFF = "vn.troly.app.KW_OFF";
    private static final long MAX_MS = 55 * 60 * 1000L;

    static volatile String state = "off";   // off | loading | listening | capturing | paused | error
    static volatile String detail = "";
    static volatile String heard = "";
    static volatile long captureStart;

    static final String ACTION_WAKE = "vn.troly.app.WAKE";
    static final int WAKE_NOTIF = 51;
    private static volatile long holdUntil;

    private volatile boolean run;
    private volatile boolean stopReq;
    private Thread th;
    private PowerManager.WakeLock wl;

    // ---------- điều khiển từ bên ngoài ----------

    static boolean start(Context ctx) {
        Context c = ctx.getApplicationContext();
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state = "error"; detail = "Chưa có quyền Micro.";
            return false;
        }
        try {
            c.startForegroundService(new Intent(c, KeywordService.class));
            return true;
        } catch (Exception e) {
            state = "error"; detail = "Máy chưa cho chạy nền lúc này. Mở app để bật lại.";
            return false;
        }
    }

    static void stop(Context c) {
        c.getApplicationContext().stopService(new Intent(c, KeywordService.class));
    }

    static boolean capturing() { return "capturing".equals(state); }

    // ---------- vòng đời ----------

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            startForeground(NOTIF_ID, build("Đang khởi động nghe từ khóa…", false), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (Exception e) {
            state = "error"; detail = "Máy chưa cho dùng micro khi chạy nền. Mở app để bật lại.";
            Notif.show(this, NOTIF_ID + 1, "Nghe từ khóa đang tắt", "Chạm để mở app và bật lại.", false);
            stopSelf();
            return;
        }
        wl = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "troly:keyword");
        wl.acquire();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (TURN_OFF.equals(a)) {
            Cfg.sp(this).edit().putBoolean("hotword", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (STOP_CAPTURE.equals(a)) {
            stopReq = true;
            return START_STICKY;
        }
        if (th == null && wl != null) {
            run = true;
            th = new Thread(this::loop, "keyword");
            th.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        run = false;
        if (th != null) {
            try { th.join(3000); } catch (InterruptedException ignored) { }
        }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) { }
        state = "off";
        MainActivity.notifyJs("kw");
        super.onDestroy();
    }

    // ---------- thông báo ----------

    private PendingIntent self(String action, int code) {
        return PendingIntent.getService(this, code, new Intent(this, KeywordService.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification build(String text, boolean cap) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "Nghe từ khóa", NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(cap ? "● Đang ghi âm" : "Trợ lý đang nghe từ khóa")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(this, 9, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        if (cap) b.addAction(new Notification.Action.Builder(null, "Dừng ghi", self(STOP_CAPTURE, 10)).build());
        b.addAction(new Notification.Action.Builder(null, "Tắt nghe", self(TURN_OFF, 11)).build());
        return b.build();
    }

    private void setState(String s, String text) {
        state = s;
        detail = text;
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, build(text, "capturing".equals(s)));
        } catch (Exception ignored) { }
        MainActivity.notifyJs("kw");
        MainActivity.notifyJs("rec");
    }

    private void buzz(long[] pattern) {
        if (!Cfg.kwVibrate(this)) return;
        try {
            ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(VibrationEffect.createWaveform(pattern, -1),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        } catch (Exception ignored) { }
    }

    // ---------- mô hình ----------

    /** Chép mô hình tiếng Việt từ trong app ra bộ nhớ máy (một lần, vài giây). */
    private File ensureModel() throws IOException {
        File dir = new File(getFilesDir(), "vosk-vn");
        File ok = new File(dir, ".ok");
        if (ok.exists()) return dir;
        deleteTree(dir);
        copyAssets(getAssets(), "vosk-vn", dir);
        if (!new File(dir, "am").exists() && !new File(dir, "conf").exists()) {
            throw new IOException("App chưa có mô hình nhận dạng tiếng Việt");
        }
        new FileOutputStream(ok).close();
        return dir;
    }

    private static void copyAssets(AssetManager am, String path, File dst) throws IOException {
        String[] list = am.list(path);
        if (list == null || list.length == 0) {
            dst.getParentFile().mkdirs();
            InputStream in = am.open(path);
            OutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                in.close();
                out.close();
            }
            return;
        }
        dst.mkdirs();
        for (String s : list) copyAssets(am, path + "/" + s, new File(dst, s));
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File x : k) deleteTree(x);
        f.delete();
    }

    // ---------- so khớp từ khóa ----------

    /** Bỏ dấu, chữ thường, coi "y" cuối âm tiết như "i" (lý = lí). */
    static String kw(String s) {
        String n = Db.norm(s).trim();
        if (n.isEmpty()) return " ";
        StringBuilder sb = new StringBuilder(" ");
        for (String t : n.split(" ")) {
            if (t.length() > 1 && t.endsWith("y") && "aeiouy".indexOf(t.charAt(t.length() - 2)) < 0) {
                t = t.substring(0, t.length() - 1) + "i";
            }
            sb.append(t).append(' ');
        }
        return sb.toString();
    }

    private static boolean matches(String heardNorm, String keyNorm) {
        return keyNorm.trim().length() > 0 && heardNorm.contains(keyNorm);
    }

    private static String field(String json, String key) {
        try { return new JSONObject(json).optString(key, ""); } catch (Exception e) { return ""; }
    }

    // ---------- vòng nghe ----------

    private boolean shouldPause() {
        if (MainActivity.live || Rec.active() || System.currentTimeMillis() < holdUntil) return true;
        int mode = ((AudioManager) getSystemService(AUDIO_SERVICE)).getMode();
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
    }

    private void loop() {
        Model model = null;
        Recognizer rec = null;
        AudioRecord ar = null;
        AacWriter aac = null;
        File file = null;
        int peak = 0;
        short[] buf = new short[3200]; // 0,2 giây
        try {
            setState("loading", "Đang nạp mô hình tiếng Việt…");
            try { LibVosk.vosk_set_log_level(-1); } catch (Throwable ignored) { }
            model = new Model(ensureModel().getAbsolutePath());
            rec = new Recognizer(model, 16000f);
            String lastKeys = "";
            while (run) {
                String kStart = kw(Cfg.kwStart(this)), kStop = kw(Cfg.kwStop(this)), kWake = kw(Cfg.kwWake(this));
                String keys = kStart + "|" + kStop + "|" + kWake;
                boolean cap = aac != null;

                if (shouldPause()) {
                    if (cap) {
                        finish(aac, file, peak);
                        aac = null; file = null;
                    }
                    if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); ar = null; }
                    if (!"paused".equals(state)) setState("paused", "Tạm dừng nghe vì micro đang được dùng (gọi điện, nói chuyện với trợ lý).");
                    lastKeys = "";
                    Thread.sleep(1000);
                    continue;
                }
                if (ar == null) {
                    int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 16000 * 2));
                    if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                        ar.release(); ar = null;
                        setState("paused", "Chưa mở được micro, đang thử lại…");
                        Thread.sleep(2000);
                        continue;
                    }
                    ar.startRecording();
                    rec.reset();
                    lastKeys = "";
                }
                if (!keys.equals(lastKeys)) {
                    lastKeys = keys;
                    setState(cap ? "capturing" : "listening", cap
                            ? "Nói «" + Cfg.kwStop(this) + "» để dừng ghi."
                            : "Nói «" + Cfg.kwWake(this) + "» để gọi trợ lý, «" + Cfg.kwStart(this) + "» để ghi âm.");
                }

                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) { Thread.sleep(50); continue; }

                if (cap) {
                    aac.write(buf, n);
                    for (int i = 0; i < n; i += 4) peak = Math.max(peak, Math.abs(buf[i]));
                }

                boolean fin = rec.acceptWaveForm(buf, n);
                String text = fin ? field(rec.getResult(), "text") : field(rec.getPartialResult(), "partial");
                if (!text.isEmpty()) heard = text;
                String h = kw(text);

                if (stopReq) {
                    stopReq = false;
                    if (cap) {
                        finish(aac, file, peak); aac = null; file = null;
                        rec.reset(); lastKeys = "";
                        buzz(new long[]{0, 70, 120, 70});
                    }
                    continue;
                }
                if (!cap && matches(h, kStart)) {
                    rec.reset();
                    File d = new File(getFilesDir(), "audio");
                    d.mkdirs();
                    file = new File(d, "note-" + System.currentTimeMillis() + ".aac");
                    aac = new AacWriter(file);
                    peak = 0;
                    captureStart = System.currentTimeMillis();
                    lastKeys = "";
                    buzz(new long[]{0, 120});
                } else if (!cap && matches(h, kWake)) {
                    rec.reset();
                    lastKeys = "";
                    // Nhả micro ngay để màn hình trò chuyện dùng; nếu trợ lý không mở được thì 10 giây sau nghe lại.
                    holdUntil = System.currentTimeMillis() + 10000;
                    try { ar.stop(); } catch (Exception ignored) { }
                    ar.release(); ar = null;
                    wake();
                } else if (cap && (matches(h, kStop) && System.currentTimeMillis() - captureStart > 1500
                        || System.currentTimeMillis() - captureStart > MAX_MS)) {
                    rec.reset();
                    finish(aac, file, peak);
                    aac = null; file = null;
                    lastKeys = "";
                    buzz(new long[]{0, 70, 120, 70});
                }
            }
        } catch (Throwable e) {
            setState("error", "Lỗi nghe từ khóa: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            run = false;
        } finally {
            if (aac != null) finish(aac, file, peak);
            if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
            if (rec != null) try { rec.close(); } catch (Throwable ignored) { }
            if (model != null) try { model.close(); } catch (Throwable ignored) { }
            if (!"error".equals(state)) state = "off";
            MainActivity.notifyJs("kw");
            MainActivity.notifyJs("rec");
            if (!run) stopSelf();
        }
    }

    /** Mở màn hình trò chuyện với trợ lý (kể cả khi khóa màn hình). */
    private void wake() {
        Intent i = new Intent(this, MainActivity.class).setAction(ACTION_WAKE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pi = PendingIntent.getActivity(this, 12, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Dự phòng khi máy chặn mở app từ nền: thông báo toàn màn hình, chạm vào là nói chuyện.
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel("goi_tro_ly", "Gọi trợ lý bằng từ khóa", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            nm.notify(WAKE_NOTIF, new Notification.Builder(this, "goi_tro_ly")
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Trợ lý đang chờ")
                    .setContentText("Chạm để nói chuyện")
                    .setCategory(Notification.CATEGORY_CALL)
                    .setAutoCancel(true)
                    .setTimeoutAfter(15000)
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true)
                    .build());
        } catch (Exception ignored) { }
        try {
            if (Settings.canDrawOverlays(this) || android.os.Build.VERSION.SDK_INT < 29) startActivity(i);
            else pi.send(); // Xiaomi cho phép nếu đã bật "Mở cửa sổ mới khi chạy nền"
        } catch (Exception ignored) { }
        buzz(new long[]{0, 40});
    }

    private void finish(AacWriter aac, File file, int peak) {
        aac.close();
        long start = captureStart;
        captureStart = 0;
        long dur = (System.currentTimeMillis() - start) / 1000;
        if (file == null || !file.exists() || file.length() < 2000 || dur < 3) {
            if (file != null) file.delete();
            return;
        }
        Brain.onRecorded(this, "note", file, start, dur, peak, null);
    }
}
