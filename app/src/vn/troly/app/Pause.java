package vn.troly.app;

import android.Manifest;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

/**
 * Công tắc tạm dừng toàn bộ app: tắt micro, nghe từ khóa, ghi âm cuộc gọi, đọc thông báo,
 * và tắt dịch vụ Trợ năng (để app ngân hàng không báo lỗi bảo mật). Nhắc việc vẫn chạy.
 */
final class Pause {
    private Pause() {}

    static boolean paused(Context c) { return Cfg.sp(c).getBoolean("paused", false); }

    /** Có quyền tự bật/tắt Trợ năng (cấp một lần qua máy tính bằng ADB). */
    static boolean canSecure(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    static String a11yName(Context c) {
        return new ComponentName(c, CallService.class).flattenToString();
    }

    static boolean a11yEnabled(Context c) {
        String v = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return v != null && v.contains(a11yName(c));
    }

    /** Bật/tắt dịch vụ Trợ năng của app trong cài đặt hệ thống (chỉ khi có quyền ADB). */
    private static boolean setA11y(Context c, boolean on) {
        if (!canSecure(c)) return false;
        try {
            ContentResolver cr = c.getContentResolver();
            String me = a11yName(c);
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder sb = new StringBuilder();
            if (cur != null) {
                for (String s : cur.split(":")) {
                    if (s.isEmpty() || s.equalsIgnoreCase(me)) continue;
                    if (sb.length() > 0) sb.append(':');
                    sb.append(s);
                }
            }
            if (on) {
                if (sb.length() > 0) sb.append(':');
                sb.append(me);
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, sb.toString());
            if (on) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Tạm dừng hoặc chạy lại. Trả về true nếu xong hẳn; false nếu khi chạy lại vẫn cần
     * người dùng tự bật Trợ năng (máy chưa cấp quyền ADB).
     */
    static boolean set(Context ctx, boolean pause) {
        Context c = ctx.getApplicationContext();
        if (pause) {
            boolean a11y = a11yEnabled(c) || CallService.inst != null;
            Cfg.sp(c).edit().putBoolean("paused", true).putBoolean("a11yWasOn", a11y).commit();
            KeywordService.stop(c);
            if (Rec.active()) Rec.stop(c);
            AlarmService.stop(c);
            NotifService ns = NotifService.inst;
            if (ns != null) try { ns.requestUnbind(); } catch (Exception ignored) { }
            if (!setA11y(c, false)) {
                CallService cs = CallService.inst;
                if (cs != null) try { cs.disableSelf(); } catch (Exception ignored) { }
            }
            MainActivity.notifyJs("perms");
            MainActivity.notifyJs("pause");
            PauseTile.refresh(c);
            return true;
        }
        Cfg.sp(c).edit().putBoolean("paused", false).commit();
        try {
            NotificationListenerService.requestRebind(new ComponentName(c, NotifService.class));
        } catch (Exception ignored) { }
        boolean done = true;
        if (Cfg.sp(c).getBoolean("a11yWasOn", false) && !a11yEnabled(c)) done = setA11y(c, true);
        if (Cfg.hotword(c)) KeywordService.start(c);
        MainActivity.notifyJs("perms");
        MainActivity.notifyJs("pause");
        PauseTile.refresh(c);
        return done;
    }
}
