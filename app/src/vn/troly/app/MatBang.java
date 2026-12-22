package vn.troly.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Dữ liệu mặt bằng căn hộ (mã căn, nhà thầu, bảo hành, danh bạ) lấy từ kho GitHub riêng tư bằng mã chỉ đọc
 * do chủ máy tự dán vào. Lưu một bản trên máy để tra được khi mất mạng.
 */
final class MatBang {
    private MatBang() {}
    private static final String URL_FILE =
            "https://api.github.com/repos/dung56xd4nuce-ship-it/du-lieu-du-an/contents/mat-bang/mat-bang.json";
    static volatile JSONObject job = new JSONObject();
    private static volatile boolean running;

    static String token(Context c) { return Cfg.sp(c).getString("ghToken", ""); }

    static void setToken(Context c, String t) {
        Cfg.sp(c).edit().putString("ghToken", t).remove("mbEtag").apply();
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "mat-bang.json"); }

    static JSONObject state(Context c) throws Exception {
        JSONObject o = new JSONObject();
        o.put("token", !token(c).isEmpty()); o.put("has", file(c).exists());
        o.put("last", Cfg.sp(c).getLong("mbLast", 0)); o.put("job", job);
        return o;
    }

    static String data(Context c) {
        File f = file(c);
        if (!f.exists()) return "null";
        try (InputStream in = new FileInputStream(f)) { return read(in); } catch (Exception e) { return "null"; }
    }

    static void clear(Context c) {
        file(c).delete();
        Cfg.sp(c).edit().remove("ghToken").remove("mbEtag").remove("mbLast").apply();
        job = new JSONObject();
    }

    /** Tự tải khi mở app nếu bản trên máy đã quá 2 giờ; manual = bấm nút. */
    static void checkAsync(Context ctx, boolean manual) {
        final Context c = ctx.getApplicationContext();
        if (token(c).isEmpty() || running) return;
        if (!manual && System.currentTimeMillis() - Cfg.sp(c).getLong("mbLast", 0) < 2 * 3600000L) return;
        running = true;
        try { job = new JSONObject().put("running", true); } catch (Exception ignored) { }
        new Thread(() -> check(c), "mat-bang").start();
    }

    private static void check(Context c) {
        JSONObject res = new JSONObject();
        HttpURLConnection con = null;
        try {
            String tk = token(c);
            con = (HttpURLConnection) new URL(URL_FILE).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(40000);
            con.setRequestProperty("Authorization", "Bearer " + tk);
            con.setRequestProperty("Accept", "application/vnd.github.raw+json");
            con.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            con.setRequestProperty("User-Agent", "TroLyCaNhan");
            String etag = Cfg.sp(c).getString("mbEtag", "");
            if (!etag.isEmpty() && file(c).exists()) con.setRequestProperty("If-None-Match", etag);
            int code = con.getResponseCode();
            if (code == 200) {
                String s;
                try (InputStream in = con.getInputStream()) { s = read(in); }
                JSONObject o = new JSONObject(s);
                if (o.optJSONArray("can") == null || o.getJSONArray("can").length() == 0) throw new Exception("Tệp dữ liệu không đúng định dạng.");
                File tmp = new File(c.getFilesDir(), "mat-bang.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(s.getBytes("UTF-8")); }
                if (!token(c).equals(tk)) { tmp.delete(); return; } // vừa ngắt kết nối hoặc đổi mã
                if (!tmp.renameTo(file(c))) throw new Exception("Không ghi được lên máy.");
                String e = con.getHeaderField("ETag");
                Cfg.sp(c).edit().putString("mbEtag", e == null ? "" : e).putLong("mbLast", System.currentTimeMillis()).apply();
                res.put("msg", "Đã tải " + o.getJSONArray("can").length() + " căn.");
            } else if (code == 304) {
                Cfg.sp(c).edit().putLong("mbLast", System.currentTimeMillis()).apply();
                res.put("msg", "Đang là bản mới nhất.");
            } else if (code == 401) {
                res.put("err", "Mã GitHub sai hoặc đã hết hạn. Tạo mã mới rồi dán lại.");
            } else if (code == 403 || code == 404) {
                res.put("err", "Mã chưa có quyền đọc kho du-lieu-du-an, hoặc kho chưa có dữ liệu mặt bằng (" + code + ").");
            } else {
                res.put("err", "GitHub trả mã " + code + ".");
            }
        } catch (java.io.IOException e) {
            try { res.put("err", "Không có mạng hoặc mạng yếu. Vẫn dùng bản đã lưu trên máy."); } catch (Exception ignored) { }
        } catch (Exception e) {
            try { res.put("err", e.getMessage() == null ? "Lỗi không rõ" : e.getMessage()); } catch (Exception ignored) { }
        } finally {
            if (con != null) con.disconnect();
            job = res;
            running = false;
            MainActivity.notifyJs("matbang");
        }
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toString("UTF-8");
    }
}
