package vn.troly.app;

import android.app.Notification;
import android.app.Person;
import android.os.Parcelable;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Nghe thông báo để lưu tin nhắn đến (Zalo, Messenger, SMS, email...) và nhận biết cuộc gọi qua ứng dụng. */
public class NotifService extends NotificationListenerService {
    static volatile NotifService inst;

    private static final Map<String, String> APPS = new HashMap<>();
    static {
        APPS.put("com.zing.zalo", "Zalo");
        APPS.put("com.facebook.orca", "Messenger");
        APPS.put("com.facebook.mlite", "Messenger");
        APPS.put("org.telegram.messenger", "Telegram");
        APPS.put("com.viber.voip", "Viber");
        APPS.put("com.whatsapp", "WhatsApp");
        APPS.put("com.microsoft.teams", "Teams");
        APPS.put("com.google.android.apps.tachyon", "Google Meet");
        APPS.put("com.skype.raider", "Skype");
        APPS.put("jp.naver.line.android", "LINE");
        APPS.put("com.google.android.apps.messaging", "Tin nhắn");
        APPS.put("com.android.mms", "Tin nhắn");
        APPS.put("com.samsung.android.messaging", "Tin nhắn");
        APPS.put("com.google.android.gm", "Gmail");
        APPS.put("com.microsoft.office.outlook", "Outlook");
    }
    private static final String[] CALL_APPS = {"com.zing.zalo", "com.facebook.orca", "org.telegram.messenger",
            "com.viber.voip", "com.whatsapp", "com.microsoft.teams", "com.google.android.apps.tachyon",
            "com.skype.raider", "jp.naver.line.android"};

    @Override
    public void onListenerConnected() {
        inst = this;
        MainActivity.notifyJs("perms");
        if (!Pause.paused(this)) backfill();
    }

    @Override
    public void onListenerDisconnected() {
        inst = null;
        MainActivity.notifyJs("perms");
    }

    private String label(String pkg) {
        String l = APPS.get(pkg);
        if (l != null) return l;
        try {
            return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    /** Tên ứng dụng đang có thông báo cuộc gọi, hoặc null nếu không có. */
    static String activeCallApp() {
        NotifService s = inst;
        if (s == null) return null;
        try {
            StatusBarNotification[] all = s.getActiveNotifications();
            if (all == null) return null;
            for (StatusBarNotification sbn : all) {
                String pkg = sbn.getPackageName();
                if (pkg.equals(s.getPackageName())) continue;
                Notification n = sbn.getNotification();
                boolean callCat = Notification.CATEGORY_CALL.equals(n.category);
                boolean known = false;
                for (String p : CALL_APPS) if (p.equals(pkg)) { known = true; break; }
                if (known && (callCat || sbn.isOngoing())) return s.label(pkg);
            }
        } catch (Exception e) {
            // bỏ qua
        }
        return null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (Pause.paused(this)) return;
        try {
            take(sbn);
        } catch (Exception e) {
            // một thông báo lỗi không được làm sập dịch vụ
        }
    }

    /** Lấy lại các thông báo tin nhắn đang nằm trên thanh thông báo (khi dịch vụ vừa kết nối). */
    private void backfill() {
        try {
            StatusBarNotification[] all = getActiveNotifications();
            if (all != null) for (StatusBarNotification sbn : all) {
                try { take(sbn); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private static final Pattern COUNT = Pattern.compile("\\s*[(\\[]\\s*\\d+\\s*(tin nhắn|tin nhắn mới|tin|messages?|new messages?)\\s*[)\\]]\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PREFIX = Pattern.compile("^([^:\\n]{1,40}):\\s+([\\s\\S]+)$");

    private static String clean(CharSequence cs) {
        if (cs == null) return "";
        return COUNT.matcher(cs.toString().trim()).replaceAll("").trim();
    }

    private void take(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (pkg.equals(getPackageName()) || sbn.isOngoing()) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        String cat = n.category;
        boolean wanted = APPS.containsKey(pkg) || Notification.CATEGORY_MESSAGE.equals(cat)
                || Notification.CATEGORY_EMAIL.equals(cat);
        if (!wanted || Notification.CATEGORY_CALL.equals(cat)) return;
        Bundle x = n.extras;
        if (x == null) return;
        String app = label(pkg);
        Db db = Db.get(this);
        String title = clean(x.getCharSequence(Notification.EXTRA_TITLE));
        String conv = clean(x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        boolean group = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) || !conv.isEmpty();
        String chat = conv.isEmpty() ? title : conv;

        // Kiểu hội thoại (MessagingStyle): có đủ người gửi, giờ gửi của từng tin.
        Parcelable[] arr = x.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (arr != null && arr.length > 0 && !chat.isEmpty()) {
            int ok = 0;
            for (Parcelable p : arr) {
                if (!(p instanceof Bundle)) continue;
                Bundle b = (Bundle) p;
                CharSequence tx = b.getCharSequence("text");
                if (tx == null || tx.toString().trim().isEmpty()) continue;
                String who = null;
                CharSequence sd = b.getCharSequence("sender");
                if (sd != null) who = sd.toString().trim();
                if (who == null || who.isEmpty()) {
                    Parcelable pp = b.getParcelable("sender_person");
                    if (pp instanceof Person && ((Person) pp).getName() != null) who = ((Person) pp).getName().toString().trim();
                }
                if (who == null || who.isEmpty()) who = group ? "Tôi" : chat;
                long t = b.getLong("time", 0);
                db.addMessage(t > 0 ? t : sbn.getPostTime(), app, chat, who, cut(tx.toString().trim()), t > 0);
                ok++;
            }
            if (ok > 0) return;
        }

        // Kiểu hộp thư (nhiều dòng) hoặc một dòng.
        CharSequence[] lines = x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0 && !chat.isEmpty()) {
            for (CharSequence l : lines) if (l != null) one(db, sbn.getPostTime(), app, chat, group, pkg, l.toString());
            return;
        }
        CharSequence text = x.getCharSequence(Notification.EXTRA_TEXT);
        if (text == null || text.length() == 0) text = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (text == null || chat.isEmpty()) return;
        one(db, sbn.getPostTime(), app, chat, group, pkg, text.toString());
    }

    private void one(Db db, long ts, String app, String chat, boolean group, String pkg, String raw) {
        String t = raw.trim();
        if (t.isEmpty()) return;
        String sender = chat;
        // Tin nhóm thường hiện "Người gửi: nội dung".
        Matcher m = PREFIX.matcher(t);
        if (m.matches() && (group || ("com.zing.zalo".equals(pkg) && m.group(1).trim().split("\\s+").length <= 5))) {
            sender = m.group(1).trim();
            t = m.group(2).trim();
        }
        db.addMessage(ts, app, chat, sender, cut(t), false);
    }

    private static String cut(String t) { return t.length() > 1500 ? t.substring(0, 1500) : t; }
}
