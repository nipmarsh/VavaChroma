package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Audio menu (VAVA SoundFragment) and its Reset (ConfirmWindow "SOUND"). Rows in VAVA's order, with Prism's Surround Sound
 * ({@link SurroundSession}) after the first: Audio Mode, Surround Sound, Output Device, Output Mode (only for SPDIF and HDMI ARC), Audio-video Sync, Reset. Each time the menu is shown it
 * reads sound_style, sound_output_device, sound_audio_video_sync and g_audio__spdif, and applies VAVA's open fix of
 * g_audio__spdif ({@link AudioOutputModeSession#openFix}); it writes nothing else on open or Back.
 *
 * <p>Reset (OK on Reset, then OK on the dialog's Reset): sound_style = 1, sound_output_device = 0,
 * sound_audio_video_sync = 0 (Settings only, VAVA's resetSound), then the Built-in Speaker sequence
 * ({@link AudioDeviceSession#steps}(0)), then the Audio menu closes. VAVA does not send a speaker delay and does not
 * touch g_audio__spdif on reset; neither do we.
 */
public final class AudioSession {
    public static final int MODE = 0, DEVICE = 1, OUTPUT_MODE = 2, SYNC = 3, RESET = 4, SURROUND = 5;
    /** No description for this row. */
    public static final int NO_DESCRIPTION = -1;

    /** The values the menu read (raw, as stored); {@code spdif} is {@link AudioValueSession#UNREAD} when unreadable. */
    public static final class Values {
        public final int style, device, sync, spdif, surround;

        public Values(int style, int device, int sync, int spdif, int surround) {
            this.surround = surround;
            this.style = style;
            this.device = device;
            this.sync = sync;
            this.spdif = spdif;
        }

        @Override
        public String toString() {
            return "style=" + style + " device=" + device + " sync=" + sync + " spdif="
                    + (spdif == AudioValueSession.UNREAD ? "unreadable" : String.valueOf(spdif))
                    + " surround=" + surround;
        }
    }

    private Values open;
    private Values beforeReset;      // the values the last reset replaced (test hook undo), null when none

    /** The menu is shown with {@code v}. */
    public void open(Values v) {
        open = v;
    }

    public Values values() {
        return open;
    }

    /** The rows for output device {@code device}, top to bottom. */
    public static List<Integer> rows(int device) {
        List<Integer> r = new ArrayList<>();
        r.add(MODE);
        r.add(SURROUND);
        r.add(DEVICE);
        if (AudioDeviceSession.showsOutputMode(device)) r.add(OUTPUT_MODE);
        r.add(SYNC);
        r.add(RESET);
        return Collections.unmodifiableList(r);
    }

    /**
     * The description shown for the focused row at {@code index} (SoundFragment.onChildFocusChange works on the
     * position, not the row; Prism's own Surround Sound row at 1 has none): 0 Audio Mode's, 2 Output Device's, 3 the sync description only when the Output Mode
     * row is not shown; no description otherwise (so Audio-video Sync has none when Output Mode is shown, Reset never).
     * Returns MODE, DEVICE, SYNC or {@link #NO_DESCRIPTION}.
     */
    public static int descriptionAt(int index, boolean outputModeShown) {
        if (index == 0) return MODE;
        if (index == 2) return DEVICE;
        if (index == 3 && !outputModeShown) return SYNC;
        return NO_DESCRIPTION;
    }

    /** Right opens a row's screen like OK, except on Reset (its forward arrow is hidden, RightBaseFragment.onKeyDown). */
    public static boolean rightOpens(int row) {
        return row != RESET;
    }

    /**
     * The row focused when the menu is shown again: the last clicked or focused position, as VAVA's
     * RightBaseFragment does; -1 when that position no longer exists (VAVA then focuses nothing).
     */
    public static int focusOnReturn(int lastIndex, int rowCount) {
        return lastIndex >= 0 && lastIndex < rowCount ? lastIndex : -1;
    }

    /**
     * As {@link #focusOnReturn(int, int)}, but a greyed row (Output Mode with no transport) cannot take the focus:
     * the nearest enabled row below it, else above it, does (else -1).
     */
    public static int focusOnReturn(int lastIndex, boolean[] enabled) {
        int f = focusOnReturn(lastIndex, enabled.length);
        if (f < 0 || enabled[f]) return f;
        for (int d = 1; d < enabled.length; d++) {
            if (f + d < enabled.length && enabled[f + d]) return f + d;
            if (f - d >= 0 && enabled[f - d]) return f - d;
        }
        return -1;
    }

    /** VAVA's resetSound values {sound_style, sound_output_device, sound_audio_video_sync}, then Prism's surround. */
    public static int[] resetValues() {
        return new int[] {AudioModeSession.DEFAULT, AudioDeviceSession.DEFAULT, AudioSyncSession.DEFAULT,
            SurroundSession.DEFAULT};
    }

    /** A reset is about to replace the values read on open: remember them for the undo. */
    public void resetting() {
        beforeReset = open;
    }

    /** The values the undo puts back (Settings, then the device sequence of the old device), once; null when none. */
    public Values undoReset() {
        Values v = beforeReset;
        beforeReset = null;
        return v;
    }
}
