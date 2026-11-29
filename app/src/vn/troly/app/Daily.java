package vn.troly.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Calendar;

/** Hẹn giờ tổng hợp cuối ngày. */
public class Daily extends BroadcastReceiver {
    static final String ACTION = "vn.troly.app.DAILY";

    static void schedule(Context ctx) {
        Context c = ctx.getApplicationContext();
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = PendingIntent.getBroadcast(c, 1, new Intent(c, Daily.class).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        if (!Cfg.daily(c)) return;
        int hh = 21, mm = 0;
        try {
            String[] p = Cfg.dailyTime(c).split(":");
            hh = Math.max(0, Math.min(23, Integer.parseInt(p[0])));
            mm = Math.max(0, Math.min(59, Integer.parseInt(p[1])));
        } catch (Exception e) {
            // giữ 21:00
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hh); cal.set(Calendar.MINUTE, mm);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 30000) cal.add(Calendar.DAY_OF_YEAR, 1);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i == null ? null : i.getAction();
        if (ACTION.equals(a)) Brain.runDaily(c, false);
        else {
            Reminders.rescheduleAll(c);
            if (Cfg.hotword(c)) KeywordService.start(c);
        }
        schedule(c);
    }
}
