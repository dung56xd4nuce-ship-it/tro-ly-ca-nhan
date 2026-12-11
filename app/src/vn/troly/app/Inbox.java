package vn.troly.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * Hộp thư nhận bản tổng hợp từ AI khác (Antigravity…) qua ntfy.sh.
 * Agent gửi: curl -T tong_hop.txt https://ntfy.sh/<mã hộp thư>. App lấy tin mới (giữ trên ntfy.sh khoảng 12 giờ)
 * khi mở app và khoảng mỗi 30 phút, rồi chia thành task trong tab Việc.
 */
public class Inbox extends BroadcastReceiver {
    static final String ACTION = "vn.troly.app.INBOX";
    static volatile JSONObject job = new JSONObject();
    private static volatile long lastRun;

    static String topic(Context c) {
        String t = Cfg.sp(c).getString("ntfyTopic", "").trim();
        return t.isEmpty() ? Secrets.ntfy() : t;
    }

    static void schedule(Context ctx) {
        Context c = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = PendingIntent.getBroadcast(c, 7, new Intent(c, Inbox.class).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        int every = Cfg.sp(c).getInt("ntfyEvery", 30);
        if (topic(c).isEmpty() || every <= 0) return;
        long ms = Math.max(15, every) * 60000L;
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + ms, ms, pi);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        final PendingResult pr = goAsync();
        Brain.EX.execute(() -> {
            try { check(c, false); } finally { pr.finish(); }
        });
    }

    /** Gọi từ giao diện hoặc khi mở app (bỏ qua nếu vừa kiểm tra trong 3 phút, trừ khi bấm tay). */
    static void checkAsync(Context ctx, boolean manual) {
        final Context c = ctx.getApplicationContext();
        if (topic(c).isEmpty()) return;
        if (!manual && System.currentTimeMillis() - lastRun < 180000L) return;
        JSONObject j = new JSONObject();
        try { j.put("running", true); } catch (Exception ignored) { }
        job = j;
        MainActivity.notifyJs("inbox");
        Brain.EX.execute(() -> check(c, manual));
    }

    private static void check(Context c, boolean manual) {
        lastRun = System.currentTimeMillis();
        JSONObject res = new JSONObject();
        try {
            String t = topic(c);
            if (t.isEmpty()) { res.put("msg", "Chưa có mã hộp thư."); return; }
            String since = Cfg.sp(c).getString("ntfySince", "");
            if (since.isEmpty()) since = "12h";
            String body = get("https://ntfy.sh/" + URLEncoder.encode(t, "UTF-8") + "/json?poll=1&since=" + URLEncoder.encode(since, "UTF-8"));
            int got = 0, items = 0;
            String lastId = null;
            JSONArray all = new JSONArray();
            for (String line : body.split("\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                JSONObject m = new JSONObject(line);
                if (!"message".equals(m.optString("event"))) continue;
                lastId = m.optString("id");
                String text = m.optString("message");
                JSONObject att = m.optJSONObject("attachment");
                if (att != null && !att.optString("url").isEmpty()) {
                    try { text = get(att.optString("url")); } catch (Exception e) { /* giữ message */ }
                }
                if (text.trim().isEmpty() || text.trim().length() < 30) { got++; continue; } // tin thử
                JSONObject r = process(c, text.trim(), m.optString("title"), m.optLong("time") * 1000L);
                JSONArray a = r.optJSONArray("items");
                if (a != null) { items += a.length(); for (int k = 0; k < a.length(); k++) all.put(a.opt(k)); }
                got++;
            }
            if (lastId != null) Cfg.sp(c).edit().putString("ntfySince", lastId).apply();
            res.put("n", got); res.put("items", all);
            Cfg.sp(c).edit().putLong("ntfyLast", System.currentTimeMillis()).apply();
            if (got == 0) res.put("msg", "Chưa có bản tổng hợp mới.");
            else if (!manual && items > 0)
                Notif.show(c, Notif.ID_ZALO, "Bản tổng hợp Zalo mới", items + " mục mới trong tab Việc.", false);
        } catch (Exception e) {
            try { res.put("err", e.getMessage() == null ? "Lỗi không rõ" : e.getMessage()); } catch (Exception ignored) { }
        } finally {
            try { res.put("running", false); res.put("finished", System.currentTimeMillis()); } catch (Exception ignored) { }
            job = res;
            MainActivity.notifyJs("inbox");
            MainActivity.notifyJs("records");
        }
    }

    private static JSONObject process(Context c, String text, String title, long ts) throws Exception {
        Db db = Db.get(c);
        long now = System.currentTimeMillis();
        String who = Cfg.owner(c);
        String prompt = "Bạn là thư ký điều phối công việc của " + who + " (giám sát thi công, Ban QLDA). Dưới đây là BẢN TỔNG HỢP tin nhắn các nhóm Zalo"
                + " do một trợ lý AI khác soạn lúc " + Brain.fmt("HH:mm dd/MM/yyyy", ts > 0 ? ts : now)
                + ". Hôm nay là " + Brain.fmt("EEEE, dd/MM/yyyy", now) + ". Biến nó thành danh sách đầu việc để theo dõi. Trả về MỘT đối tượng JSON:\n"
                + "{\"summary\": \"3-6 câu: tình hình chung, việc gấp, vướng mắc\",\n"
                + " \"items\": [{\"type\": \"viec|lich|theo_doi|ghi_chu\", \"text\": \"...\", \"area\": \"...\", \"person\": \"...\", \"due\": \"...\", \"urgent\": false, \"group\": \"tên nhóm Zalo nguồn nếu có\"}],\n"
                + " \"done_ids\": [id việc đang mở mà bản tổng hợp báo đã xong]}\n"
                + Brain.ITEM_RULES.replace("chủ nhân", who)
                + "Viết tiếng Việt có dấu.\n\n# Việc đang mở\n" + Brain.openList(db) + "\n# Bản tổng hợp\n" + text;
        JSONObject o = Gemini.parseObject(Gemini.generate(c, prompt, null));
        JSONArray closed = Brain.closeDone(c, db, o.optJSONArray("done_ids"));
        StringBuilder sum = new StringBuilder(o.optString("summary").trim());
        if (closed.length() > 0) {
            sum.append("\n\n✓ Tự đánh dấu xong:");
            for (int i = 0; i < closed.length(); i++) sum.append("\n- ").append(closed.optString(i));
        }
        String tt = title == null || title.isEmpty() ? "Bản tổng hợp từ AI" : title;
        long id = db.addRecord("zalo", now, 0, "Antigravity", tt + " · " + Brain.fmt("HH:mm dd/MM", ts > 0 ? ts : now), sum.toString(), "", "done", "");
        ContentValues v = new ContentValues();
        v.put("transcript", text.length() > 30000 ? text.substring(0, 30000) : text);
        db.updateRecord(id, v);
        JSONArray added = Brain.saveItems(c, db, id, o.optJSONArray("items"), "Tổng hợp Zalo (AI)", now);
        JSONObject r = new JSONObject();
        r.put("items", added); r.put("closed", closed); r.put("recordId", id);
        return r;
    }

    private static String get(String u) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        int code = con.getResponseCode();
        if (code != 200) throw new Exception("Hộp thư trả mã " + code);
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } finally {
            con.disconnect();
        }
    }
}
