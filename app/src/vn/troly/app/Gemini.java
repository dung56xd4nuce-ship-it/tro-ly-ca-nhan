package vn.troly.app;

import android.content.Context;
import android.util.Base64;
import android.util.Base64OutputStream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Gọi Gemini (generateContent) để chép lời ghi âm và rút thông tin. */
final class Gemini {
    private static final String[] FALLBACK = {"gemini-3.7-flash", "gemini-3.6-flash", "gemini-3.5-flash", "gemini-2.5-flash"};

    private Gemini() {}

    /** Trả về phần văn bản mô hình sinh ra (yêu cầu dạng JSON). audio có thể null. */
    static String generate(Context ctx, String prompt, File audio) throws IOException {
        String key = Cfg.key(ctx);
        if (key.isEmpty()) throw new IOException("Chưa nhập Gemini API key");
        List<String> models = new ArrayList<>();
        models.add(Cfg.textModel(ctx));
        for (String m : FALLBACK) if (!models.contains(m)) models.add(m);

        IOException last = null;
        for (String model : models) {
            HttpURLConnection con = (HttpURLConnection) new URL(
                    "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
            try {
                con.setRequestMethod("POST");
                con.setConnectTimeout(20000);
                con.setReadTimeout(240000);
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                con.setRequestProperty("x-goog-api-key", key);
                con.setChunkedStreamingMode(0);

                OutputStream out = con.getOutputStream();
                StringBuilder head = new StringBuilder("{\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":")
                        .append(JSONObject.quote(prompt)).append("}");
                if (audio != null) head.append(",{\"inlineData\":{\"mimeType\":\"audio/aac\",\"data\":\"");
                out.write(head.toString().getBytes(StandardCharsets.UTF_8));
                if (audio != null) {
                    Base64OutputStream b64 = new Base64OutputStream(out, Base64.NO_WRAP | Base64.NO_CLOSE);
                    InputStream in = new FileInputStream(audio);
                    try {
                        byte[] buf = new byte[48 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) b64.write(buf, 0, n);
                    } finally {
                        in.close();
                    }
                    b64.close();
                    out.write("\"}}".getBytes(StandardCharsets.UTF_8));
                }
                out.write("]}],\"generationConfig\":{\"temperature\":0.2,\"responseMimeType\":\"application/json\"}}"
                        .getBytes(StandardCharsets.UTF_8));
                out.close();

                int code = con.getResponseCode();
                String body = read(code < 400 ? con.getInputStream() : con.getErrorStream());
                if (code == 404 || (code == 400 && body.contains("is not found"))) {
                    last = new IOException("Không có mô hình " + model);
                    continue;
                }
                if (code >= 400) throw new IOException("Gemini báo lỗi " + code + ": " + message(body));

                JSONObject o = new JSONObject(body);
                JSONArray cands = o.optJSONArray("candidates");
                if (cands == null || cands.length() == 0) throw new IOException("Gemini không trả kết quả");
                JSONObject content = cands.getJSONObject(0).optJSONObject("content");
                JSONArray parts = content == null ? null : content.optJSONArray("parts");
                StringBuilder sb = new StringBuilder();
                if (parts != null) {
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject p = parts.getJSONObject(i);
                        if (p.optBoolean("thought")) continue;
                        sb.append(p.optString("text"));
                    }
                }
                if (sb.length() == 0) throw new IOException("Gemini trả kết quả rỗng");
                return sb.toString();
            } catch (org.json.JSONException e) {
                throw new IOException("Không đọc được kết quả từ Gemini");
            } finally {
                con.disconnect();
            }
        }
        throw last != null ? last : new IOException("Không gọi được Gemini");
    }

    /** Lấy đối tượng JSON trong câu trả lời, kể cả khi bị bọc trong ```json. */
    static JSONObject parseObject(String text) throws IOException {
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a < 0 || b <= a) throw new IOException("Kết quả không đúng định dạng");
        try {
            return new JSONObject(text.substring(a, b + 1));
        } catch (org.json.JSONException e) {
            throw new IOException("Kết quả không đúng định dạng");
        }
    }

    private static String message(String body) {
        try {
            String m = new JSONObject(body).getJSONObject("error").optString("message");
            return m.length() > 200 ? m.substring(0, 200) : m;
        } catch (Exception e) {
            return body.length() > 200 ? body.substring(0, 200) : body;
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
