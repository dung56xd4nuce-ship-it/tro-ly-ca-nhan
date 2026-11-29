package vn.troly.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

/**
 * Dịch vụ trợ năng: Android chỉ cho app do người dùng cài thu micro trong lúc đang gọi điện
 * khi app chạy dưới dạng dịch vụ trợ năng. Dịch vụ này không đọc nội dung màn hình;
 * nó chỉ theo dõi trạng thái "đang trong cuộc gọi" của máy để bật/tắt thu âm.
 */
public class CallService extends AccessibilityService {
    static volatile CallService inst;

    private final Handler h = new Handler(Looper.getMainLooper());
    private AudioManager am;
    private AudioManager.OnModeChangedListener listener;
    private boolean recordingCall;
    private int attempt;

    @Override
    protected void onServiceConnected() {
        if (Pause.paused(this)) { // đang tạm dừng: tự tắt lại để app ngân hàng không báo lỗi
            try { disableSelf(); } catch (Exception ignored) { }
            return;
        }
        inst = this;
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        listener = new AudioManager.OnModeChangedListener() {
            @Override
            public void onModeChanged(int mode) { check(); }
        };
        am.addOnModeChangedListener(getMainExecutor(), listener);
        Daily.schedule(this);
        Reminders.rescheduleAll(this);
        if (Cfg.hotword(this) && "off".equals(KeywordService.state)) KeywordService.start(this);
        Brain.kick(this);
        check();
        MainActivity.notifyJs("perms");
    }

    private final Runnable recheck = new Runnable() {
        @Override
        public void run() { check(); }
    };

    /** Xem máy có đang trong cuộc gọi cần ghi không, rồi bật hoặc tắt thu âm cho khớp. */
    private void check() {
        h.removeCallbacks(recheck);
        if (Pause.paused(this)) return;
        int mode = am.getMode();
        String voipApp = null;
        boolean inCall = false;
        if (mode == AudioManager.MODE_IN_CALL) {
            inCall = true;
        } else if (mode == AudioManager.MODE_IN_COMMUNICATION && Cfg.voip(this) && !MainActivity.live) {
            // Cuộc gọi qua ứng dụng (Zalo, Messenger...): chỉ ghi khi thấy thông báo cuộc gọi của ứng dụng đó.
            voipApp = NotifService.activeCallApp();
            inCall = voipApp != null;
            if (!inCall && !recordingCall && attempt < 4) {
                attempt++;
                h.postDelayed(recheck, 1500);
                return;
            }
        }
        if (mode == AudioManager.MODE_NORMAL) attempt = 0;

        if (inCall && !recordingCall) {
            if (!Cfg.autoRecord(this)) return;
            if (Rec.active()) {
                if ("call".equals(Rec.kind())) { recordingCall = true; return; }
                Rec.stop(this); // đang ghi chú thì kết thúc ghi chú để nhường cho cuộc gọi
            }
            recordingCall = Rec.start(this, "call", voipApp);
        } else if (!inCall && recordingCall) {
            if (mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_RINGTONE) {
                // Trạng thái trung gian (ví dụ thông báo cuộc gọi vừa tắt): chờ thêm một nhịp.
                if (attempt < 8) { attempt++; h.postDelayed(recheck, 1500); return; }
            }
            recordingCall = false;
            attempt = 0;
            if ("call".equals(Rec.kind())) Rec.stop(this);
        }
    }

    /** Tắt màn hình (khóa máy) khi bắt đầu ghi âm. Không có Trợ năng thì chỉ đưa app về nền. */
    static void lockScreen() {
        CallService cs = inst;
        boolean ok = false;
        if (cs != null) try { ok = cs.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN); } catch (Exception ignored) { }
        if (!ok) MainActivity.toBack();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Không dùng sự kiện màn hình.
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        if (am != null && listener != null) try { am.removeOnModeChangedListener(listener); } catch (Exception ignored) { }
        if (recordingCall && "call".equals(Rec.kind())) Rec.stop(this);
        recordingCall = false;
        inst = null;
        MainActivity.notifyJs("perms");
        super.onDestroy();
    }
}
