package vn.troly.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/** Nhật ký 20 lần nghe ra từ khóa gần nhất, kèm điểm từng bước, để chẩn đoán bật nhầm / bỏ sót. */
final class KwLog {
    private KwLog() {}

    static synchronized void add(Context c, String key, String heard, String detail, boolean ok) {
        try {
            JSONArray a = all(c);
            JSONArray out = new JSONArray();
            out.put(new JSONObject().put("ts", System.currentTimeMillis()).put("key", key)
                    .put("heard", heard).put("detail", detail).put("ok", ok));
            for (int i = 0; i < a.length() && out.length() < 20; i++) out.put(a.get(i));
            Cfg.sp(c).edit().putString("kwLog", out.toString()).apply();
        } catch (Exception ignored) { }
    }

    static synchronized JSONArray all(Context c) {
        try {
            return new JSONArray(Cfg.sp(c).getString("kwLog", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static synchronized void clear(Context c) {
        Cfg.sp(c).edit().remove("kwLog").apply();
    }
}
