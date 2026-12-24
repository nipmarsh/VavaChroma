package org.prism.projector.core;

/**
 * Audio-video Sync (VAVA SyncFragment): a seek bar 0..10 over Settings.Global {@code sound_audio_video_sync}
 * (default 0). Nothing is written on open (VAVA sets the progress before it listens). Each change of the bar
 * (Left/Right, one step each) writes the setting; Back closes without a write.
 *
 * <p>VAVA sent progress x 25 ms as the whole speaker delay. The TV driver's automatic lip-sync writes the same value
 * (110 ms on HDMI, 418 or 446 ms in Prism's player, measured 2026-12-24), so VAVA's bar replaced it: 1 to 4 made the
 * sound earlier, 0 took the lip-sync away, and the next source or clip dropped the choice. Here 0 is automatic and
 * each step adds to it; {@link Keeper} applies it again when the driver has written its own value.
 */
public final class AudioSyncSession extends AudioValueSession {
    public static final String KEY = "sound_audio_video_sync";
    public static final int DEFAULT = 0;
    public static final int MAX = 10;
    /** Milliseconds per step (VAVA's 25), less where the automatic delay leaves less room. */
    public static final int DELAY_STEP = 25;
    /** The audio service refuses values outside 0..250. */
    public static final int DELAY_MAX = 250;

    /** The bar's position for a stored value (android.widget.ProgressBar clamps to 0..max). */
    public static int progressOf(int stored) {
        return Math.max(0, Math.min(MAX, stored));
    }

    /** The speaker delay for {@code progress} on top of the automatic one; that one alone when it is over 250. */
    public static int delayOf(int automatic, int progress) {
        return automatic + progress * Math.max(0, Math.min(DELAY_STEP, (DELAY_MAX - automatic) / MAX));
    }

    /** A delay the audio service takes. */
    public static boolean isDelay(int delay) {
        return delay >= 0 && delay <= DELAY_MAX;
    }

    /** Tells the driver's automatic delay from the one written here, and says what to write. One thread only. */
    public static final class Keeper {
        private int automatic, written;

        /** The two values of the last run ({@link #UNREAD} when there are none), so a restart does not add twice. */
        public Keeper(int automatic, int written) {
            this.automatic = automatic;
            this.written = written;
        }

        /** The delay to write now that {@code actual} is set, or null when nothing has to be written. */
        public Integer next(int actual, int progress) {
            if (automatic == UNREAD || actual != written) automatic = actual;      // the driver has set its own
            int want = delayOf(automatic, progress);
            written = want;
            return want == actual || !isDelay(want) ? null : want;
        }

        public int automatic() {
            return automatic;
        }

        public int written() {
            return written;
        }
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
