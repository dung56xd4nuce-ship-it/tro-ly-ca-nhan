package vn.troly.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

/**
 * Bộ thu âm dùng chung cho cuộc gọi ("call") và ghi chú giọng nói ("note").
 * Thu bằng micro của máy, lưu AAC 16 kHz mono (khoảng 180 KB mỗi phút).
 */
final class Rec {
    private static final int MAX_MS = 55 * 60 * 1000;
    private static final Handler H = new Handler(Looper.getMainLooper());

    private static MediaRecorder mr;
    private static File file;
    private static long startTs;
    private static String kind;
    private static String voipApp;
    private static int peak;

    private Rec() {}

    static synchronized boolean active() { return mr != null; }

    static void buzz(Context c, long[] pattern) {
        try {
            android.os.VibratorManager vm = (android.os.VibratorManager) c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            vm.getDefaultVibrator().vibrate(android.os.VibrationEffect.createWaveform(pattern, -1));
        } catch (Exception ignored) { }
    }
    static synchronized String kind() { return mr == null ? "" : kind; }
    static synchronized long startedAt() { return mr == null ? 0 : startTs; }

    private static final Runnable POLL = new Runnable() {
        @Override
        public void run() {
            synchronized (Rec.class) {
                if (mr == null) return;
                try {
                    peak = Math.max(peak, mr.getMaxAmplitude());
                } catch (Exception e) {
                    // bỏ qua
                }
            }
            H.postDelayed(this, 1500);
        }
    };

    static synchronized boolean start(final Context ctx, String k, String app) {
        if (mr != null) return false;
        final Context c = ctx.getApplicationContext();
        if (Pause.paused(c)) return false;
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        File dir = new File(c.getFilesDir(), "audio");
        dir.mkdirs();
        int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC};
        for (int src : sources) {
            File f = new File(dir, k + "-" + System.currentTimeMillis() + ".aac");
            MediaRecorder r = new MediaRecorder(c);
            try {
                r.setAudioSource(src);
                r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS);
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                r.setAudioChannels(1);
                r.setAudioSamplingRate(16000);
                r.setAudioEncodingBitRate(24000);
                r.setMaxDuration(MAX_MS);
                r.setOutputFile(f.getAbsolutePath());
                r.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                    @Override
                    public void onInfo(MediaRecorder m, int what, int extra) {
                        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                            String kk, aa;
                            synchronized (Rec.class) { kk = kind; aa = voipApp; }
                            stop(c);
                            start(c, kk, aa);
                        }
                    }
                });
                r.prepare();
                r.start();
                mr = r; file = f; startTs = System.currentTimeMillis(); kind = k; voipApp = app; peak = 0;
                H.removeCallbacks(POLL);
                H.postDelayed(POLL, 1500);
                if ("call".equals(k)) {
                    Notif.show(c, Notif.ID_REC, "Đang ghi âm cuộc gọi", "Bật loa ngoài để thu rõ giọng đầu bên kia.", true);
                } else {
                    RecService.start(c);
                }
                MainActivity.notifyJs("rec");
                return true;
            } catch (Exception e) {
                try { r.release(); } catch (Exception ignored) { }
                f.delete();
            }
        }
        return false;
    }

    /** Dừng thu và chuyển bản ghi sang bước xử lý. */
    static synchronized void stop(Context ctx) {
        if (mr == null) return;
        Context c = ctx.getApplicationContext();
        H.removeCallbacks(POLL);
        boolean ok = true;
        try {
            peak = Math.max(peak, mr.getMaxAmplitude());
        } catch (Exception e) {
            // bỏ qua
        }
        try {
            mr.stop();
        } catch (Exception e) {
            ok = false;
        }
        try { mr.release(); } catch (Exception ignored) { }
        mr = null;
        Notif.cancel(c, Notif.ID_REC);
        RecService.stop(c);
        long dur = (System.currentTimeMillis() - startTs) / 1000;
        File f = file;
        file = null;
        MainActivity.notifyJs("rec");
        if (!ok || f == null || !f.exists() || f.length() < 2000 || dur < 4) {
            if (f != null) f.delete();
            return;
        }
        Brain.onRecorded(c, kind, f, startTs, dur, peak, voipApp);
    }
}
