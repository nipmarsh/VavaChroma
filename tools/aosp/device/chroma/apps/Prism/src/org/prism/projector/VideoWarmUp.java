package org.prism.projector;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

/**
 * The video chip's first start after a restart takes 4.4 s: it takes 161 MB in one piece and Android has to clear that
 * place first. Later starts take 0.05 s (measured 2026-12-25). So one decoder is started and released here, once, soon
 * after the projector's start and off the main thread, and the first video opens at once. Never later: starting a
 * decoder can take the chip away from a video that plays.
 */
final class VideoWarmUp {
    private static final long LATEST_MS = 120_000;
    private static final String DECODER = "OMX.MS.AVC.Decoder";
    private static boolean done;

    static synchronized void start(Context c) {
        if (done) return;
        done = true;
        if (SystemClock.elapsedRealtime() > LATEST_MS) return;      // Prism started again, not the projector
        AudioManager audio = c.getApplicationContext().getSystemService(AudioManager.class);
        new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            if (audio != null && audio.isMusicActive()) return;     // something plays already
            long t = SystemClock.elapsedRealtime();
            SurfaceTexture texture = new SurfaceTexture(false);
            Surface surface = new Surface(texture);
            MediaCodec codec = null;
            try {
                codec = MediaCodec.createByCodecName(DECODER);
                codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080), surface,
                        null, 0);
                codec.start();
                Log.i(HardwareGuard.TAG, "video warm up: " + (SystemClock.elapsedRealtime() - t) + " ms");
            } catch (Exception e) {     // the first video then only opens as slowly as before
                Log.w(HardwareGuard.TAG, "video warm up not done: " + e);
            } finally {
                if (codec != null) codec.release();
                surface.release();
                texture.release();
            }
        }, "video-warm-up").start();
    }

    private VideoWarmUp() {}
}
