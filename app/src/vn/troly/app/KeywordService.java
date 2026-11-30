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
    private static final String CH = "nghe_tu_khoa", CH_MIN = "nghe_tu_khoa_an";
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
    private volatile boolean near;
    private android.hardware.SensorManager sm;
    private final android.hardware.SensorEventListener prox = new android.hardware.SensorEventListener() {
        @Override
        public void onSensorChanged(android.hardware.SensorEvent e) {
            near = e.values.length > 0 && e.values[0] < Math.min(5f, e.sensor.getMaximumRange());
        }
        @Override
        public void onAccuracyChanged(android.hardware.Sensor s, int a) {}
    };
    private volatile boolean stopReq;
    private Thread th;
    private PowerManager.WakeLock wl;

    // ---------- điều khiển từ bên ngoài ----------

    static boolean start(Context ctx) {
        Context c = ctx.getApplicationContext();
        if (Pause.paused(c)) return false;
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

    static volatile boolean pendingCapture;
    /** Dịch vụ được bật chỉ để ghi âm (chế độ nghe từ khóa đang tắt): ghi xong thì tự tắt. */
    static volatile boolean captureOnly;

    /** Lệnh "ghi âm" từ hội thoại với trợ lý: dịch vụ bắt đầu ghi ngay khi micro rảnh. */
    static boolean requestCapture(Context c) {
        if (Pause.paused(c) || capturing()) return false;
        pendingCapture = true;
        if ("off".equals(state) || "error".equals(state)) {
            captureOnly = !Cfg.hotword(c);
            if (!start(c)) { pendingCapture = false; return false; }
        }
        return true;
    }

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
        try {
            sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
            android.hardware.Sensor ps = sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY, true);
            if (ps == null) ps = sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY);
            if (ps != null) sm.registerListener(prox, ps, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        } catch (Exception ignored) { }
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
        try { if (sm != null) sm.unregisterListener(prox); } catch (Exception ignored) { }
        if (th != null) {
            try { th.join(3000); } catch (InterruptedException ignored) { }
        }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) { }
        state = "off";
        captureOnly = false;
        pendingCapture = false;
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
        try { nm.deleteNotificationChannel(CH); } catch (Exception ignored) { } // kênh cũ hiện trên màn hình khóa
        NotificationChannel ch = new NotificationChannel(CH_MIN, "Nghe từ khóa (ẩn)", NotificationManager.IMPORTANCE_MIN);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(ch);
        Notification.Builder b = new Notification.Builder(this, CH_MIN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(cap ? "● Đang ghi âm" : "Trợ lý đang nghe từ khóa")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_SECRET); // không gắn hành động mở app: chạm nhầm cũng không sao
        if (cap) {
            // Phải mở khóa máy mới bấm được, tránh chạm nhầm trong túi.
            b.addAction(new Notification.Action.Builder(null, "Dừng ghi", self(STOP_CAPTURE, 10))
                    .setAuthenticationRequired(true).build());
        }
        return b.build();
    }

    private String lastNotif = "";

    private void setState(String s, String text) {
        state = s;
        detail = text;
        String key = s + "|" + text;
        if (!key.equals(lastNotif)) { // chỉ cập nhật khi nội dung thật sự đổi
            lastNotif = key;
            try {
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, build(text, "capturing".equals(s)));
            } catch (Exception ignored) { }
        }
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

    // ---------- từ điển và ngữ pháp từ khóa ----------

    private static java.util.Set<String> vocab;

    /** Từ điển của mô hình tiếng Việt (để biết từ khóa có nhận được không). */
    static synchronized java.util.Set<String> vocab(Context c) {
        if (vocab != null) return vocab;
        java.util.Set<String> v = new java.util.HashSet<>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    c.getAssets().open("vosk-vn-words.txt"), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) if (!line.isEmpty()) v.add(line);
            r.close();
        } catch (IOException ignored) {
            // không có từ điển: coi như từ nào cũng có
        }
        vocab = v;
        return v;
    }

    private static final String Y = "yýỳỷỹỵ", I = "iíìỉĩị";

    /** Các cách viết của một cụm (lý/lí, kỹ/kĩ…) mà mô hình biết. */
    static java.util.List<String> variants(Context c, String phrase) {
        java.util.Set<String> v = vocab(c);
        java.util.List<java.util.List<String>> opts = new java.util.ArrayList<>();
        for (String t : phrase.toLowerCase(java.util.Locale.ROOT).trim().split("\\s+")) {
            java.util.List<String> o = new java.util.ArrayList<>();
            o.add(t);
            char last = t.charAt(t.length() - 1);
            int yi = Y.indexOf(last), ii = I.indexOf(last);
            if (t.length() > 1 && (yi >= 0 || ii >= 0) && "aeiouyăâêôơưáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệóòỏõọốồổỗộớờởỡợúùủũụứừửữựíìỉĩịýỳỷỹỵ"
                    .indexOf(t.charAt(t.length() - 2)) < 0) {
                o.add(t.substring(0, t.length() - 1) + (yi >= 0 ? I.charAt(yi) : Y.charAt(ii)));
            }
            if (!v.isEmpty()) {
                java.util.List<String> known = new java.util.ArrayList<>();
                for (String x : o) if (v.contains(x)) known.add(x);
                if (known.isEmpty()) return new java.util.ArrayList<>(); // có từ mô hình không biết
                o = known;
            }
            opts.add(o);
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        out.add("");
        for (java.util.List<String> o : opts) {
            java.util.List<String> next = new java.util.ArrayList<>();
            for (String pre : out) for (String x : o) next.add(pre.isEmpty() ? x : pre + " " + x);
            out = next;
        }
        return out;
    }

    /** Các từ trong cụm mà mô hình không biết (rỗng nếu dùng được). */
    static java.util.List<String> unknownWords(Context c, String phrase) {
        java.util.List<String> miss = new java.util.ArrayList<>();
        java.util.Set<String> v = vocab(c);
        if (v.isEmpty()) return miss;
        for (String t : phrase.toLowerCase(java.util.Locale.ROOT).trim().split("\\s+")) {
            if (t.isEmpty()) continue;
            if (variants(c, t).isEmpty()) miss.add(t);
        }
        return miss;
    }

    private String grammar(String... phrases) {
        org.json.JSONArray a = new org.json.JSONArray();
        for (String p : phrases) for (String x : variants(this, p)) a.put(x);
        a.put("[unk]");
        return a.toString();
    }

    /** Vân giọng trong kết quả nhận dạng (null nếu đoạn nói quá ngắn). */
    static float[] spkVec(JSONObject res) {
        org.json.JSONArray a = res == null ? null : res.optJSONArray("spk");
        if (a == null || a.length() == 0) return null;
        float[] v = new float[a.length()];
        for (int i = 0; i < v.length; i++) v[i] = (float) a.optDouble(i, 0);
        return v;
    }

    /** Nới hoặc siết ngưỡng giọng chủ máy theo độ nhạy. */
    private static float ownerAdj(Context c) {
        String s = Cfg.kwSensitivity(c);
        return "cao".equals(s) ? -0.07f : "thap".equals(s) ? 0.05f : 0f;
    }

    /** Độ giống giọng mẫu tối thiểu theo độ nhạy. */
    private static float simNeed(Context c) {
        String s = Cfg.kwSensitivity(c);
        return "cao".equals(s) ? 0.30f : "thap".equals(s) ? 0.50f : 0.40f;
    }

    private static float sensFactor(Context c) {
        String s = Cfg.kwSensitivity(c);
        return "cao".equals(s) ? 0.7f : "thap".equals(s) ? 1.4f : 1f;
    }

    private static float threshold(Context c) {
        String s = Cfg.kwSensitivity(c);
        return "cao".equals(s) ? 0.12f : "thap".equals(s) ? 0.45f : 0.22f;
    }

    /** Độ tin trung bình của các từ khớp cụm khóa trong kết quả, hoặc -1 nếu không khớp. */
    static float matchConf(org.json.JSONArray words, String keyNorm) {
        String[] key = keyNorm.trim().split(" ");
        if (words == null || key.length == 0 || key[0].isEmpty()) return -1;
        for (int i = 0; i + key.length <= words.length(); i++) {
            float sum = 0f;
            boolean ok = true;
            for (int j = 0; j < key.length; j++) {
                org.json.JSONObject w = words.optJSONObject(i + j);
                if (w == null || !kw(w.optString("word")).trim().equals(key[j])) { ok = false; break; }
                sum += (float) w.optDouble("conf", 0);
            }
            if (ok) return sum / key.length;
        }
        return -1;
    }

    private static void endpointerShort(Recognizer r) {
        try {
            r.getClass().getMethod("setEndpointerMode", int.class).invoke(r, 1);
        } catch (Throwable ignored) {
            // bản thư viện cũ không có
        }
    }

    private static String field(String json, String key) {
        try { return new JSONObject(json).optString(key, ""); } catch (Exception e) { return ""; }
    }

    // ---------- vòng nghe ----------

    private boolean shouldPause() {
        if (MainActivity.live || Rec.active() || Enroll.busy || System.currentTimeMillis() < holdUntil) return true;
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
        short[] ring = new short[16000 * 4]; // 4 giây gần nhất, để so với mẫu giọng
        int ringPos = 0;
        boolean ringFull = false;
        try {
            setState("loading", "Đang nạp mô hình tiếng Việt…");
            model = KwModel.model(this);
            String lastKeys = "", lastGrammar = "";
            while (run) {
                String kStart = kw(Cfg.kwStart(this)), kStop = kw(Cfg.kwStop(this)), kWake = kw(Cfg.kwWake(this));
                String keys = kStart + "|" + kStop + "|" + kWake;
                boolean cap = aac != null;

                boolean media = !cap && !pendingCapture && ((AudioManager) getSystemService(AUDIO_SERVICE)).isMusicActive();
                if (media) {
                    if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); ar = null; }
                    if (!"paused".equals(state) || !detail.startsWith("Máy đang phát")) {
                        setState("paused", "Máy đang phát âm thanh (phim, nhạc…) nên tạm ngừng nghe từ khóa.");
                        lastKeys = "";
                    }
                    Thread.sleep(1500);
                    continue;
                }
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
                    Agc.on(ar);
                    ar.startRecording();
                    if (rec != null) rec.reset();
                    lastKeys = "";
                }
                if (!keys.equals(lastGrammar) || rec == null) {
                    lastGrammar = keys;
                    if (rec != null) rec.close();
                    rec = new Recognizer(model, 16000f, grammar(Cfg.kwWake(this), Cfg.kwStop(this)));
                    rec.setWords(true);
                    org.vosk.SpeakerModel sm = KwModel.spk(this);
                    if (sm != null) try { rec.setSpeakerModel(sm); } catch (Throwable ignored) { }
                    endpointerShort(rec);
                }
                if (!keys.equals(lastKeys)) {
                    lastKeys = keys;
                    setState(cap ? "capturing" : "listening", cap
                            ? "Nói «" + Cfg.kwStop(this) + "» để dừng ghi."
                            : captureOnly ? "Đang chuẩn bị ghi âm…" : "Nói «" + Cfg.kwWake(this) + "» để gọi trợ lý.");
                }

                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) { Thread.sleep(50); continue; }

                for (int i = 0; i < n; i++) { ring[ringPos++] = buf[i]; if (ringPos == ring.length) { ringPos = 0; ringFull = true; } }
                if (cap) {
                    aac.write(buf, n);
                    for (int i = 0; i < n; i += 4) peak = Math.max(peak, Math.abs(buf[i]));
                }

                // Chỉ so trên kết quả trọn câu (sau khi anh ngừng nói ~0,5 giây), kèm độ tin của từng từ.
                float cStart = -1, cWake = -1, cStop = -1;
                if (rec.acceptWaveForm(buf, n)) {
                    org.json.JSONObject res;
                    try { res = new JSONObject(rec.getResult()); } catch (Exception e) { res = new JSONObject(); }
                    String text = res.optString("text").trim();
                    org.json.JSONArray words = res.optJSONArray("result");
                    short[] last = null;
                    String[] keyIds = {"wake", "start", "stop"};
                    String[] keyNorms = {kWake, kStart, kStop};
                    float[] out = {-1, -1, -1};
                    String note = null;
                    String said = kw(text.replace("[unk]", " "));
                    // Cho phép một chút tiếng động lẫn vào (hơi thở, tiếng ồn ngắn), nhưng không cho lời nói khác.
                    double unkDur = 0;
                    if (words != null) for (int w = 0; w < words.length(); w++) {
                        org.json.JSONObject wo = words.optJSONObject(w);
                        if (wo != null && "[unk]".equals(wo.optString("word"))) unkDur += wo.optDouble("end", 0) - wo.optDouble("start", 0);
                    }
                    boolean extra = unkDur > 0.4;
                    // Phương án 1: so vân giọng với chủ máy (nếu đã dạy đủ và đang bật).
                    KwModel.Owner ow = Cfg.kwOwnerOnly(this) ? KwModel.owner(this) : null;
                    float spkSim = ow == null ? 1f : KwModel.cos(spkVec(res), ow.center);
                    float spkNeed = ow == null ? 0f : ow.thr + ownerAdj(this);
                    String logKey = null;
                    for (int q = 0; q < 3; q++) {
                        float c = matchConf(words, keyNorms[q]);
                        if (c < 0) continue;
                        if (logKey == null) logKey = keyIds[q];
                        // Phương án 2: cả đoạn nói phải đúng là từ khóa, không lẫn lời khác.
                        if (extra || !said.equals(keyNorms[q])) {
                            if (note == null) note = "lẫn trong câu nói khác · bỏ qua";
                            continue;
                        }
                        if (ow != null && spkSim < spkNeed) {
                            note = spkSim < 0
                                    ? "nói quá ngắn để nhận giọng · bỏ qua"
                                    : "không phải giọng chủ máy (" + Math.round(spkSim * 100) + "%, cần " + Math.round(spkNeed * 100) + "%) · bỏ qua";
                            continue;
                        }
                        KwModel.Set ms = KwModel.get(this, keyIds[q]);
                        boolean ok;
                        String info;
                        if (ms.ready(KwModel.phrase(this, keyIds[q]))) {
                            if (last == null) {
                                last = new short[ringFull ? ring.length : ringPos];
                                if (ringFull) {
                                    System.arraycopy(ring, ringPos, last, 0, ring.length - ringPos);
                                    System.arraycopy(ring, 0, last, ring.length - ringPos, ringPos);
                                } else System.arraycopy(ring, 0, last, 0, ringPos);
                            }
                            float sim = ms.similarity(last, last.length);
                            float need = simNeed(this);
                            ok = c >= ms.confThr() * sensFactor(this) && sim >= need;
                            info = "giống giọng mẫu " + Math.round(sim * 100) + "% (cần " + Math.round(need * 100) + "%), điểm mô hình " + Math.round(c * 100) + "%";
                        } else {
                            ok = c >= threshold(this);
                            info = "độ tin " + Math.round(c * 100) + "% (chưa dạy giọng)";
                        }
                        if (ow != null) info += ", giọng chủ máy " + Math.round(spkSim * 100) + "%";
                        if (ok) out[q] = c;
                        if (note == null || ok || note.startsWith("lẫn")) note = info + (ok ? " ✓" : " · bỏ qua");
                    }
                    cWake = out[0]; cStart = out[1]; cStop = out[2];
                    if (logKey != null) {
                        boolean any = out[0] >= 0 || out[1] >= 0 || out[2] >= 0;
                        KwLog.add(this, logKey, text.replace("[unk]", "…"), note == null ? "" : note, any);
                    }
                    if (!text.isEmpty() && !"[unk]".equals(text)) {
                        heard = text.replace("[unk]", "…") + " · " + (note == null ? "không đủ từ khóa" : note);
                        MainActivity.notifyJs("kw");
                    }
                }

                if (stopReq) {
                    stopReq = false;
                    if (cap) {
                        finish(aac, file, peak); aac = null; file = null;
                        rec.reset(); lastKeys = "";
                        buzz(new long[]{0, 70, 120, 70});
                        if (captureOnly) run = false;
                    }
                    continue;
                }
                if (!cap && pendingCapture) {
                    // Lệnh ghi âm đến từ hội thoại với trợ lý: bắt đầu ghi lặng lẽ và tắt màn hình.
                    pendingCapture = false;
                    rec.reset();
                    File d = new File(getFilesDir(), "audio");
                    d.mkdirs();
                    file = new File(d, "note-" + System.currentTimeMillis() + ".aac");
                    aac = new AacWriter(file);
                    peak = 0;
                    captureStart = System.currentTimeMillis();
                    lastKeys = "";
                    buzz(new long[]{0, 120});
                    CallService.lockScreen();
                } else if (!cap && cWake >= 0 && (near || captureOnly)) {
                    rec.reset();
                    heard = heard + " · máy đang úp/trong túi nên không bật trợ lý";
                    MainActivity.notifyJs("kw");
                } else if (!cap && cWake >= 0) {
                    rec.reset();
                    lastKeys = "";
                    // Nhả micro ngay để màn hình trò chuyện dùng; nếu trợ lý không mở được thì 10 giây sau nghe lại.
                    holdUntil = System.currentTimeMillis() + 10000;
                    try { ar.stop(); } catch (Exception ignored) { }
                    ar.release(); ar = null;
                    wake();
                } else if (cap && (cStop >= 0 && System.currentTimeMillis() - captureStart > 1500
                        || System.currentTimeMillis() - captureStart > MAX_MS)) {
                    rec.reset();
                    finish(aac, file, peak);
                    aac = null; file = null;
                    lastKeys = "";
                    buzz(new long[]{0, 70, 120, 70});
                    if (captureOnly) run = false; // chỉ bật để ghi âm: ghi xong thì tắt
                }
            }
        } catch (Throwable e) {
            setState("error", "Lỗi nghe từ khóa: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            run = false;
        } finally {
            if (aac != null) finish(aac, file, peak);
            if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
            if (rec != null) try { rec.close(); } catch (Throwable ignored) { }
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
