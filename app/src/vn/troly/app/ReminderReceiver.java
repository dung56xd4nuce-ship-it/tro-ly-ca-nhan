package vn.troly.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/** Nhận báo thức nhắc việc và các nút Tắt / Báo lại. */
public class ReminderReceiver extends BroadcastReceiver {
    static final String FIRE = "vn.troly.app.REMIND";
    static final String DISMISS = "vn.troly.app.REMIND_OFF";
    static final String SNOOZE = "vn.troly.app.REMIND_SNOOZE";

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        long id = i.getLongExtra("id", 0);
        if (FIRE.equals(a)) {
            String text;
            if (id == Reminders.TEST_ID) {
                text = "Đây là lời nhắc thử. Nếu anh nghe thấy câu này thì nhắc việc đã chạy được.";
            } else {
                JSONObject it = Db.get(c).item(id);
                if (it.length() == 0 || it.optInt("done") == 1) return;
                Db.get(c).markReminded(id);
                text = it.optString("text");
            }
            AlarmService.start(c, id, text);
            MainActivity.notifyJs("records");
        } else if (DISMISS.equals(a)) {
            AlarmService.stop(c);
        } else if (SNOOZE.equals(a)) {
            AlarmService.stop(c);
            long at = System.currentTimeMillis() + 10 * 60000L;
            if (id == Reminders.TEST_ID) Reminders.schedule(c, id, at);
            else Reminders.set(c, id, at);
            Notif.show(c, Notif.ID_SAVED, "Đã báo lại", "Sẽ nhắc lại sau 10 phút.", false);
            MainActivity.notifyJs("records");
        }
    }
}
