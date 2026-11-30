package vn.troly.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.SpeakerModel;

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
    private static SpeakerModel spk;
    private static boolean spkTried;
    private static Owner owner;
    private static boolean ownerDirty = true;
    private static final java.util.Map<String, Set> cache = new java.util.HashMap<>();

    private KwModel() {}

    // ---------- mô hình Vosk ----------

    static synchronized Model model(Context ctx) throws IOException {
        if (model != null) return model;
        Context c = ctx.getApplicationContext();
        try { LibVosk.vosk_set_log_level(-1); } catch (Throwable ignored) { }
        model = new Model(ensureFiles(c, "vosk-vn", "am").getAbsolutePath());
        return model;
    }

    /** Mô hình nhận dạng người nói (có thể không có: khi đó trả null). */
    static synchronized SpeakerModel spk(Context ctx) {
        if (spk != null || spkTried) return spk;
        spkTried = true;
        try {
            spk = new SpeakerModel(ensureFiles(ctx.getApplicationContext(), "vosk-spk", "final.ext.raw").getAbsolutePath());
        } catch (Throwable e) {
            spk = null;
        }
        return spk;
    }

    // ---------- dấu vân giọng của chủ máy ----------

    static final class Owner {
        float[] center;
        float thr;
        int n;
    }

    private static float[] unit(float[] v) {
        double s = 0;
        for (float x : v) s += x * x;
        float n = (float) Math.sqrt(s + 1e-9);
        float[] o = new float[v.length];
        for (int i = 0; i < v.length; i++) o[i] = v[i] / n;
        return o;
    }

    static float cos(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        float[] x = unit(a), y = unit(b);
        float s = 0;
        for (int i = 0; i < x.length; i++) s += x[i] * y[i];
        return s;
    }

    private static float[] mean(List<float[]> vs, int skip) {
        float[] m = null;
        int n = 0;
        for (int i = 0; i < vs.size(); i++) {
            if (i == skip) continue;
            float[] u = unit(vs.get(i));
            if (m == null) m = new float[u.length];
            for (int j = 0; j < u.length; j++) m[j] += u[j];
            n++;
        }
        return n == 0 ? null : m;
    }

    /** Dấu vân giọng gom từ mọi lần dạy (cả 3 từ khóa). Cần ít nhất 3 lần nói có vân giọng. */
    static synchronized Owner owner(Context c) {
        if (!ownerDirty) return owner;
        ownerDirty = false;
        List<float[]> all = new ArrayList<>();
        for (String k : KEYS) all.addAll(get(c, k).spks);
        if (all.size() < 3) { owner = null; return null; }
        Owner o = new Owner();
        o.center = mean(all, -1);
        o.n = all.size();
        // Ngưỡng theo lần dạy điển hình (trung vị) trừ khoảng an toàn; mức sàn 45% để giọng người khác không lọt.
        List<Float> sims = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) sims.add(cos(all.get(i), mean(all, i)));
        java.util.Collections.sort(sims);
        o.thr = Math.max(0.45f, Math.min(0.8f, sims.get(sims.size() / 2) - 0.12f));
        owner = o;
        return o;
    }

    /** Chép mô hình từ trong app ra bộ nhớ máy (một lần, vài giây). */
    private static File ensureFiles(Context c, String name, String mustHave) throws IOException {
        File dir = new File(c.getFilesDir(), name);
        File ok = new File(dir, ".ok");
        if (ok.exists()) return dir;
        deleteTree(dir);
        copyAssets(c.getAssets(), name, dir);
        if (!new File(dir, mustHave).exists()) throw new IOException("App thiếu mô hình " + name);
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
        final List<float[]> spks = new ArrayList<>(); // vân giọng từng lần dạy (có thể ít hơn số mẫu)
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
            // Theo mẫu điển hình (trung vị), không theo mẫu tệ nhất; không bao giờ dưới 20%.
            List<Float> ok = new ArrayList<>();
            for (float x : confs) if (x > 0) ok.add(x);
            if (ok.isEmpty()) return 0.3f;
            java.util.Collections.sort(ok);
            return Math.max(0.2f, ok.get(ok.size() / 2) * 0.6f);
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

        /** Ngưỡng khoảng cách theo mẫu điển hình (trung vị), để một mẫu lạ không làm lỏng ngưỡng. */
        void recompute() {
            dtwThr = 0;
            if (size() < 2) return;
            List<Float> d = new ArrayList<>();
            for (int i = 0; i < size(); i++) d.add(nearest(i));
            java.util.Collections.sort(d);
            dtwThr = d.get(d.size() / 2) * 1.4f;
        }

        /** Khoảng cách từ mẫu i tới mẫu gần nó nhất. */
        float nearest(int i) {
            float best = Float.MAX_VALUE;
            for (int j = 0; j < size(); j++) {
                if (i == j) continue;
                best = Math.min(best, Math.min(Mfcc.subDtw(feats.get(i), feats.get(j)), Mfcc.subDtw(feats.get(j), feats.get(i))));
            }
            return best;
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
                    float cf = cs == null ? 0.3f : (float) cs.optDouble(i, 0.3);
                    if (cf < 0.15f) continue; // mẫu cũ không đạt: bỏ, không dùng để tính ngưỡng
                    float[][] f = read(new File(dir(c), fs.getString(i)));
                    if (f == null) continue;
                    s.feats.add(f);
                    s.files.add(fs.getString(i));
                    s.confs.add(cs == null ? 0.3f : (float) cs.optDouble(i, 0.3));
                }
            }
            JSONArray sv = o.optJSONArray("spks");
            if (sv != null) {
                for (int i = 0; i < sv.length(); i++) {
                    JSONArray v = sv.getJSONArray(i);
                    float[] f = new float[v.length()];
                    for (int j = 0; j < f.length; j++) f[j] = (float) v.getDouble(j);
                    s.spks.add(f);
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
            JSONArray sv = new JSONArray();
            for (float[] f : s.spks) {
                JSONArray v = new JSONArray();
                for (float x : f) v.put((double) x);
                sv.put(v);
            }
            o.put("spks", sv);
            sp(c).edit().putString(key, o.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Thêm một mẫu; nếu cụm từ khóa đã đổi thì bỏ mẫu cũ. */
    static synchronized Set add(Context c, String key, String phrase, float[][] feat, float conf, float[] spkVec) throws IOException {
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
        if (spkVec != null) s.spks.add(spkVec);
        while (s.spks.size() > MAX_TAKES) s.spks.remove(0);
        ownerDirty = true;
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
        ownerDirty = true;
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
