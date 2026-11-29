package vn.troly.app;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Mã hóa PCM 16 kHz mono sang file AAC (ADTS), cùng định dạng với ghi âm cuộc gọi. */
final class AacWriter {
    private static final int RATE = 16000, FREQ_IDX = 8, CHANNELS = 1;
    private final MediaCodec codec;
    private final OutputStream out;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private long samples;

    AacWriter(File f) throws IOException {
        MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS);
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 24000);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        out = new BufferedOutputStream(new FileOutputStream(f), 65536);
    }

    void write(short[] pcm, int n) throws IOException {
        int off = 0;
        while (off < n) {
            int idx = codec.dequeueInputBuffer(10000);
            if (idx < 0) { drain(false); continue; }
            ByteBuffer b = codec.getInputBuffer(idx);
            b.clear();
            b.order(ByteOrder.LITTLE_ENDIAN);
            int count = Math.min(n - off, b.remaining() / 2);
            for (int i = 0; i < count; i++) b.putShort(pcm[off + i]);
            codec.queueInputBuffer(idx, 0, count * 2, samples * 1000000L / RATE, 0);
            samples += count;
            off += count;
            drain(false);
        }
    }

    private void drain(boolean end) throws IOException {
        while (true) {
            int idx = codec.dequeueOutputBuffer(info, end ? 10000 : 0);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (idx < 0) continue; // đổi định dạng đầu ra: bỏ qua
            ByteBuffer b = codec.getOutputBuffer(idx);
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (!config && info.size > 0) {
                byte[] frame = new byte[info.size + 7];
                adts(frame, frame.length);
                b.position(info.offset);
                b.get(frame, 7, info.size);
                out.write(frame);
            }
            codec.releaseOutputBuffer(idx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
        }
    }

    private static void adts(byte[] p, int len) {
        int profile = 2; // AAC LC
        p[0] = (byte) 0xFF;
        p[1] = (byte) 0xF1;
        p[2] = (byte) (((profile - 1) << 6) + (FREQ_IDX << 2) + (CHANNELS >> 2));
        p[3] = (byte) (((CHANNELS & 3) << 6) + (len >> 11));
        p[4] = (byte) ((len & 0x7FF) >> 3);
        p[5] = (byte) (((len & 7) << 5) + 0x1F);
        p[6] = (byte) 0xFC;
    }

    void close() {
        try {
            int idx = codec.dequeueInputBuffer(20000);
            if (idx >= 0) codec.queueInputBuffer(idx, 0, 0, samples * 1000000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            for (int i = 0; i < 50; i++) {
                drain(true);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        } catch (Exception ignored) {
            // vẫn đóng file
        }
        try { codec.stop(); } catch (Exception ignored) { }
        try { codec.release(); } catch (Exception ignored) { }
        try { out.close(); } catch (Exception ignored) { }
    }
}
