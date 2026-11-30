package vn.troly.app;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tìm danh bạ, gọi điện, mở Zalo và các app khác theo lệnh giọng nói. */
final class Phone {
    private Phone() {}

    /** Danh xưng không thuộc tên lưu trong danh bạ. */
    private static final Set<String> TITLES = new HashSet<>(Arrays.asList(
            "anh", "chi", "em", "co", "chu", "bac", "ong", "ba", "thay", "sep", "cau", "di", "duong", "mo", "ban",
            "goi", "cho", "dien", "so", "cua", "voi", "nhe", "giup", "toi", "minh"));

    static boolean canContacts(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean canCall(Context c) {
        return c.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
    }

    static String digits(String s) {
        String d = s == null ? "" : s.replaceAll("[^0-9+]", "");
        if (d.startsWith("+84")) d = "0" + d.substring(3);
        else if (d.startsWith("84") && d.length() == 11) d = "0" + d.substring(2);
        return d;
    }

    /** Tìm liên hệ theo tên, bỏ dấu, bỏ danh xưng; trả về tối đa 6 người kèm số. */
    static JSONObject find(Context c, String query) throws Exception {
        JSONObject res = new JSONObject();
        if (!canContacts(c)) return res.put("loi", "Chưa cấp quyền đọc danh bạ.");
        String[] all = Db.norm(query).trim().split(" ");
        java.util.List<String> toks = new java.util.ArrayList<>();
        for (String t : all) if (!t.isEmpty() && !TITLES.contains(t)) toks.add(t);
        if (toks.isEmpty()) for (String t : all) if (!t.isEmpty()) toks.add(t);
        if (toks.isEmpty()) return res.put("loi", "Chưa nói tên người cần tìm.");

        Map<String, JSONObject> people = new LinkedHashMap<>();
        Map<String, Integer> score = new java.util.HashMap<>();
        Cursor cur = c.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED, ContactsContract.CommonDataKinds.Phone.STARRED},
                null, null, null);
        try {
            while (cur != null && cur.moveToNext()) {
                String name = cur.getString(0), num = digits(cur.getString(1));
                if (name == null || num.length() < 3) continue;
                String hay = Db.norm(name);
                int hit = 0;
                for (String t : toks) if (hay.contains(" " + t + " ")) hit++;
                if (hit < toks.size()) continue;
                JSONObject p = people.get(name);
                if (p == null) {
                    p = new JSONObject().put("ten", name).put("so", new JSONArray());
                    people.put(name, p);
                    // ưu tiên tên ngắn (khớp sát hơn), người gắn sao, người hay gọi
                    int sc = 1000 - hay.trim().split(" ").length * 10 + cur.getInt(3) * 50 + Math.min(40, cur.getInt(2));
                    score.put(name, sc);
                }
                JSONArray so = p.getJSONArray("so");
                boolean dup = false;
                for (int i = 0; i < so.length(); i++) if (so.getString(i).equals(num)) dup = true;
                if (!dup) so.put(num);
            }
        } finally {
            if (cur != null) cur.close();
        }
        List<String> names = new java.util.ArrayList<>(people.keySet());
        names.sort((a, b) -> score.get(b) - score.get(a));
        JSONArray out = new JSONArray();
        for (int i = 0; i < names.size() && i < 6; i++) out.put(people.get(names.get(i)));
        return res.put("ket_qua", out).put("tong", names.size());
    }

    /** Tên trong danh bạ: người gắn sao và người hay liên lạc nhất trước. */
    static List<String> topNames(Context c, int max) {
        List<String> out = new java.util.ArrayList<>();
        if (!canContacts(c)) return out;
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                    new String[]{ContactsContract.Contacts.DISPLAY_NAME},
                    ContactsContract.Contacts.HAS_PHONE_NUMBER + "=1", null,
                    ContactsContract.Contacts.STARRED + " DESC, " + ContactsContract.Contacts.TIMES_CONTACTED + " DESC, "
                            + ContactsContract.Contacts.LAST_TIME_CONTACTED + " DESC");
            while (cur != null && cur.moveToNext() && out.size() < max) {
                String n = cur.getString(0);
                if (n != null && !n.trim().isEmpty() && n.length() < 40) out.add(n.trim());
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return out;
    }

    /** Gọi ngay (cần quyền gọi điện); không có quyền thì mở bàn phím quay số sẵn số. */
    static boolean call(Context c, String number) {
        String d = digits(number);
        if (d.length() < 3) return false;
        Intent i = new Intent(canCall(c) ? Intent.ACTION_CALL : Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(d)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Mở cuộc trò chuyện Zalo với số điện thoại. */
    static boolean zaloChat(Context c, String number) {
        String d = digits(number);
        if (d.length() < 9) return false;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://zalo.me/" + d)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.setPackage("com.zing.zalo");
        try {
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static final String[][] KNOWN = {
            {"zalo", "com.zing.zalo"}, {"messenger", "com.facebook.orca"}, {"facebook", "com.facebook.katana"},
            {"youtube", "com.google.android.youtube"}, {"ban do", "com.google.android.apps.maps"},
            {"google maps", "com.google.android.apps.maps"}, {"gmail", "com.google.android.gm"},
            {"chrome", "com.android.chrome"}, {"grab", "com.grabtaxi.passenger"}, {"tiktok", "com.ss.android.ugc.trill"}};

    /** Mở app theo tên gọi ("zalo", "danh bạ", "bản đồ"…). */
    static String openApp(Context c, String name) {
        String n = Db.norm(name).trim();
        try {
            if (n.contains("danh ba")) {
                c.startActivity(new Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Danh bạ";
            }
            if (n.equals("dien thoai") || n.contains("quay so") || n.contains("ban phim")) {
                c.startActivity(new Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Điện thoại";
            }
        } catch (Exception ignored) { }
        PackageManager pm = c.getPackageManager();
        for (String[] k : KNOWN) {
            if (n.contains(k[0])) {
                Intent i = pm.getLaunchIntentForPackage(k[1]);
                if (i != null) {
                    c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return k[0];
                }
            }
        }
        // Tìm trong các app đã cài theo tên hiển thị.
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null;
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String label = Db.norm(String.valueOf(ri.loadLabel(pm))).trim();
            if (label.isEmpty()) continue;
            if (label.equals(n)) { best = ri; break; }
            if (best == null && (label.contains(n) || n.contains(label))) best = ri;
        }
        if (best == null) return null;
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(best.activityInfo.packageName, best.activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
        return String.valueOf(best.loadLabel(pm));
    }
}
