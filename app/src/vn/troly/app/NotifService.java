package vn.troly.app;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Map;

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
            CharSequence title = x.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (text == null || text.length() == 0) text = x.getCharSequence(Notification.EXTRA_TEXT);
            if (title == null || text == null) return;
            String t = text.toString().trim(), s = title.toString().trim();
            if (t.isEmpty() || s.isEmpty()) return;
            if (t.length() > 1500) t = t.substring(0, 1500);
            Db.get(this).addMessage(sbn.getPostTime(), label(pkg), s, t);
        } catch (Exception e) {
            // một thông báo lỗi không được làm sập dịch vụ
        }
    }
}
