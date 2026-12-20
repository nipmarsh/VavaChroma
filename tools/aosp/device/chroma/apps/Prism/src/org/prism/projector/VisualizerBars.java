package org.prism.projector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.audiofx.Visualizer;
import android.util.Log;
import android.view.View;

/**
 * The music screen's spectrum (mockup 12): 24 round bars, 22 wide with 12 between them, up to 200 high, in Prism's
 * purple-to-blue (85 %). An {@link Visualizer} on the player's audio session feeds them FFT frames; they fall back
 * slowly when the sound stops. No RECORD_AUDIO, an unsupported session, or {@link #stop()}: no bars, no crash.
 */
final class VisualizerBars extends View {
    static final int BARS = 24, BAR_W = 22, BAR_GAP = 12, HEIGHT = 200;
    private static final String TAG = PlayerEngine.TAG;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float[] level = new float[BARS];
    private Visualizer viz;
    private int session;
    private Shader shader;
    private int shaderH;

    VisualizerBars(Context c) {
        super(c);
    }

    /** The session the bars follow; 0 or the same one keeps what runs. Returns true while capturing. */
    boolean start(int audioSessionId) {
        if (audioSessionId == session && viz != null) return true;
        stop();
        if (audioSessionId <= 0) return false;
        if (getContext().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "media music visualizer off: no RECORD_AUDIO");
            return false;
        }
        Visualizer v = null;
        try {
            v = new Visualizer(audioSessionId);
            int[] range = Visualizer.getCaptureSizeRange();
            v.setCaptureSize(Math.max(range[0], Math.min(range[1], 512)));
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer vz, byte[] w, int rate) {}

                @Override public void onFftDataCapture(Visualizer vz, byte[] fft, int rate) {
                    feed(fft);
                }
            }, Math.min(Visualizer.getMaxCaptureRate(), 20000), false, true);
            v.setEnabled(true);
            viz = v;
            session = audioSessionId;
            Log.i(TAG, "media music visualizer on session=" + audioSessionId);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "media music visualizer off: " + e);
            if (v != null) {
                try {
                    v.release();
                } catch (RuntimeException ignored) {
                    // already gone
                }
            }
            session = 0;
            return false;
        }
    }

    void stop() {
        if (viz != null) {
            try {
                viz.setEnabled(false);
            } catch (RuntimeException ignored) {
                // released by the engine already
            }
            viz.release();
            viz = null;
        }
        session = 0;
        java.util.Arrays.fill(level, 0f);
        invalidate();
    }

    boolean running() {
        return viz != null;
    }

    /** FFT bytes (re, im pairs after the DC/Nyquist pair) into 24 log-spaced bands, 0..1 in dB. */
    private void feed(byte[] fft) {
        if (fft == null || fft.length < 8) return;
        int n = fft.length / 2;
        double lo = 1, hi = n - 1;
        for (int b = 0; b < BARS; b++) {
            int k0 = (int) Math.floor(lo * Math.pow(hi / lo, b / (double) BARS));
            int k1 = Math.max(k0 + 1, (int) Math.floor(lo * Math.pow(hi / lo, (b + 1) / (double) BARS)));
            double sum = 0;
            int cnt = 0;
            for (int k = k0; k < k1 && k < n; k++) {
                double re = fft[2 * k], im = fft[2 * k + 1];
                sum += Math.hypot(re, im);
                cnt++;
            }
            double mag = cnt > 0 ? sum / cnt : 0;
            float v = (float) Math.max(0, Math.min(1, (20 * Math.log10(mag + 1)) / 40.0));
            // rise at once, fall slowly
            level[b] = v > level[b] ? v : level[b] * 0.82f + v * 0.18f;
        }
        postInvalidateOnAnimation();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        Context c = getContext();
        setMeasuredDimension(Ui.px(c, BARS * BAR_W + (BARS - 1) * BAR_GAP), Ui.px(c, HEIGHT));
    }

    @Override protected void onDraw(Canvas cv) {
        Context c = getContext();
        float bw = Ui.fx(c, BAR_W), gap = Ui.fx(c, BAR_GAP), h = getHeight();
        if (shader == null || shaderH != (int) h) {
            shader = new LinearGradient(0, 0, 0, h, MediaUi.CHIP_AUDIO, Ui.BLUE, Shader.TileMode.CLAMP);
            shaderH = (int) h;
        }
        p.setShader(shader);
        p.setAlpha(217);
        for (int b = 0; b < BARS; b++) {
            float bh = Math.max(bw, level[b] * h);
            float x = b * (bw + gap);
            r.set(x, h - bh, x + bw, h);
            cv.drawRoundRect(r, bw / 2, bw / 2, p);
        }
    }
}
