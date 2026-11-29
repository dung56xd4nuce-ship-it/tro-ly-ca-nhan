package vn.troly.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Mô hình tiếng Việt dùng chung và bộ mẫu giọng từ khóa mà anh đã dạy. */
final class KwModel {
    static final String[] KEYS = {"wake", "start", "stop"};
    static final int MIN_TAKES = 3, MAX_TAKES = 8;
    private static Model model;
    private static final java.util.Map<String, Set> cache = new java.util.HashMap<>();

    private KwModel() {}

    // ---------- mô hình Vosk ----------

    static synchronized Model model(Context ctx) throws IOException {
        if (model != null) return model;
        Context c = ctx.getApplicationContext();
        try { LibVosk.vosk_set_log_level(-1); } catch (Throwable ignored) { }
        model = new Model(ensureFiles(c).getAbsolutePath());
        return model;
    }

    /** Chép mô hình từ trong app ra bộ nhớ máy (một lần, vài giây). */
    private static File ensureFiles(Context c) throws IOException {
        File dir = new File(c.getFilesDir(), "vosk-vn");
        File ok = new File(dir, ".ok");
        if (ok.exists()) return dir;
        deleteTree(dir);
        copyAssets(c.getAssets(), "vosk-vn", dir);
        if (!new File(dir, "am").exists()) throw new IOException("App chưa có mô hình nhận dạng tiếng Việt");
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

    static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File x : k) deleteTree(x);
        f.delete();
    }

    static String phrase(Context c, String key) {
        return "wake".equals(key) ? Cfg.kwWake(c) : "start".equals(key) ? Cfg.kwStart(c) : Cfg.kwStop(c);
    }

    // ---------- bộ mẫu giọng ----------

    /** Các mẫu của một từ khóa: đặc trưng giọng, điểm mô hình khi dạy, và ngưỡng suy ra từ chúng. */
    static final class Set {
        final String phrase;
        final List<float[][]> feats = new ArrayList<>();
        final List<Float> confs = new ArrayList<>();
        final List<String> files = new ArrayList<>();
        float dtwThr;

        Set(String phrase) { this.phrase = phrase; }

        int size() { return feats.size(); }

        /** Dùng được khi đủ mẫu và đúng cụm từ khóa hiện tại. */
        boolean ready(String current) {
            return size() >= MIN_TAKES && KeywordService.kw(current).equals(KeywordService.kw(phrase));
        }

        /** Ngưỡng điểm mô hình (mức 1): thấp hơn lần nói mẫu yếu nhất một khoảng an toàn. */
        float confThr() {
            float min = 1f;
            for (float x : confs) if (x > 0) min = Math.min(min, x);
            return Math.max(0.05f, min * 0.6f);
        }

        /** Độ dài mẫu dài nhất, tính bằng số mẫu âm thanh. */
        int maxSamples() {
            int m = 0;
            for (float[][] f : feats) m = Math.max(m, f.length);
            return m * Mfcc.HOP + Mfcc.WIN;
        }

        /**
         * So đoạn âm thanh vừa nghe (từ khóa nằm ở cuối) với các mẫu: chỉ lấy phần cuối dài
         * khoảng 1,6 lần mẫu dài nhất, để lời nói phía trước không làm sai lệch.
         */
        float similarity(short[] pcm, int len) {
            int[] sp = Mfcc.speechSpan(pcm, len);
            int end = sp[1], start = Math.max(sp[0], end - (int) (maxSamples() * 1.6f));
            if (end - start < Mfcc.WIN) return 0;
            return similarity(Mfcc.compute(pcm, start, end - start));
        }

        /** Độ giống với mẫu gần nhất: 1 = giống hệt, 0,5 = vừa chạm ngưỡng, 0 = khác hẳn. */
        float similarity(float[][] x) {
            float best = Float.MAX_VALUE;
            for (float[][] t : feats) best = Math.min(best, Mfcc.subDtw(t, x));
            if (dtwThr <= 0) return 0;
            return Math.max(0f, Math.min(1f, 1f - best / (2f * dtwThr)));
        }

        /** Ngưỡng khoảng cách: mẫu xa nhất so với các mẫu còn lại, cộng 35% dư. */
        void recompute() {
            dtwThr = 0;
            if (size() < 2) return;
            for (int i = 0; i < size(); i++) {
                float best = Float.MAX_VALUE;
                for (int j = 0; j < size(); j++) {
                    if (i == j) continue;
                    best = Math.min(best, Math.min(Mfcc.subDtw(feats.get(i), feats.get(j)), Mfcc.subDtw(feats.get(j), feats.get(i))));
                }
                dtwThr = Math.max(dtwThr, best);
            }
            dtwThr *= 1.35f;
        }
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("kw_mau", Context.MODE_PRIVATE);
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "kw-mau");
        d.mkdirs();
        return d;
    }

    static synchronized Set get(Context c, String key) {
        Set s = cache.get(key);
        if (s != null) return s;
        s = new Set("");
        try {
            JSONObject o = new JSONObject(sp(c).getString(key, "{}"));
            s = new Set(o.optString("phrase"));
            JSONArray fs = o.optJSONArray("files"), cs = o.optJSONArray("confs");
            if (fs != null) {
                for (int i = 0; i < fs.length(); i++) {
                    float[][] f = read(new File(dir(c), fs.getString(i)));
                    if (f == null) continue;
                    s.feats.add(f);
                    s.files.add(fs.getString(i));
                    s.confs.add(cs == null ? 0.3f : (float) cs.optDouble(i, 0.3));
                }
            }
            s.dtwThr = (float) o.optDouble("thr", 0);
            if (s.dtwThr <= 0) s.recompute();
        } catch (Exception ignored) {
            // hỏng thì coi như chưa dạy
        }
        cache.put(key, s);
        return s;
    }

    private static void save(Context c, String key, Set s) {
        try {
            JSONObject o = new JSONObject().put("phrase", s.phrase).put("thr", s.dtwThr)
                    .put("files", new JSONArray(s.files)).put("confs", new JSONArray(s.confs));
            sp(c).edit().putString(key, o.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Thêm một mẫu; nếu cụm từ khóa đã đổi thì bỏ mẫu cũ. */
    static synchronized Set add(Context c, String key, String phrase, float[][] feat, float conf) throws IOException {
        Set s = get(c, key);
        if (!KeywordService.kw(s.phrase).equals(KeywordService.kw(phrase))) {
            clear(c, key);
            s = new Set(phrase);
        }
        String name = key + "-" + System.currentTimeMillis() + ".bin";
        write(new File(dir(c), name), feat);
        s.feats.add(feat);
        s.files.add(name);
        s.confs.add(conf);
        while (s.size() > MAX_TAKES) {
            new File(dir(c), s.files.remove(0)).delete();
            s.feats.remove(0);
            s.confs.remove(0);
        }
        s.recompute();
        cache.put(key, s);
        save(c, key, s);
        return s;
    }

    static synchronized void clear(Context c, String key) {
        Set s = get(c, key);
        for (String f : s.files) new File(dir(c), f).delete();
        cache.remove(key);
        sp(c).edit().remove(key).apply();
    }

    private static void write(File f, float[][] v) throws IOException {
        DataOutputStream o = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(f)));
        try {
            o.writeInt(v.length);
            o.writeInt(v.length == 0 ? 0 : v[0].length);
            for (float[] r : v) for (float x : r) o.writeFloat(x);
        } finally {
            o.close();
        }
    }

    private static float[][] read(File f) {
        if (!f.exists()) return null;
        try {
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(f)));
            try {
                int n = in.readInt(), d = in.readInt();
                float[][] v = new float[n][d];
                for (int i = 0; i < n; i++) for (int j = 0; j < d; j++) v[i][j] = in.readFloat();
                return v;
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }
}
