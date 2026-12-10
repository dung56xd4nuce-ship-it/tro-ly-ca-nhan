package vn.troly.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Cài đặt của app, lưu riêng trên máy. */
final class Cfg {
    static final String DEF_LIVE = "gemini-3.8-live";
    static final String DEF_TEXT = "gemini-3.7-flash";

    private Cfg() {}

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    static String key(Context c) { return sp(c).getString("key", ""); }
    static String name(Context c) { return sp(c).getString("name", ""); }
    static String liveModel(Context c) { return sp(c).getString("liveModel", DEF_LIVE); }
    static String textModel(Context c) { return sp(c).getString("textModel", DEF_TEXT); }
    static boolean autoRecord(Context c) { return sp(c).getBoolean("autoRecord", true); }
    static boolean voip(Context c) { return sp(c).getBoolean("voip", true); }
    static boolean daily(Context c) { return sp(c).getBoolean("daily", true); }
    static String dailyTime(Context c) { return sp(c).getString("dailyTime", "21:00"); }
    static int silence(Context c) {
        int v = sp(c).getInt("silence", 1300);
        return v == 900 ? 1300 : v; // 900 là mặc định cũ, hay cắt giữa câu
    }
    static boolean autoRemind(Context c) { return sp(c).getBoolean("autoRemind", true); }
    static boolean clockBackup(Context c) { return sp(c).getBoolean("clockBackup", false); }
    static boolean remindInSilent(Context c) { return sp(c).getBoolean("remindInSilent", false); }
    static boolean hotword(Context c) { return sp(c).getBoolean("hotword", false); }
    static String kwStart(Context c) { return sp(c).getString("kwStart", "trợ lý ghi âm"); }
    static String kwStop(Context c) { return sp(c).getString("kwStop", "trợ lý dừng ghi"); }
    static String kwWake(Context c) { return sp(c).getString("kwWake", "trợ lý ơi"); }
    static String kwSensitivity(Context c) { return sp(c).getString("kwSens", "vua"); }
    static boolean kwOwnerOnly(Context c) { return sp(c).getBoolean("kwOwner", true); }
    static boolean kwVibrate(Context c) { return sp(c).getBoolean("kwVibrate", true); }

    static String owner(Context c) {
        String n = name(c);
        return n.isEmpty() ? "chủ máy" : n;
    }

    /** Các nhóm / cuộc trò chuyện Zalo được chọn để tổng hợp công việc. */
    static java.util.List<String> zGroups(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(sp(c).getString("zGroups", "[]"));
            for (int i = 0; i < a.length(); i++) if (!a.optString(i).isEmpty()) out.add(a.optString(i));
        } catch (Exception ignored) { }
        return out;
    }

    static void setZGroups(Context c, org.json.JSONArray a) { sp(c).edit().putString("zGroups", a.toString()).apply(); }

    /** Mốc tin cuối đã tổng hợp của từng nhóm. */
    static org.json.JSONObject zLast(Context c) {
        try { return new org.json.JSONObject(sp(c).getString("zLast", "{}")); } catch (Exception e) { return new org.json.JSONObject(); }
    }

    static void setZLast(Context c, org.json.JSONObject o) { sp(c).edit().putString("zLast", o.toString()).apply(); }
}
