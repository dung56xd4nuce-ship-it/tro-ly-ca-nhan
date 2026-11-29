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
        short[] all = new short[16000 * 6];
        int len = 0;
        short[] buf = new short[800]; // 50 ms
        boolean spoke = false;
        int quiet = 0, loudFrames = 0;
        double noise = 0;
        int noiseN = 0;
        ar.startRecording();
        set("speak", "🎙 Nói «" + phrase + "» ngay bây giờ…");
        try {
            while (len < all.length) {
                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) continue;
                n = Math.min(n, all.length - len);
                System.arraycopy(buf, 0, all, len, n);
                len += n;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sum / n);
                if (len <= 16000 * 3 / 10) { noise += rms; noiseN++; continue; } // 0,3 giây đầu: đo tiếng ồn nền
                double floor = noiseN == 0 ? 200 : noise / noiseN;
                boolean loud = rms > Math.max(400, floor * 3);
                if (loud) { loudFrames++; quiet = 0; if (loudFrames >= 3) spoke = true; }
                else if (spoke && ++quiet >= 14) break; // im 0,7 giây sau khi nói là xong
                if (!spoke && len > 16000 * 4) break; // 4 giây không nói gì
            }
        } finally {
            try { ar.stop(); } catch (Exception ignored) { }
            ar.release();
        }
        if (!spoke) { done(false, "Không nghe thấy tiếng nói. Nói to và gần máy hơn rồi thử lại."); return; }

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
        if (peak < 1500) { done(false, "Giọng quá nhỏ. Nói to hơn một chút."); return; }
        if (clip > 200) { done(false, "Giọng bị vỡ vì quá to hoặc quá gần micro. Lùi máy ra một chút."); return; }

        set("check", "Đang kiểm tra…");
        // Mức 1: điểm mô hình cho đúng cụm này
        JSONArray g = new JSONArray();
        for (String v : KeywordService.variants(c, phrase)) g.put(v);
        g.put("[unk]");
        Recognizer r = new Recognizer(KwModel.model(c), 16000f, g.toString());
        float conf;
        try {
            r.setWords(true);
            r.acceptWaveForm(all, len);
            JSONObject res = new JSONObject(r.getFinalResult());
            conf = KeywordService.matchConf(res.optJSONArray("result"), KeywordService.kw(phrase));
        } finally {
            r.close();
        }
        if (conf < 0) {
            done(false, "Máy chưa nghe ra «" + phrase + "». Nói rõ, liền một hơi rồi thử lại.");
            return;
        }
        // Mức 2: đặc trưng giọng của lần nói này
        float[][] feat = Mfcc.compute(all, span[0], sLen);
        KwModel.Set before = KwModel.get(c, k);
        boolean same = KeywordService.kw(before.phrase).equals(KeywordService.kw(phrase));
        if (same && before.size() >= MIN_CHECK) {
            float sim = before.similarity(feat);
            if (sim < 0.15f) {
                done(false, "Lần này khác hẳn các lần trước (giống " + Math.round(sim * 100) + "%). Nói lại đúng cụm và cùng cách nói.");
                return;
            }
        }
        KwModel.Set s = KwModel.add(c, k, phrase, feat, conf);
        String tail = s.size() >= KwModel.MIN_TAKES
                ? (s.size() < 5 ? " Đã dùng được; nói thêm vài lần nữa sẽ chuẩn hơn." : " Đã đủ mẫu.")
                : " Cần thêm " + (KwModel.MIN_TAKES - s.size()) + " lần.";
        done(true, "✓ Đã lưu mẫu " + s.size() + " (điểm mô hình " + Math.round(conf * 100) + "%)." + tail);
    }

    private static final int MIN_CHECK = 3;
}
