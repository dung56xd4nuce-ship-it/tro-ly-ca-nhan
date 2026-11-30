package vn.troly.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Recognizer;

/** Ghi một lần nói mẫu của từ khóa, kiểm tra chất lượng rồi lưu vào bộ mẫu. */
final class Enroll {
    static volatile boolean busy;
    static volatile String key = "", phase = "", msg = "";
    static volatile boolean lastOk;

    private Enroll() {}

    static JSONObject status() {
        try {
            return new JSONObject().put("busy", busy).put("key", key).put("phase", phase).put("msg", msg).put("ok", lastOk);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static JSONObject info(Context c) {
        JSONObject o = new JSONObject();
        try {
            KwModel.Owner ow = KwModel.owner(c);
            o.put("owner", new JSONObject().put("ready", ow != null).put("n", ow == null ? 0 : ow.n)
                    .put("hasModel", KwModel.spk(c) != null));
            for (String k : KwModel.KEYS) {
                KwModel.Set s = KwModel.get(c, k);
                String cur = KwModel.phrase(c, k);
                boolean same = KeywordService.kw(s.phrase).equals(KeywordService.kw(cur));
                o.put(k, new JSONObject().put("phrase", cur).put("n", same ? s.size() : 0)
                        .put("ready", s.ready(cur)).put("stale", !same && s.size() > 0).put("need", KwModel.MIN_TAKES));
            }
        } catch (Exception ignored) { }
        return o;
    }

    static boolean start(final Context ctx, final String k) {
        if (busy) return false;
        final Context c = ctx.getApplicationContext();
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            key = k; phase = "done"; lastOk = false; msg = "Chưa có quyền Micro.";
            return false;
        }
        busy = true; key = k; phase = "prepare"; msg = "Đang chuẩn bị…"; lastOk = false;
        MainActivity.notifyJs("enroll");
        new Thread(() -> {
            try {
                run(c, k);
            } catch (Throwable e) {
                done(false, "Lỗi: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }, "enroll").start();
        return true;
    }

    private static void set(String ph, String m) {
        phase = ph; msg = m;
        MainActivity.notifyJs("enroll");
    }

    private static void done(boolean ok, String m) {
        lastOk = ok; phase = "done"; msg = m; busy = false;
        MainActivity.notifyJs("enroll");
    }

    private static void run(Context c, String k) throws Exception {
        String phrase = KwModel.phrase(c, k);
        if (KeywordService.variants(c, phrase).isEmpty()) {
            done(false, "Máy không biết một số từ trong «" + phrase + "». Hãy đổi từ khóa.");
            return;
        }
        KwModel.model(c); // nạp trước để không trễ lúc ghi
        Thread.sleep(500); // chờ dịch vụ nghe nhả micro

        int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 32000));
        if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
            ar.release();
            done(false, "Không mở được micro, thử lại sau vài giây.");
            return;
        }
        Agc.on(ar);
        short[] all = new short[16000 * 5];
        int len = 0;
        short[] buf = new short[800]; // 50 ms
        java.util.List<Double> levels = new java.util.ArrayList<>();
        double quietest = Double.MAX_VALUE;
        boolean spoke = false;
        int quiet = 0, loudRun = 0;
        long lastUi = 0;
        ar.startRecording();
        set("speak", "🎙 Nói «" + phrase + "» ngay bây giờ…");
        try {
            while (len < 16000 * 4) { // tối đa 4 giây
                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) continue;
                n = Math.min(n, all.length - len);
                System.arraycopy(buf, 0, all, len, n);
                len += n;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sum / n);
                levels.add(rms);
                // Tiếng ồn nền = đoạn yên nhất đã nghe (không phụ thuộc anh nói sớm hay muộn).
                quietest = Math.min(quietest, Math.max(rms, 20));
                boolean loud = rms > Math.max(120, quietest * 2.5);
                if (loud) { if (++loudRun >= 4) spoke = true; quiet = 0; }
                else { loudRun = 0; if (spoke && ++quiet >= 14) break; } // im 0,7 giây sau khi nói là xong
                long now = System.currentTimeMillis();
                if (now - lastUi > 120) {
                    lastUi = now;
                    int bars = (int) Math.max(0, Math.min(10, Math.round(Math.log10(Math.max(rms, 1)) * 4 - 6)));
                    StringBuilder b = new StringBuilder("🎙 Nói «").append(phrase).append("» ngay bây giờ…\nÂm lượng: ");
                    for (int q = 0; q < 10; q++) b.append(q < bars ? '▮' : '▯');
                    msg = b.toString();
                }
            }
        } finally {
            try { ar.stop(); } catch (Exception ignored) { }
            ar.release();
        }
        // Đánh giá lại trên toàn bộ đoạn ghi: so mỗi khung với mức yên tĩnh (10% khung nhỏ nhất).
        double[] lv = new double[levels.size()];
        for (int i = 0; i < lv.length; i++) lv[i] = levels.get(i);
        double[] sorted = lv.clone();
        java.util.Arrays.sort(sorted);
        double floor = sorted.length == 0 ? 0 : sorted[sorted.length / 10];
        double maxLv = sorted.length == 0 ? 0 : sorted[sorted.length - 1];
        int speechFrames = 0;
        for (double x : lv) if (x > Math.max(120, floor * 2.5)) speechFrames++;
        if (speechFrames < 6) {
            done(false, maxLv < 150
                    ? "Micro gần như không thu được tiếng (to nhất chỉ " + Math.round(maxLv) + "). Kiểm tra quyền Micro, và tạm tắt nghe từ khóa rồi thử lại."
                    : "Không phân biệt được tiếng nói với tiếng ồn. Thử lại ở chỗ yên hơn, nói rõ hơn.");
            return;
        }

        int[] span = Mfcc.speechSpan(all, len);
        int sLen = span[1] - span[0];
        int peak = 0, clip = 0;
        for (int i = span[0]; i < span[1]; i++) {
            int a = Math.abs(all[i]);
            peak = Math.max(peak, a);
            if (a >= 32000) clip++;
        }
        if (sLen < 16000 * 35 / 100) { done(false, "Quá ngắn. Nói đủ cả cụm «" + phrase + "»."); return; }
        if (sLen > 16000 * 4) { done(false, "Quá dài hoặc có tiếng ồn lẫn vào. Thử lại ở chỗ yên hơn."); return; }
        if (peak < 500) { done(false, "Giọng quá nhỏ. Nói to hơn một chút."); return; }
        if (clip > 200) { done(false, "Giọng bị vỡ vì quá to hoặc quá gần micro. Lùi máy ra một chút."); return; }

        set("check", "Đang kiểm tra…");
        // Mức 1: điểm mô hình cho đúng cụm này
        JSONArray g = new JSONArray();
        for (String v : KeywordService.variants(c, phrase)) g.put(v);
        g.put("[unk]");
        Recognizer r = new Recognizer(KwModel.model(c), 16000f, g.toString());
        float conf;
        float[] spkVec = null;
        try {
            r.setWords(true);
            org.vosk.SpeakerModel sm = KwModel.spk(c);
            if (sm != null) try { r.setSpeakerModel(sm); } catch (Throwable ignored) { }
            r.acceptWaveForm(all, len);
            JSONObject res = new JSONObject(r.getFinalResult());
            conf = KeywordService.matchConf(res.optJSONArray("result"), KeywordService.kw(phrase));
            spkVec = KeywordService.spkVec(res);
        } finally {
            r.close();
        }
        // Máy chưa nghe ra đúng cụm vẫn lưu mẫu giọng (để so ở bước 2), chỉ nhắc nói rõ hơn ở lần sau.
        String warn = "";
        if (conf < 0.15f) {
            done(false, "Mẫu không đạt: máy chưa nghe ra rõ «" + phrase + "» (điểm " + Math.round(Math.max(conf, 0) * 100)
                    + "%). Nói rõ từng tiếng, liền một hơi, ở chỗ yên rồi thử lại.");
            return;
        }
        // Mức 2: đặc trưng giọng của lần nói này
        float[][] feat = Mfcc.compute(all, span[0], sLen);
        KwModel.Set before = KwModel.get(c, k);
        boolean same = KeywordService.kw(before.phrase).equals(KeywordService.kw(phrase));
        if (same && before.size() >= MIN_CHECK) {
            float sim = before.similarity(feat);
            if (sim < 0.3f) {
                done(false, "Lần này khác hẳn các lần trước (giống " + Math.round(sim * 100) + "%). Nói lại đúng cụm và cùng cách nói.");
                return;
            }
        }
                KwModel.Owner ow0 = KwModel.owner(c);
        if (ow0 != null && spkVec != null && KwModel.cos(spkVec, ow0.center) < 0.35f) {
            done(false, "Mẫu không đạt: giọng lần này khác hẳn các lần trước (có người khác nói, hoặc tiếng ồn lớn). Thử lại.");
            return;
        }
        KwModel.Set s = KwModel.add(c, k, phrase, feat, conf, spkVec);
        KwModel.Owner ow = KwModel.owner(c);
        if (spkVec == null) warn += " (Đoạn nói hơi ngắn nên chưa lấy được vân giọng.)";
        String tail = s.size() >= KwModel.MIN_TAKES
                ? (s.size() < 5 ? " Đã dùng được; nói thêm vài lần nữa sẽ chuẩn hơn." : " Đã đủ mẫu.")
                : " Cần thêm " + (KwModel.MIN_TAKES - s.size()) + " lần.";
        String own = ow == null ? " Vân giọng: cần thêm lần dạy." : " Vân giọng chủ máy: " + ow.n + " lần ✓.";
        done(true, "✓ Đã lưu mẫu " + s.size() + " (điểm mô hình " + Math.round(conf * 100) + "%)." + tail + own + warn);
    }

    private static final int MIN_CHECK = 3;
}
