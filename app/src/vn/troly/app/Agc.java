package vn.troly.app;

import android.media.AudioRecord;
import android.media.audiofx.AutomaticGainControl;

/** Bật tự động chỉnh mức thu (nếu máy hỗ trợ), để giọng nói xa hay nhỏ vẫn đủ to. */
final class Agc {
    private Agc() {}

    static void on(AudioRecord ar) {
        try {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl g = AutomaticGainControl.create(ar.getAudioSessionId());
                if (g != null) g.setEnabled(true);
            }
            // Trừ bớt âm thanh do chính máy phát ra (loa ngoài).
            if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                android.media.audiofx.AcousticEchoCanceler e = android.media.audiofx.AcousticEchoCanceler.create(ar.getAudioSessionId());
                if (e != null) e.setEnabled(true);
            }
        } catch (Exception ignored) { }
    }
}
