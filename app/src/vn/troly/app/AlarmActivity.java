package vn.troly.app;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Màn hình nhắc việc toàn màn hình, hiện cả khi máy đang khóa. */
public class AlarmActivity extends Activity {
    private static volatile AlarmActivity inst;
    private TextView body;

    static void refresh() {
        final AlarmActivity a = inst;
        if (a != null) a.runOnUiThread(() -> a.body.setText(AlarmService.currentText));
    }

    static void close() {
        final AlarmActivity a = inst;
        if (a != null) a.runOnUiThread(a::finish);
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Button button(String label, int bg, final String action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(20);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(18));
        b.setBackground(d);
        b.setOnClickListener(v -> {
            long id = AlarmService.currentId;
            sendBroadcast(new Intent(this, ReminderReceiver.class).setAction(action).putExtra("id", id));
            finish();
        });
        return b;
    }

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null) km.requestDismissKeyguard(this, null);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Color.rgb(20, 22, 26));
        int pad = (int) dp(28);
        root.setPadding(pad, (int) dp(90), pad, (int) dp(48));

        TextView clock = new TextView(this);
        clock.setText(new SimpleDateFormat("HH:mm", Locale.US).format(new Date()));
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(64);
        clock.setGravity(Gravity.CENTER);
        root.addView(clock);

        TextView title = new TextView(this);
        title.setText("⏰ Nhắc việc");
        title.setTextColor(Color.rgb(255, 180, 120));
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, (int) dp(8), 0, (int) dp(24));
        root.addView(title);

        body = new TextView(this);
        String t = getIntent().getStringExtra("text");
        body.setText(AlarmService.currentText.isEmpty() ? (t == null ? "" : t) : AlarmService.currentText);
        body.setTextColor(Color.WHITE);
        body.setTextSize(26);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(0, 1.2f);
        root.addView(body, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) dp(68));
        lp.topMargin = (int) dp(14);
        root.addView(button("Báo lại 10 phút", Color.rgb(58, 63, 74), ReminderReceiver.SNOOZE), lp);
        root.addView(button("Tắt", Color.rgb(229, 72, 77), ReminderReceiver.DISMISS), lp);

        setContentView(root);
        inst = this;
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        refresh();
    }

    @Override
    public void onBackPressed() {
        // Không cho vuốt lùi làm mất lời nhắc; phải chọn Tắt hoặc Báo lại.
    }

    @Override
    protected void onDestroy() {
        if (inst == this) inst = null;
        super.onDestroy();
    }
}
