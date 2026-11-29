package vn.troly.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.provider.AlarmClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Hẹn giờ nhắc việc bằng báo thức chính xác của hệ thống (vẫn kêu khi máy ngủ sâu). */
final class Reminders {
    static final long TEST_ID = -1;
    private static final Pattern DT = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})[ T](\\d{1,2}):(\\d{2})");

    private Reminders() {}

    /** "YYYY-MM-DD HH:mm" → mili giây theo giờ máy; 0 nếu không có giờ. */
    static long parse(String s) {
        if (s == null) return 0;
        Matcher m = DT.matcher(s.trim());
        if (!m.find()) return 0;
        Calendar c = Calendar.getInstance();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
                Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static PendingIntent firePi(Context c, long id, int flags) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ReminderReceiver.FIRE).putExtra("id", id);
        return PendingIntent.getBroadcast(c, (int) (id % 1000000) + 1000000, i, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    static boolean canExact(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        return am.canScheduleExactAlarms();
    }

    static void schedule(Context ctx, long id, long at) {
        Context c = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = firePi(c, id, PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (am.canScheduleExactAlarms()) {
                PendingIntent show = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    static void cancel(Context ctx, long id) {
        Context c = ctx.getApplicationContext();
        PendingIntent pi = firePi(c, id, PendingIntent.FLAG_NO_CREATE);
        if (pi != null) {
            ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).cancel(pi);
            pi.cancel();
        }
    }

    /** Đặt (at > 0) hoặc bỏ (at = 0) giờ nhắc cho một mục. */
    static void set(Context c, long id, long at) {
        Db.get(c).setRemind(id, at);
        cancel(c, id);
        if (at > 0) schedule(c, id, at);
    }

    /** Hẹn lại toàn bộ sau khi khởi động máy, cập nhật app hoặc mở app. Nhắc bị lỡ trong 30 phút thì kêu luôn. */
    static void rescheduleAll(Context ctx) {
        Context c = ctx.getApplicationContext();
        JSONArray a = Db.get(c).pendingReminders();
        long now = System.currentTimeMillis();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            long id = o.optLong("id"), at = o.optLong("remind_at");
            if (at > now) {
                schedule(c, id, at);
            } else if (at > now - 30 * 60000L) {
                schedule(c, id, now + 3000);
            } else {
                Db.get(c).markReminded(id);
            }
        }
    }

    /** Thời điểm tự nhắc cho mục rút ra từ cuộc gọi/ghi chú: lịch hẹn trước 30 phút, việc đúng giờ hạn. */
    static long auto(String kind, String due) {
        long t = parse(due);
        if (t <= 0) return 0;
        if ("appointment".equals(kind)) t -= 30 * 60000L;
        return t > System.currentTimeMillis() + 60000 ? t : 0;
    }

    /** Đặt thêm một báo thức trong ứng dụng Đồng hồ của máy (chỉ khi app đang mở, trong vòng 24 giờ). */
    static boolean clockBackup(Context c, long at, String text) {
        if (at <= System.currentTimeMillis() || at > System.currentTimeMillis() + 23 * 3600000L) return false;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(at);
        try {
            Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, cal.get(Calendar.HOUR_OF_DAY))
                    .putExtra(AlarmClock.EXTRA_MINUTES, cal.get(Calendar.MINUTE))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, text.length() > 60 ? text.substring(0, 60) : text)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
