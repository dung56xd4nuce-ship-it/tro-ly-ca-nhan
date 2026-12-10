package vn.troly.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Kho dữ liệu trên máy.
 * records: mỗi cuộc gọi / ghi chú giọng nói / bản tổng hợp ngày.
 * items: việc cần làm, lịch hẹn, cam kết, thông tin rút ra từ records hoặc do người dùng nói.
 * messages: tin nhắn thu qua thông báo.
 */
final class Db extends SQLiteOpenHelper {
    private static Db inst;

    static synchronized Db get(Context c) {
        if (inst == null) inst = new Db(c.getApplicationContext());
        return inst;
    }

    private Db(Context c) { super(c, "troly.db", null, 5); }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE records(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, ts INTEGER, dur INTEGER,"
                + " contact TEXT, number TEXT, title TEXT, summary TEXT, transcript TEXT, audio TEXT,"
                + " status TEXT, err TEXT, tries INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY AUTOINCREMENT, record_id INTEGER, kind TEXT, text TEXT,"
                + " person TEXT, due TEXT, done INTEGER DEFAULT 0, ts INTEGER, remind_at INTEGER DEFAULT 0, reminded INTEGER DEFAULT 0, loud INTEGER DEFAULT 0,"
                + " st TEXT DEFAULT '', prio INTEGER DEFAULT 0, src TEXT DEFAULT '', area TEXT DEFAULT '', done_ts INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, app TEXT, sender TEXT, text TEXT, chat TEXT DEFAULT '')");
        db.execSQL("CREATE INDEX i_rec_ts ON records(ts)");
        db.execSQL("CREATE INDEX i_item_ts ON items(ts)");
        db.execSQL("CREATE INDEX i_msg_ts ON messages(ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int o, int n) {
        if (o < 2) {
            db.execSQL("ALTER TABLE items ADD COLUMN remind_at INTEGER DEFAULT 0");
            db.execSQL("ALTER TABLE items ADD COLUMN reminded INTEGER DEFAULT 0");
        }
        if (o < 3) db.execSQL("ALTER TABLE items ADD COLUMN loud INTEGER DEFAULT 0");
        if (o < 4) {
            db.execSQL("ALTER TABLE messages ADD COLUMN chat TEXT DEFAULT ''");
            db.execSQL("UPDATE messages SET chat=sender");
        }
        if (o < 5) {
            db.execSQL("ALTER TABLE items ADD COLUMN st TEXT DEFAULT ''");
            db.execSQL("ALTER TABLE items ADD COLUMN prio INTEGER DEFAULT 0");
            db.execSQL("ALTER TABLE items ADD COLUMN src TEXT DEFAULT ''");
            db.execSQL("ALTER TABLE items ADD COLUMN area TEXT DEFAULT ''");
            db.execSQL("ALTER TABLE items ADD COLUMN done_ts INTEGER DEFAULT 0");
            db.execSQL("UPDATE items SET done_ts=ts WHERE done=1");
        }
    }

    // ---------- tiện ích ----------

    /** Bỏ dấu tiếng Việt, về chữ thường, chỉ giữ chữ và số, có dấu cách hai đầu để so khớp nguyên từ. */
    static String norm(String s) {
        if (s == null) return " ";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        n = n.replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
        return " " + n.replaceAll("[^a-z0-9]+", " ").trim() + " ";
    }

