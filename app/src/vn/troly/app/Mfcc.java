package vn.troly.app;

/**
 * Đặc trưng giọng nói (MFCC 13 hệ số, khung 25 ms, bước 10 ms) và so khớp DTW,
 * dùng để so lời anh vừa nói với các mẫu từ khóa đã dạy.
 */
final class Mfcc {
    static final int RATE = 16000, WIN = 400, HOP = 160, NFFT = 512, NMEL = 26, NCEP = 13;
    private static final double[] HAMMING = new double[WIN];
    private static final double[][] MEL = new double[NMEL][NFFT / 2 + 1];
    private static final double[][] DCT = new double[NCEP][NMEL];

    static {
        for (int i = 0; i < WIN; i++) HAMMING[i] = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (WIN - 1));
        double lo = mel(20), hi = mel(7600);
        int[] bin = new int[NMEL + 2];
        for (int m = 0; m < NMEL + 2; m++) {
            double hz = imel(lo + (hi - lo) * m / (NMEL + 1));
            bin[m] = (int) Math.floor((NFFT + 1) * hz / RATE);
        }
        for (int m = 1; m <= NMEL; m++) {
            for (int k = bin[m - 1]; k < bin[m]; k++) MEL[m - 1][k] = (k - bin[m - 1]) / (double) Math.max(1, bin[m] - bin[m - 1]);
            for (int k = bin[m]; k < bin[m + 1]; k++) MEL[m - 1][k] = (bin[m + 1] - k) / (double) Math.max(1, bin[m + 1] - bin[m]);
        }
        for (int c = 0; c < NCEP; c++)
            for (int m = 0; m < NMEL; m++) DCT[c][m] = Math.cos(Math.PI * c * (m + 0.5) / NMEL);
    }

    private Mfcc() {}

    private static double mel(double hz) { return 1127 * Math.log(1 + hz / 700); }
    private static double imel(double m) { return 700 * (Math.exp(m / 1127) - 1); }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len, wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = a + len / 2;
                    double xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    double t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
                }
            }
        }
    }

    /** MFCC của đoạn pcm[off, off+len), đã trừ trung bình (bớt ảnh hưởng của micro và phòng). */
    static float[][] compute(short[] pcm, int off, int len) {
        int frames = len < WIN ? 0 : 1 + (len - WIN) / HOP;
        float[][] out = new float[frames][NCEP];
        double[] re = new double[NFFT], im = new double[NFFT], pw = new double[NFFT / 2 + 1], e = new double[NMEL];
        for (int f = 0; f < frames; f++) {
            int s = off + f * HOP;
            java.util.Arrays.fill(re, 0);
            java.util.Arrays.fill(im, 0);
            for (int i = 0; i < WIN; i++) {
                double prev = (s + i - 1 >= off) ? pcm[s + i - 1] : pcm[s + i];
                re[i] = (pcm[s + i] - 0.97 * prev) * HAMMING[i];
            }
            fft(re, im);
            for (int k = 0; k <= NFFT / 2; k++) pw[k] = re[k] * re[k] + im[k] * im[k];
            for (int m = 0; m < NMEL; m++) {
                double sum = 0;
                for (int k = 0; k <= NFFT / 2; k++) sum += MEL[m][k] * pw[k];
                e[m] = Math.log(Math.max(sum, 1e-3));
            }
            for (int c = 0; c < NCEP; c++) {
                double sum = 0;
                for (int m = 0; m < NMEL; m++) sum += DCT[c][m] * e[m];
                out[f][c] = (float) sum;
            }
        }
        if (frames > 0) {
            for (int c = 0; c < NCEP; c++) {
                double mean = 0;
                for (float[] v : out) mean += v[c];
                mean /= frames;
                double var = 0;
                for (float[] v : out) { v[c] -= (float) mean; var += v[c] * v[c]; }
                if (c > 0) { // chuẩn hóa độ lệch (bớt ảnh hưởng của tiếng ồn và độ to)
                    float sd = (float) Math.sqrt(var / frames + 1e-6);
                    for (float[] v : out) v[c] /= sd;
                }
            }
        }
        return out;
    }

    /** Vị trí [đầu, cuối) của phần có tiếng nói, cắt bỏ khoảng lặng hai đầu (chừa 0,1 giây). */
    static int[] speechSpan(short[] pcm, int len) {
        int frames = len / HOP;
        if (frames < 3) return new int[]{0, 0};
        double[] rms = new double[frames];
        double max = 0;
        for (int f = 0; f < frames; f++) {
            double sum = 0;
            for (int i = f * HOP; i < (f + 1) * HOP; i++) sum += (double) pcm[i] * pcm[i];
            rms[f] = Math.sqrt(sum / HOP);
            max = Math.max(max, rms[f]);
        }
        double[] sorted = rms.clone();
        java.util.Arrays.sort(sorted);
        double floor = sorted[frames / 10];
        double th = Math.max(120, Math.max(floor * 2.5, max * 0.08));
        int a = -1, b = -1;
        for (int f = 0; f < frames; f++) if (rms[f] >= th) { if (a < 0) a = f; b = f; }
        if (a < 0) return new int[]{0, 0};
        a = Math.max(0, a - 10);
        b = Math.min(frames, b + 11);
        return new int[]{a * HOP, Math.min(len, b * HOP)};
    }

    private static float dist(float[] x, float[] y) {
        float s = 0;
        for (int i = 1; i < NCEP; i++) { float d = x[i] - y[i]; s += d * d; } // bỏ hệ số 0 (độ to)
        return (float) Math.sqrt(s);
    }

    /**
     * Khoảng cách DTW trung bình theo đường đi giữa mẫu t và đoạn x.
     * Cho phép mẫu khớp vào bất kỳ đâu trong x (x có thể dài hơn, lẫn lời khác).
     */
    static float subDtw(float[][] t, float[][] x) {
        int T = t.length, X = x.length;
        if (T == 0 || X == 0) return Float.MAX_VALUE;
        float[] prev = new float[X], cur = new float[X];
        int[] pl = new int[X], cl = new int[X];
        for (int j = 0; j < X; j++) { prev[j] = dist(t[0], x[j]); pl[j] = 1; }
        for (int i = 1; i < T; i++) {
            cur[0] = prev[0] + dist(t[i], x[0]);
            cl[0] = pl[0] + 1;
            for (int j = 1; j < X; j++) {
                float d = dist(t[i], x[j]);
                float best = prev[j - 1];
                int len = pl[j - 1];
                if (prev[j] < best) { best = prev[j]; len = pl[j]; }
                if (cur[j - 1] < best) { best = cur[j - 1]; len = cl[j - 1]; }
                cur[j] = best + d;
                cl[j] = len + 1;
            }
            float[] tf = prev; prev = cur; cur = tf;
            int[] tl = pl; pl = cl; cl = tl;
        }
        float best = Float.MAX_VALUE;
        for (int j = 0; j < X; j++) {
            // chuẩn hóa theo độ dài đường đi, nhưng không cho đường đi ngắn hơn mẫu được lợi
            float v = prev[j] / Math.max(pl[j], T);
            if (v < best) best = v;
        }
        return best;
    }
}
