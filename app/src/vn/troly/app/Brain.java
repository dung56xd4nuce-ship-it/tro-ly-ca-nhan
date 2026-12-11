package vn.troly.app;

import android.Manifest;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.CalendarContract;
import android.provider.CallLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Phần "bộ não" chạy nền: chép lời ghi âm, rút thông tin, tổng hợp cuối ngày. */
final class Brain {
    private static final ExecutorService EX = Executors.newSingleThreadExecutor();

    private Brain() {}

    private static String fmt(String p, long ts) {
        return new SimpleDateFormat(p, new Locale("vi", "VN")).format(new Date(ts));
    }

    private static boolean granted(Context c, String perm) {
        return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------- sau khi thu âm ----------

    static void onRecorded(final Context c, final String kind, final File f, final long startTs,
                           final long dur, final int peak, final String voipApp) {
        final Db db = Db.get(c);
        final boolean call = "call".equals(kind);
        String title = call ? "Cuộc gọi " + fmt("HH:mm dd/MM", startTs) : "Ghi chú " + fmt("HH:mm dd/MM", startTs);
        String contact = voipApp == null ? "" : "qua " + voipApp;
        if (peak < 250) {
            f.delete();
            db.addRecord(kind, startTs, dur, contact, title, "", "", "error",
                    "Bản ghi toàn im lặng: máy không cho app thu micro lúc này. Kiểm tra quyền Micro và dịch vụ Trợ năng trong Cài đặt.");
            MainActivity.notifyJs("records");
            return;
        }
        final long id = db.addRecord(kind, startTs, dur, contact, title, "", f.getAbsolutePath(), "pending", "");
        MainActivity.notifyJs("records");
        EX.execute(new Runnable() {
            @Override
            public void run() {
                if (call && voipApp == null) {
                    try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                    fillFromCallLog(c, id, startTs);
                }
                process(c, id);
            }
        });
    }

    /** Lấy tên/số của cuộc gọi vừa xong từ nhật ký cuộc gọi. */
    private static void fillFromCallLog(Context c, long id, long startTs) {
        if (!granted(c, Manifest.permission.READ_CALL_LOG)) return;
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                    new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE},
                    CallLog.Calls.DATE + ">=?", new String[]{String.valueOf(startTs - 120000L)},
                    CallLog.Calls.DATE + " DESC");
            if (cur != null && cur.moveToFirst()) {
                String num = cur.getString(0), name = cur.getString(1);
                int type = cur.getInt(2);
                String dir = type == CallLog.Calls.OUTGOING_TYPE ? "gọi đi" : "gọi đến";
                ContentValues v = new ContentValues();
                v.put("number", num == null ? "" : num);
                v.put("contact", ((name == null || name.isEmpty()) ? (num == null ? "" : num) : name) + " (" + dir + ")");
                Db.get(c).updateRecord(id, v);
            }
        } catch (Exception e) {
            // không đọc được nhật ký thì bỏ qua
        } finally {
            if (cur != null) cur.close();
        }
    }

    // ---------- xử lý một bản ghi ----------

    static void kick(final Context ctx) {
        final Context c = ctx.getApplicationContext();
        EX.execute(new Runnable() {
            @Override
            public void run() {
                List<long[]> p = Db.get(c).pending();
                for (long[] r : p) process(c, r[0]);
                Db.get(c).purge();
            }
        });
    }

    static void retry(final Context ctx, final long id) {
        final Context c = ctx.getApplicationContext();
        EX.execute(new Runnable() {
            @Override
            public void run() { process(c, id); }
        });
    }

    private static void process(Context c, long id) {
        Db db = Db.get(c);
        JSONObject rec = db.record(id);
        String path = db.audioPath(id);
        if (rec.length() == 0 || path == null || path.isEmpty() || "done".equals(rec.optString("status"))) return;
        File f = new File(path);
        ContentValues v = new ContentValues();
        if (!f.exists()) {
            v.put("status", "error"); v.put("err", "Không còn file ghi âm"); v.put("audio", "");
            db.updateRecord(id, v);
            return;
        }
        PowerManager.WakeLock wl = ((PowerManager) c.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "troly:process");
        wl.acquire(6 * 60 * 1000L);
        try {
            v.put("status", "processing");
            db.updateRecord(id, v);
            db.bumpTries(id);
            MainActivity.notifyJs("records");

            boolean call = "call".equals(rec.optString("kind"));
            long ts = rec.optLong("ts");
            String who = Cfg.owner(c);
            StringBuilder p = new StringBuilder();
            p.append("Bạn là thư ký riêng của ").append(who).append(". Đây là bản ghi âm ");
            if (call) {
                p.append("một cuộc gọi điện thoại của ").append(who);
                if (!rec.optString("contact").isEmpty()) p.append(" với ").append(rec.optString("contact"));
                p.append(". Ghi âm thu bằng micro của điện thoại, nên giọng ").append(who)
                 .append(" rõ, còn giọng đầu bên kia có thể nhỏ hoặc không nghe được.");
            } else {
                p.append("một ghi chú bằng giọng nói của ").append(who).append(" (có thể là cuộc họp hoặc trao đổi trực tiếp).");
            }
            p.append("\nThời điểm ghi: ").append(fmt("EEEE, dd/MM/yyyy HH:mm", ts)).append(".\n\n")
             .append("Hãy nghe kỹ và trả về MỘT đối tượng JSON:\n")
             .append("{\"empty\": false,\n")
             .append(" \"title\": \"tiêu đề ngắn dưới 10 từ nêu nội dung chính\",\n")
             .append(" \"summary\": \"tóm tắt 2-5 câu: ai, việc gì, kết luận gì\",\n")
             .append(" \"transcript\": \"lời thoại, mỗi lượt một dòng, ghi 'Tôi:' cho ").append(who)
             .append(" và 'Bên kia:' cho người còn lại\",\n")
             .append(" \"items\": [{\"kind\": \"task|appointment|commitment|info\", \"text\": \"...\", \"person\": \"...\", \"due\": \"...\"}]}\n\n")
             .append("Quy tắc cho items:\n")
             .append("- task: việc ").append(who).append(" cần làm. appointment: lịch hẹn, cuộc họp có thời gian. ")
             .append("commitment: điều người khác hứa hoặc phải làm cho ").append(who)
             .append(". info: thông tin đáng nhớ (con số, giá, địa chỉ, số điện thoại, mã, quyết định).\n")
             .append("- text viết đủ ý để đọc riêng vẫn hiểu. person là người liên quan, không có thì để rỗng.\n")
             .append("- due dạng YYYY-MM-DD hoặc YYYY-MM-DD HH:mm, tính từ thời điểm ghi (ví dụ 'mai', 'thứ sáu này'); không có hạn thì để rỗng.\n")
             .append("- Chỉ ghi điều thực sự nghe được. Không suy đoán, không bịa. Đoạn nghe không rõ ghi [không rõ].\n")
             .append("- Nếu không có tiếng nói nào nghe được, trả về {\"empty\": true}.\n")
             .append("Viết bằng tiếng Việt có dấu.");

            JSONObject o = Gemini.parseObject(Gemini.generate(c, p.toString(), f));
            v = new ContentValues();
            if (o.optBoolean("empty")) {
                v.put("status", "done");
                v.put("summary", "Không nghe được nội dung trong bản ghi này.");
            } else {
                String title = o.optString("title").trim();
                if (!title.isEmpty()) v.put("title", title);
                v.put("summary", o.optString("summary").trim());
                v.put("transcript", o.optString("transcript").trim());
                v.put("status", "done");
                String person = rec.optString("contact").replaceAll("\\s*\\((gọi đi|gọi đến)\\)$", "");
                JSONArray items = o.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length() && i < 30; i++) {
                        JSONObject it = items.optJSONObject(i);
                        if (it == null) continue;
                        String ps = it.optString("person").trim();
                        String kd = it.optString("kind"), due = it.optString("due");
                        long rAt = Cfg.autoRemind(c) ? Reminders.auto(kd, due) : 0;
                        long iid = db.addItem(id, kd, it.optString("text"), ps.isEmpty() ? person : ps, due, ts, rAt);
                        if (iid > 0 && rAt > 0) Reminders.schedule(c, iid, rAt);
                    }
                }
                Notif.show(c, Notif.ID_SAVED, "Đã lưu: " + (title.isEmpty() ? rec.optString("title") : title),
                        o.optString("summary").trim(), false);
            }
            v.put("err", "");
            db.updateRecord(id, v);
        } catch (Exception e) {
            v = new ContentValues();
            v.put("status", "error");
            v.put("err", e.getMessage() == null ? "Lỗi không rõ" : e.getMessage());
            db.updateRecord(id, v);
        } finally {
            try { if (wl.isHeld()) wl.release(); } catch (Exception ignored) { }
            MainActivity.notifyJs("records");
        }
    }

    // ---------- tổng hợp công việc từ nhóm Zalo ----------

    /** Trạng thái lần tổng hợp Zalo gần nhất, để giao diện theo dõi. */
    static volatile JSONObject zJob = new JSONObject();
    static volatile JSONObject dJob = new JSONObject();

    /** chats rỗng = các nhóm đã chọn; days > 0 = đọc lại đúng số ngày đó, bỏ qua mốc đã tổng hợp. */
    static void zaloSummarize(final Context ctx, final List<String> chats, final int days) {
        final Context c = ctx.getApplicationContext();
        JSONObject j = new JSONObject();
        try { j.put("running", true); j.put("started", System.currentTimeMillis()); } catch (Exception ignored) { }
        zJob = j;
        MainActivity.notifyJs("zalo");
        EX.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject r = zalo(c, chats, days, true);
                try { r.put("running", false); r.put("finished", System.currentTimeMillis()); } catch (Exception ignored) { }
                zJob = r;
                MainActivity.notifyJs("zalo");
                MainActivity.notifyJs("records");
            }
        });
    }

    private static JSONObject zalo(Context c, List<String> chatsIn, int days, boolean manual) {
        JSONObject res = new JSONObject();
        try {
            List<String> chats = chatsIn == null || chatsIn.isEmpty() ? Cfg.zGroups(c) : chatsIn;
            if (chats.isEmpty()) { res.put("msg", "Chưa chọn nhóm Zalo nào. Vào Cài đặt, mục Nhóm Zalo để chọn."); return res; }
            Db db = Db.get(c);
            long now = System.currentTimeMillis();
            JSONObject last = Cfg.zLast(c);
            long floor = now - (days > 0 ? days : 3) * 86400000L;
            long since = Long.MAX_VALUE;
            for (String ch : chats) since = Math.min(since, days > 0 ? floor : Math.max(floor, last.optLong(ch, 0)));
            JSONArray ms = db.chatMessages("Zalo", chats, since, 1500);
            StringBuilder dump = new StringBuilder();
            JSONObject newest = new JSONObject();
            int n = 0;
            for (String ch : chats) {
                long from = days > 0 ? floor : Math.max(floor, last.optLong(ch, 0));
                boolean head = false;
                for (int i = 0; i < ms.length(); i++) {
                    JSONObject m = ms.optJSONObject(i);
                    if (!ch.equals(m.optString("chat")) || m.optLong("ts") <= from) continue;
                    if (!head) { dump.append("\n## Nhóm: ").append(ch).append('\n'); head = true; }
                    String t = m.optString("text").replace('\n', ' ');
                    if (t.length() > 600) t = t.substring(0, 600) + "…";
                    dump.append("- ").append(fmt("dd/MM HH:mm", m.optLong("ts"))).append(' ')
                        .append(m.optString("sender")).append(": ").append(t).append('\n');
                    newest.put(ch, Math.max(newest.optLong(ch, 0), m.optLong("ts")));
                    n++;
                }
            }
            res.put("n", n);
            if (n == 0) { res.put("msg", "Chưa có tin nhắn mới trong các nhóm đã chọn."); return res; }
            String who = Cfg.owner(c);
            StringBuilder open = new StringBuilder();
            JSONArray op = db.items("", true, 80);
            for (int i = 0; i < op.length(); i++) {
                JSONObject x = op.optJSONObject(i);
                open.append("- [id ").append(x.optLong("id")).append("] ").append(x.optString("text"));
                if (!x.optString("person").isEmpty()) open.append(" — ").append(x.optString("person"));
                if (!x.optString("due").isEmpty()) open.append(" — hạn ").append(x.optString("due"));
                open.append('\n');
            }
            String prompt = "Bạn là thư ký điều phối công việc của " + who + " (giám sát thi công, Ban QLDA). Dưới đây là tin nhắn các nhóm Zalo công việc, "
                    + "tính đến " + fmt("EEEE, dd/MM/yyyy HH:mm", now) + ". Hãy biến chúng thành danh sách đầu việc rõ ràng để theo dõi và kiểm soát.\n"
                    + "Trả về MỘT đối tượng JSON:\n"
                    + "{\"summary\": \"3-6 câu: tình hình chung, việc gấp, vướng mắc\",\n"
                    + " \"groups\": [{\"name\": \"tên nhóm\", \"summary\": \"1-3 câu\"}],\n"
                    + " \"items\": [{\"type\": \"viec|lich|theo_doi|ghi_chu\", \"text\": \"...\", \"area\": \"...\", \"person\": \"...\", \"due\": \"...\", \"urgent\": false, \"group\": \"tên nhóm\"}],\n"
                    + " \"done_ids\": [id các việc đang mở mà tin nhắn báo RÕ là đã xong]}\n"
                    + "Phân loại:\n"
                    + "- viec: việc " + who + " phải tự làm, duyệt, kiểm tra, trả lời, xử lý (được giao, được hỏi, được nhắc tên, hoặc thuộc phần giám sát hiện trường / duyệt biện pháp thi công).\n"
                    + "- lich: họp, kiểm tra, nghiệm thu, đổ bê tông… có thời điểm cụ thể mà " + who + " cần có mặt hoặc nắm.\n"
                    + "- theo_doi: việc NGƯỜI KHÁC (nhà thầu, đồng nghiệp) nhận làm, được giao, hoặc " + who + " đang chờ họ phản hồi / gửi hồ sơ; person = người hoặc đơn vị chịu trách nhiệm.\n"
                    + "- ghi_chu: thông tin, số liệu, quyết định, thay đổi thiết kế đáng nhớ, không cần hành động.\n"
                    + "Cách viết:\n"
                    + "- text ngắn gọn, bắt đầu bằng động từ (Kiểm tra, Duyệt, Gửi, Nhắc, Nghiệm thu…), đọc riêng vẫn hiểu; KHÔNG lặp lại vị trí và tên người trong text nếu đã ghi ở area/person.\n"
                    + "- area: hạng mục / vị trí / lô (ví dụ \"LK15 · sàn tầng 2\"), không có thì để rỗng.\n"
                    + "- due: YYYY-MM-DD hoặc YYYY-MM-DD HH:mm, quy đổi \"mai\", \"thứ 6\", \"sáng nay\" theo ngày của tin nhắn; không có hạn thì để rỗng.\n"
                    + "- urgent = true khi tin nhắn nói gấp, ngay, trong hôm nay, đã quá hạn, hoặc liên quan an toàn, sự cố, chất lượng.\n"
                    + "- Gộp các tin nói cùng một việc thành một mục. Việc đã báo xong trong tin nhắn thì không tạo mục mới; nếu trùng việc đang mở thì đưa id vào done_ids.\n"
                    + "- Không tạo lại việc đã có trong 'Việc đang mở'. Bỏ qua chào hỏi, cảm ơn, sticker, tin tự động. Chỉ dựa vào tin nhắn, không bịa.\n"
                    + "Viết tiếng Việt có dấu.\n\n# Việc đang mở\n" + open + "\n# Tin nhắn\n" + dump;
            JSONObject o = Gemini.parseObject(Gemini.generate(c, prompt, null));
            StringBuilder sum = new StringBuilder(o.optString("summary").trim());
            JSONArray gs = o.optJSONArray("groups");
            if (gs != null) for (int i = 0; i < gs.length(); i++) {
                JSONObject g = gs.optJSONObject(i);
                if (g != null && !g.optString("summary").isEmpty())
                    sum.append("\n\n• ").append(g.optString("name")).append(": ").append(g.optString("summary"));
            }
            // Việc đang mở được báo xong trong nhóm
            JSONArray closed = closeDone(c, db, o.optJSONArray("done_ids"));
            if (closed.length() > 0) {
                sum.append("\n\n✓ Tự đánh dấu xong theo tin nhắn nhóm:");
                for (int i = 0; i < closed.length(); i++) sum.append("\n- ").append(closed.optString(i));
            }
            String names = String.join(", ", chats);
            if (names.length() > 60) names = names.substring(0, 60) + "…";
            long id = db.addRecord("zalo", now, 0, names, "Việc từ Zalo · " + names, sum.toString(), "", "done", "");
            ContentValues v = new ContentValues();
            v.put("transcript", dump.length() > 30000 ? dump.substring(dump.length() - 30000) : dump.toString());
            db.updateRecord(id, v);
            JSONArray added = saveItems(c, db, id, o.optJSONArray("items"), chats.size() == 1 ? chats.get(0) : "", now);
            res.put("closed", closed);
            for (String ch : chats) if (newest.has(ch)) last.put(ch, newest.optLong(ch));
            Cfg.setZLast(c, last);
            res.put("recordId", id);
            res.put("summary", sum.toString());
            res.put("items", added);
            if (!manual)
                Notif.show(c, Notif.ID_ZALO, "Việc từ Zalo: " + added.length() + " mục mới", o.optString("summary").trim(), false);
        } catch (Exception e) {
            try { res.put("err", e.getMessage() == null ? "Lỗi không rõ" : e.getMessage()); } catch (Exception ignored) { }
        }
        return res;
    }

    /** Đánh dấu xong các việc đang mở mà nguồn tin báo đã xong. */
    static JSONArray closeDone(Context c, Db db, JSONArray ids) {
        JSONArray closed = new JSONArray();
        if (ids != null) for (int i = 0; i < ids.length(); i++) {
            long xid = ids.optLong(i);
            JSONObject x = xid > 0 ? db.item(xid) : null;
            if (x == null || !x.has("id") || x.optInt("done") == 1) continue;
            db.setDone(xid, true);
            Reminders.cancel(c, xid);
            closed.put(x.optString("text"));
        }
        return closed;
    }

    /** Lưu các mục dạng {type: viec|lich|theo_doi|ghi_chu|da_xong, text, area, person, due, urgent, group} vào tab Việc. */
    static JSONArray saveItems(Context c, Db db, long recordId, JSONArray items, String defSrc, long now) throws Exception {
        JSONArray added = new JSONArray();
        if (items == null) return added;
        for (int i = 0; i < items.length() && i < 60; i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            String text = it.optString("text").trim();
            if (text.isEmpty() || db.hasOpenItem(text)) continue;
            String ty = it.optString("type", it.optString("kind"));
            boolean doneNow = "da_xong".equals(ty) || "done".equals(ty);
            String kd = "lich".equals(ty) || "appointment".equals(ty) ? "appointment"
                    : "theo_doi".equals(ty) || "commitment".equals(ty) ? "commitment"
                    : "ghi_chu".equals(ty) || "info".equals(ty) ? "info" : "task";
            String due = it.optString("due");
            long rAt = !doneNow && Cfg.autoRemind(c) ? Reminders.auto(kd, due) : 0;
            String grp = it.optString("group");
            if (grp.isEmpty()) grp = defSrc;
            long iid = db.addItem(recordId, kd, text, it.optString("person"), due, now, rAt,
                    Db.stOf(kd), !doneNow && it.optBoolean("urgent"), grp, it.optString("area"));
            if (iid <= 0) continue;
            if (doneNow) db.setDone(iid, true);
            else if (rAt > 0) Reminders.schedule(c, iid, rAt);
            JSONObject a = new JSONObject();
            a.put("kind", doneNow ? "done" : kd); a.put("text", text); a.put("person", it.optString("person"));
            a.put("due", due); a.put("group", grp); a.put("area", it.optString("area"));
            a.put("urgent", it.optBoolean("urgent"));
            added.put(a);
        }
        return added;
    }

    static String openList(Db db) {
        StringBuilder open = new StringBuilder();
        JSONArray op = db.items("", true, 80);
        for (int i = 0; i < op.length(); i++) {
            JSONObject x = op.optJSONObject(i);
            open.append("- [id ").append(x.optLong("id")).append("] ").append(x.optString("text"));
            if (!x.optString("person").isEmpty()) open.append(" — ").append(x.optString("person"));
            if (!x.optString("due").isEmpty()) open.append(" — hạn ").append(x.optString("due"));
            open.append('\n');
        }
        return open.toString();
    }

    static final String ITEM_RULES =
            "Phân loại items:\n"
            + "- viec: việc chủ nhân phải tự làm, duyệt, kiểm tra, trả lời, xử lý.\n"
            + "- lich: họp, kiểm tra, nghiệm thu, đổ bê tông… có thời điểm cụ thể.\n"
            + "- theo_doi: việc NGƯỜI KHÁC (nhà thầu, đồng nghiệp) nhận làm, được giao, hoặc đang chờ họ phản hồi / gửi hồ sơ; person = người hoặc đơn vị chịu trách nhiệm.\n"
            + "- ghi_chu: thông tin, số liệu, quyết định, thay đổi thiết kế đáng nhớ, không cần hành động.\n"
            + "Cách viết: text ngắn gọn, bắt đầu bằng động từ, đọc riêng vẫn hiểu, không lặp vị trí và tên người nếu đã ghi ở area/person. "
            + "area = hạng mục / vị trí / lô (ví dụ \"LK15 · sàn tầng 2\"). due = YYYY-MM-DD hoặc YYYY-MM-DD HH:mm, quy đổi \"mai\", \"thứ 6\" theo ngày của nguồn tin; không có thì rỗng. "
            + "urgent = true khi gấp, trong hôm nay, quá hạn, hoặc liên quan an toàn, sự cố, chất lượng. "
            + "Gộp các tin nói cùng một việc. Việc đang mở mà nguồn tin báo RÕ đã xong thì đưa id vào done_ids. "
            + "Không tạo lại việc đã có trong 'Việc đang mở'. Bỏ qua chào hỏi, quảng cáo, OTP, tin tự động. Chỉ dựa vào dữ liệu, không bịa.\n";

    // ---------- tổng hợp cuối ngày ----------

    static void runDaily(final Context ctx, final boolean manual) {
        final Context c = ctx.getApplicationContext();
        EX.execute(new Runnable() {
            @Override
            public void run() { daily(c, manual); }
        });
    }

    private static long startOfDay() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static void daily(Context c, boolean manual) {
        JSONObject st = new JSONObject();
        try { st.put("running", true); st.put("started", System.currentTimeMillis()); } catch (Exception ignored) { }
        dJob = st;
        try {
            daily0(c, manual);
        } catch (Exception e) {
            try { JSONObject r = new JSONObject(); r.put("err", String.valueOf(e.getMessage())); dJob = r; } catch (Exception ignored) { }
        }
        try {
            JSONObject r = dJob;
            if (r == st) r = new JSONObject();
            r.put("running", false); r.put("finished", System.currentTimeMillis());
            dJob = r;
        } catch (Exception ignored) { }
        MainActivity.notifyJs("daily");
    }

    private static void daily0(Context c, boolean manual) {
        if (!Cfg.zGroups(c).isEmpty()) {
            JSONObject z = zalo(c, null, 0, false);
            zJob = z;
        }
        Db db = Db.get(c);
        long day = startOfDay(), now = System.currentTimeMillis();
        String who = Cfg.owner(c);
        StringBuilder d = new StringBuilder();
        int n = 0;

        JSONArray msgs = db.messages(day, null, 150);
        d.append("# Tin nhắn nhận được\n");
        for (int i = msgs.length() - 1; i >= 0; i--) {
            JSONObject m = msgs.optJSONObject(i);
            String t = m.optString("text").replace('\n', ' ');
            if (t.length() > 220) t = t.substring(0, 220) + "…";
            d.append("- ").append(fmt("HH:mm", m.optLong("ts"))).append(" [").append(m.optString("app")).append("] ")
             .append(m.optString("sender")).append(": ").append(t).append('\n');
            n++;
        }

        d.append("\n# Cuộc gọi và ghi chú đã ghi âm\n");
        JSONArray recs = db.records("", 60);
        for (int i = recs.length() - 1; i >= 0; i--) {
            JSONObject r = recs.optJSONObject(i);
            if (r.optLong("ts") < day || "daily".equals(r.optString("kind")) || !"done".equals(r.optString("status"))) continue;
            d.append("- ").append(fmt("HH:mm", r.optLong("ts"))).append(' ').append(r.optString("title"));
            if (!r.optString("contact").isEmpty()) d.append(" (").append(r.optString("contact")).append(')');
            d.append(": ").append(r.optString("summary")).append('\n');
            n++;
        }

        if (granted(c, Manifest.permission.READ_CALL_LOG)) {
            d.append("\n# Nhật ký cuộc gọi\n");
            Cursor cur = null;
            try {
                cur = c.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                        new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION},
                        CallLog.Calls.DATE + ">=?", new String[]{String.valueOf(day)}, CallLog.Calls.DATE + " ASC");
                int k = 0;
                while (cur != null && cur.moveToNext() && k++ < 60) {
                    String name = cur.getString(1);
                    int type = cur.getInt(2);
                    String kind = type == CallLog.Calls.OUTGOING_TYPE ? "gọi đi" : type == CallLog.Calls.MISSED_TYPE ? "nhỡ" : "gọi đến";
                    d.append("- ").append(fmt("HH:mm", cur.getLong(3))).append(' ').append(kind).append(": ")
                     .append(name == null || name.isEmpty() ? cur.getString(0) : name)
                     .append(" (").append(cur.getLong(4)).append("s)\n");
                    n++;
                }
            } catch (Exception e) {
                // bỏ qua
            } finally {
                if (cur != null) cur.close();
            }
        }

        if (granted(c, Manifest.permission.READ_CALENDAR)) {
            d.append("\n# Lịch hôm nay và ngày mai\n");
            Cursor cur = null;
            try {
                Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
                ContentUris.appendId(b, day);
                ContentUris.appendId(b, day + 2 * 86400000L);
                cur = c.getContentResolver().query(b.build(),
                        new String[]{CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.EVENT_LOCATION},
                        null, null, CalendarContract.Instances.BEGIN + " ASC");
                int k = 0;
                while (cur != null && cur.moveToNext() && k++ < 40) {
                    d.append("- ").append(fmt("dd/MM HH:mm", cur.getLong(1))).append(' ').append(cur.getString(0));
                    String loc = cur.getString(2);
                    if (loc != null && !loc.isEmpty()) d.append(" @ ").append(loc);
                    d.append('\n');
                    n++;
                }
            } catch (Exception e) {
                // bỏ qua
            } finally {
                if (cur != null) cur.close();
            }
        }

        d.append("\n# Việc đang mở\n").append(openList(db));

        if (n == 0) {
            try { JSONObject r = new JSONObject(); r.put("msg", "Hôm nay chưa có tin nhắn, cuộc gọi hay lịch nào được ghi nhận."); dJob = r; } catch (Exception ignored) { }
            if (manual) {
                db.addRecord("daily", now, 0, "", "Tổng hợp ngày " + fmt("dd/MM", now),
                        "Hôm nay chưa có tin nhắn, cuộc gọi hay lịch nào được ghi nhận.", "", "done", "");
                MainActivity.notifyJs("records");
            }
            return;
        }

        String prompt = "Bạn là thư ký điều phối công việc của " + who + " (giám sát thi công, Ban QLDA). Dưới đây là dữ liệu trong ngày "
                + fmt("EEEE, dd/MM/yyyy HH:mm", now) + ". Biến chúng thành danh sách đầu việc để theo dõi. Trả về MỘT đối tượng JSON:\n"
                + "{\"summary\": \"3-6 câu: tình hình ngày, việc gấp, vướng mắc\",\n"
                + " \"items\": [{\"type\": \"da_xong|viec|lich|theo_doi|ghi_chu\", \"text\": \"...\", \"area\": \"...\", \"person\": \"...\", \"due\": \"...\", \"urgent\": false}],\n"
                + " \"done_ids\": [id việc đang mở đã xong theo dữ liệu]}\n"
                + "- da_xong: việc " + who + " ĐÃ làm xong trong ngày (cuộc gọi đã trao đổi xong một việc cụ thể, hồ sơ đã gửi…); KHÔNG ghi chung chung kiểu \"thực hiện các cuộc gọi\".\n"
                + ITEM_RULES.replace("chủ nhân", who)
                + "Viết tiếng Việt có dấu.\n\n" + d;
        try {
            JSONObject o = Gemini.parseObject(Gemini.generate(c, prompt, null));
            StringBuilder sum = new StringBuilder(o.optString("summary").trim());
            JSONArray closed = closeDone(c, db, o.optJSONArray("done_ids"));
            long id = db.addRecord("daily", now, 0, "", "Tổng hợp ngày " + fmt("dd/MM", now), sum.toString(), "", "done", "");
            JSONArray added = saveItems(c, db, id, o.optJSONArray("items"), "", now);
            int nd = closed.length(), nt = 0, nf = 0;
            for (int i = 0; i < added.length(); i++) {
                String k = added.optJSONObject(i).optString("kind");
                if ("done".equals(k)) nd++; else if ("commitment".equals(k)) nf++; else if (!"info".equals(k)) nt++;
            }
            sum.append("\n\nĐã chuyển sang tab Việc: ").append(nt).append(" việc cần làm, ").append(nf)
               .append(" việc theo dõi, ").append(nd).append(" việc đã xong.");
            if (closed.length() > 0) {
                sum.append("\n✓ Tự đánh dấu xong:");
                for (int i = 0; i < closed.length(); i++) sum.append("\n- ").append(closed.optString(i));
            }
            ContentValues v = new ContentValues();
            v.put("summary", sum.toString());
            db.updateRecord(id, v);
            JSONObject res = new JSONObject();
            res.put("recordId", id); res.put("summary", sum.toString()); res.put("items", added); res.put("closed", closed);
            res.put("daily", true);
            dJob = res;
            Notif.show(c, Notif.ID_DAILY, "Tổng hợp ngày " + fmt("dd/MM", now),
                    o.optString("summary").trim() + "\n" + nt + " việc cần làm, " + nf + " theo dõi.", false);
        } catch (Exception e) {
            db.addRecord("daily", now, 0, "", "Tổng hợp ngày " + fmt("dd/MM", now), "", "", "error",
                    e.getMessage() == null ? "Lỗi không rõ" : e.getMessage());
            JSONObject r = new JSONObject();
            try { r.put("err", e.getMessage() == null ? "Lỗi không rõ" : e.getMessage()); } catch (Exception ignored) { }
            dJob = r;
        }
        MainActivity.notifyJs("records");
    }
}