    private static JSONArray rows(Cursor c) {
        JSONArray a = new JSONArray();
        try {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    String n = c.getColumnName(i);
                    switch (c.getType(i)) {
                        case Cursor.FIELD_TYPE_INTEGER: o.put(n, c.getLong(i)); break;
                        case Cursor.FIELD_TYPE_FLOAT: o.put(n, c.getDouble(i)); break;
                        case Cursor.FIELD_TYPE_NULL: o.put(n, ""); break;
                        default: o.put(n, c.getString(i));
                    }
                }
                a.put(o);
            }
        } catch (JSONException e) {
            // bỏ qua dòng lỗi
        } finally {
            c.close();
        }
        return a;
    }

    private JSONArray q(String sql, String... args) {
        return rows(getReadableDatabase().rawQuery(sql, args));
    }

    private static final String REC_COLS = "id,kind,ts,dur,contact,number,title,summary,status,err";

    // ---------- records ----------

    synchronized long addRecord(String kind, long ts, long durSec, String contact, String title,
                                String summary, String audio, String status, String err) {
        ContentValues v = new ContentValues();
        v.put("kind", kind); v.put("ts", ts); v.put("dur", durSec);
        v.put("contact", contact); v.put("number", ""); v.put("title", title);
        v.put("summary", summary); v.put("transcript", ""); v.put("audio", audio);
        v.put("status", status); v.put("err", err);
        return getWritableDatabase().insert("records", null, v);
    }

    synchronized void updateRecord(long id, ContentValues v) {
        getWritableDatabase().update("records", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void bumpTries(long id) {
        getWritableDatabase().execSQL("UPDATE records SET tries=tries+1 WHERE id=" + id);
    }

    JSONArray records(String kind, int limit) {
        if (kind == null || kind.isEmpty()) {
            return q("SELECT " + REC_COLS + " FROM records ORDER BY ts DESC LIMIT " + limit);
        }
        return q("SELECT " + REC_COLS + " FROM records WHERE kind=? ORDER BY ts DESC LIMIT " + limit, kind);
    }

    JSONObject record(long id) {
        JSONArray a = q("SELECT " + REC_COLS + ",transcript,audio FROM records WHERE id=?", String.valueOf(id));
        JSONObject o = a.optJSONObject(0);
        if (o == null) return new JSONObject();
        try {
            o.put("hasAudio", !o.optString("audio").isEmpty() && new File(o.optString("audio")).exists());
            o.remove("audio");
            o.put("items", q("SELECT id,record_id,kind,text,person,due,done,ts,remind_at,loud,st,prio,src,area,done_ts FROM items WHERE record_id=? ORDER BY id", String.valueOf(id)));
        } catch (JSONException e) {
            // không xảy ra
        }
        return o;
    }

    String audioPath(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT audio FROM records WHERE id=?", new String[]{String.valueOf(id)});
        try {
            return c.moveToFirst() ? c.getString(0) : null;
        } finally {
            c.close();
        }
    }

    /** Các bản ghi còn chờ xử lý (kể cả lỗi chưa quá 3 lần thử). */
    List<long[]> pending() {
        List<long[]> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM records WHERE audio<>'' AND (status='pending' OR (status='error' AND tries<3)) ORDER BY ts", null);
        try {
            while (c.moveToNext()) out.add(new long[]{c.getLong(0)});
        } finally {
            c.close();
        }
        return out;
    }

    synchronized void deleteRecord(long id) {
        String p = audioPath(id);
        if (p != null && !p.isEmpty()) new File(p).delete();
        SQLiteDatabase db = getWritableDatabase();
        db.delete("items", "record_id=?", new String[]{String.valueOf(id)});
        db.delete("records", "id=?", new String[]{String.valueOf(id)});
    }

    // ---------- items ----------

    synchronized long addItem(long recordId, String kind, String text, String person, String due, long ts) {
        return addItem(recordId, kind, text, person, due, ts, 0);
    }

    synchronized long addItem(long recordId, String kind, String text, String person, String due, long ts, long remindAt) {
        return addItem(recordId, kind, text, person, due, ts, remindAt, "", false, "", "");
    }

    /** Nhóm theo dõi: todo = chưa làm, follow = cần theo dõi, note = ghi chú. */
    static String stOf(String kind) {
        if ("commitment".equals(kind)) return "follow";
        if ("info".equals(kind)) return "note";
        return "todo";
    }

    synchronized long addItem(long recordId, String kind, String text, String person, String due, long ts, long remindAt,
                              String st, boolean prio, String src, String area) {
        if (text == null || text.trim().isEmpty()) return -1;
        if (!Arrays.asList("task", "appointment", "commitment", "info").contains(kind)) kind = "info";
        ContentValues v = new ContentValues();
        v.put("record_id", recordId); v.put("kind", kind); v.put("text", text.trim());
        v.put("person", person == null ? "" : person.trim()); v.put("due", due == null ? "" : due.trim());
        v.put("done", 0); v.put("ts", ts); v.put("remind_at", remindAt); v.put("reminded", 0);
        v.put("st", st == null || st.isEmpty() ? stOf(kind) : st); v.put("prio", prio ? 1 : 0);
        v.put("src", src == null ? "" : src.trim()); v.put("area", area == null ? "" : area.trim());
        return getWritableDatabase().insert("items", null, v);
    }

    boolean hasOpenItem(String text) {
        String n = norm(text);
        Cursor c = getReadableDatabase().rawQuery("SELECT text FROM items WHERE done=0 ORDER BY ts DESC LIMIT 400", null);
        try {
            while (c.moveToNext()) if (norm(c.getString(0)).equals(n)) return true;
        } finally {
            c.close();
        }
        return false;
    }

    synchronized void setDone(long id, boolean done) {
        ContentValues v = new ContentValues();
        v.put("done", done ? 1 : 0);
        v.put("done_ts", done ? System.currentTimeMillis() : 0);
        getWritableDatabase().update("items", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void setRemind(long id, long at) {
        ContentValues v = new ContentValues();
        v.put("remind_at", at); v.put("reminded", 0);
        getWritableDatabase().update("items", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void setLoud(long id, boolean loud) {
        ContentValues v = new ContentValues();
        v.put("loud", loud ? 1 : 0);
        getWritableDatabase().update("items", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void markReminded(long id) {
        ContentValues v = new ContentValues();
        v.put("reminded", 1);
        getWritableDatabase().update("items", v, "id=?", new String[]{String.valueOf(id)});
    }

    JSONObject item(long id) {
        JSONObject o = q("SELECT id,record_id,kind,text,person,due,done,ts,remind_at,reminded,loud,st,prio,src,area,done_ts FROM items WHERE id=?",
                String.valueOf(id)).optJSONObject(0);
        return o == null ? new JSONObject() : o;
    }

    /** Các mục còn mở có giờ nhắc chưa đổ chuông. */
    JSONArray pendingReminders() {
        return q("SELECT id,text,remind_at FROM items WHERE done=0 AND reminded=0 AND remind_at>0 ORDER BY remind_at LIMIT 500");
    }

    /** Sửa một mục: chỉ đổi các trường có trong o (st, prio, text, due, person, area). */
    synchronized void updateItem(long id, JSONObject o) {
        ContentValues v = new ContentValues();
        if (o.has("st")) {
            String st = o.optString("st");
            v.put("st", st);
            if ("follow".equals(st)) v.put("kind", "commitment");
            else if ("note".equals(st)) v.put("kind", "info");
            else if ("todo".equals(st)) {
                JSONObject cur = item(id);
                String k = cur.optString("kind");
                if (!"task".equals(k) && !"appointment".equals(k)) v.put("kind", "task");
            }
        }
        if (o.has("prio")) v.put("prio", o.optBoolean("prio") ? 1 : 0);
        for (String k : new String[]{"text", "due", "person", "area"}) if (o.has(k)) v.put(k, o.optString(k).trim());
        if (v.size() > 0) getWritableDatabase().update("items", v, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void deleteItem(long id) {
        getWritableDatabase().delete("items", "id=?", new String[]{String.valueOf(id)});
    }

    JSONArray items(String kind, boolean openOnly, int limit) {
        StringBuilder sql = new StringBuilder("SELECT id,record_id,kind,text,person,due,done,ts,remind_at,loud,st,prio,src,area,done_ts FROM items WHERE 1=1");
        List<String> args = new ArrayList<>();
        if (kind != null && !kind.isEmpty()) { sql.append(" AND kind=?"); args.add(kind); }
        if (openOnly) sql.append(" AND done=0");
        sql.append(" ORDER BY done, CASE WHEN due='' THEN 1 ELSE 0 END, due, ts DESC LIMIT ").append(limit);
        return q(sql.toString(), args.toArray(new String[0]));
    }

    // ---------- messages ----------

    synchronized void addMessage(long ts, String app, String sender, String text) {
        addMessage(ts, app, sender, sender, text, false);
    }

    /** exact = ts là giờ gửi thật của tin (từ MessagingStyle) nên chống trùng theo giờ chính xác. */
    synchronized void addMessage(long ts, String app, String chat, String sender, String text, boolean exact) {
        if (chat == null || chat.isEmpty()) chat = sender;
        String lo = String.valueOf(exact ? ts - 2000 : ts - 10 * 60000L);
        String hi = String.valueOf(exact ? ts + 2000 : Long.MAX_VALUE);
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM messages WHERE app=? AND chat=? AND sender=? AND text=? AND ts>? AND ts<? LIMIT 1",
                new String[]{app, chat, sender, text, lo, hi});
        try {
            if (c.moveToFirst()) return;
        } finally {
            c.close();
        }
        ContentValues v = new ContentValues();
        v.put("ts", ts); v.put("app", app); v.put("sender", sender); v.put("text", text); v.put("chat", chat);
        getWritableDatabase().insert("messages", null, v);
    }

    /** Các cuộc trò chuyện (nhóm hoặc người) của một ứng dụng, mới nhất trước. */
    JSONArray chats(String app, long since) {
        return q("SELECT chat, COUNT(*) AS n, MAX(ts) AS last FROM messages WHERE app=? AND chat<>'' AND ts>=?"
                + " GROUP BY chat ORDER BY last DESC LIMIT 120", app, String.valueOf(since));
    }

    /** Tin nhắn của các cuộc trò chuyện đã chọn, cũ trước mới sau. */
    JSONArray chatMessages(String app, List<String> chats, long since, int limit) {
        if (chats.isEmpty()) return new JSONArray();
        StringBuilder in = new StringBuilder();
        List<String> args = new ArrayList<>();
        args.add(app); args.add(String.valueOf(since));
        for (String ch : chats) { in.append(in.length() == 0 ? "?" : ",?"); args.add(ch); }
        return q("SELECT ts,chat,sender,text FROM messages WHERE app=? AND ts>? AND chat IN (" + in + ")"
                + " ORDER BY ts ASC LIMIT " + limit, args.toArray(new String[0]));
    }

    JSONArray messages(long since, String person, int limit) {
        JSONArray all = q("SELECT ts,app,sender,text,chat FROM messages WHERE ts>=? ORDER BY ts DESC LIMIT 3000", String.valueOf(since));
        if (person == null || person.trim().isEmpty()) return head(all, limit);
        String[] toks = norm(person).trim().split(" ");
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length() && out.length() < limit; i++) {
            JSONObject o = all.optJSONObject(i);
            String hay = norm(o.optString("sender") + " " + o.optString("chat"));
            boolean ok = true;
            for (String t : toks) if (!hay.contains(" " + t + " ")) { ok = false; break; }
            if (ok) out.put(o);
        }
        return out;
    }

    private static JSONArray head(JSONArray a, int n) {
        if (a.length() <= n) return a;
        JSONArray o = new JSONArray();
        for (int i = 0; i < n; i++) o.put(a.opt(i));
        return o;
    }

    // ---------- tìm kiếm ----------

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "la", "cua", "va", "co", "cho", "voi", "nao", "gi", "toi", "anh", "em", "da", "se", "khi", "o", "ve",
            "nhung", "cac", "mot", "thi", "ma", "duoc", "khong", "nay", "do", "the", "nhu", "ai", "bao", "nhieu"));

    private static int score(String hay, List<String> toks, String phrase) {
        int s = 0;
        for (String t : toks) if (hay.contains(" " + t + " ")) s++;
        if (toks.size() > 1 && hay.contains(phrase)) s += 2;
        return s;
    }

    private static final class Hit {
        final JSONObject o; final int score; final long ts;
        Hit(JSONObject o, int score) { this.o = o; this.score = score; this.ts = o.optLong("ts"); }
    }

    private static JSONArray top(List<Hit> hits, int n) {
        Collections.sort(hits, new Comparator<Hit>() {
            @Override
            public int compare(Hit a, Hit b) {
                if (a.score != b.score) return b.score - a.score;
                return Long.compare(b.ts, a.ts);
            }
        });
        JSONArray out = new JSONArray();
        for (int i = 0; i < hits.size() && i < n; i++) out.put(hits.get(i).o);
        return out;
    }

    JSONObject search(String query, int days) {
        JSONObject res = new JSONObject();
        String phrase = norm(query);
        List<String> toks = new ArrayList<>();
        List<String> all = new ArrayList<>();
        for (String t : phrase.trim().split(" ")) {
            if (t.isEmpty()) continue;
            all.add(t);
            if (!STOP.contains(t)) toks.add(t);
        }
        if (toks.isEmpty()) toks = all;
        String since = String.valueOf(days > 0 ? System.currentTimeMillis() - days * 86400000L : 0L);
        int need = Math.max(1, (toks.size() + 1) / 2);
        try {
            List<Hit> hi = new ArrayList<>();
            JSONArray it = q("SELECT id,record_id,kind,text,person,due,done,ts,remind_at,loud,st,prio,src,area,done_ts FROM items WHERE ts>=? ORDER BY ts DESC LIMIT 3000", since);
            for (int i = 0; i < it.length(); i++) {
                JSONObject o = it.optJSONObject(i);
                int s = toks.isEmpty() ? 1 : score(norm(o.optString("text") + " " + o.optString("person")), toks, phrase);
                if (s >= need) hi.add(new Hit(o, s));
            }
            res.put("items", top(hi, 15));

            List<Hit> hr = new ArrayList<>();
            JSONArray rc = q("SELECT id,kind,ts,dur,contact,title,summary,transcript FROM records WHERE ts>=? AND status='done' ORDER BY ts DESC LIMIT 800", since);
            for (int i = 0; i < rc.length(); i++) {
                JSONObject o = rc.optJSONObject(i);
                String tr = o.optString("transcript");
                o.remove("transcript");
                String head = norm(o.optString("title") + " " + o.optString("summary") + " " + o.optString("contact"));
                int hs = score(head, toks, phrase);
                int s = toks.isEmpty() ? 1 : Math.max(hs > 0 ? hs + 1 : 0, score(norm(tr), toks, phrase));
                if (s >= need) hr.add(new Hit(o, s));
            }
            res.put("records", top(hr, 6));

            List<Hit> hm = new ArrayList<>();
            if (!toks.isEmpty()) {
                JSONArray ms = q("SELECT ts,app,sender,text FROM messages WHERE ts>=? ORDER BY ts DESC LIMIT 3000", since);
                for (int i = 0; i < ms.length(); i++) {
                    JSONObject o = ms.optJSONObject(i);
                    int s = score(norm(o.optString("sender") + " " + o.optString("text")), toks, phrase);
                    if (s >= need) hm.add(new Hit(o, s));
                }
            }
            res.put("messages", top(hm, 8));
        } catch (JSONException e) {
            // không xảy ra
        }
        return res;
    }

    /** Tóm lược ngắn để nạp vào đầu mỗi buổi nói chuyện. */
    JSONObject digest() {
        JSONObject o = new JSONObject();
        try {
            o.put("tasks", items("task", true, 25));
            o.put("appointments", items("appointment", true, 15));
            o.put("commitments", items("commitment", true, 15));
            o.put("recent", q("SELECT id,kind,ts,contact,title,summary FROM records WHERE status='done' ORDER BY ts DESC LIMIT 8"));
        } catch (JSONException e) {
            // không xảy ra
        }
        return o;
    }

    // ---------- dọn dẹp ----------

    synchronized void purge() {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.delete("messages", "ts<?", new String[]{String.valueOf(now - 60L * 86400000L)});
        Cursor c = db.rawQuery("SELECT id,audio FROM records WHERE audio<>'' AND status='done' AND ts<?",
                new String[]{String.valueOf(now - 30L * 86400000L)});
        try {
            while (c.moveToNext()) {
                new File(c.getString(1)).delete();
                db.execSQL("UPDATE records SET audio='' WHERE id=" + c.getLong(0));
            }
        } finally {
            c.close();
        }
    }

    synchronized void wipe(Context ctx) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("items", null, null);
        db.delete("records", null, null);
        db.delete("messages", null, null);
        File[] fs = new File(ctx.getFilesDir(), "audio").listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }
}
