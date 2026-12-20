package org.prism.projector.core;

/**
 * Audio-video Sync (VAVA SyncFragment): a seek bar 0..10 over Settings.Global {@code sound_audio_video_sync}
 * (default 0). Nothing is written on open (VAVA sets the progress before it listens). Each change of the bar
 * (Left/Right, one step each) writes the setting and then MtkTvFApiAudio.setSoundSpeakerDelay(progress x 25); Back
 * closes without a write.
 */
public final class AudioSyncSession extends AudioValueSession {
    public static final String KEY = "sound_audio_video_sync";
    public static final int DEFAULT = 0;
    public static final int MAX = 10;
    /** Milliseconds of speaker delay per step (VAVA: progress * 25). */
    public static final int DELAY_STEP = 25;
    /** MtkTvFApiAudioBase.setSoundSpeakerDelay refuses values outside 0..250. */
    public static final int DELAY_MAX = 250;

    /** The bar's position for a stored value (android.widget.ProgressBar clamps to 0..max). */
    public static int progressOf(int stored) {
        return Math.max(0, Math.min(MAX, stored));
    }

    /** The speaker delay VAVA sends for {@code progress}. */
    public static int delayOf(int progress) {
        return progress * DELAY_STEP;
    }

    /** A delay VAVA can send: 0..250 in steps of 25. */
    public static boolean isDelay(int delay) {
        return delay >= 0 && delay <= DELAY_MAX && delay % DELAY_STEP == 0;
    }

    /** The bar after one key press from {@code progress} ({@code dir} -1 Left, +1 Right): SeekBar's step of 1. */
    public static int step(int progress, int dir) {
        return progressOf(progress + (dir < 0 ? -1 : dir > 0 ? 1 : 0));
    }

    @Override
    public boolean isValid(int v) {
        return v >= 0 && v <= MAX;
    }
}
