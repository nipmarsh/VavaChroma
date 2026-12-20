package org.prism.projector.core;

/**
 * Output Mode (VAVA OutputTypeFragment), shown for SPDIF and HDMI ARC: MtkTvConfig {@code g_audio__spdif},
 * list rows RAW = 4, PCM = 2. OK writes the row's value (also the one in use) and the list stays open.
 *
 * <p>Also VAVA's open behaviour of the Audio menu (SoundFragment.initData, each time the menu is shown): the stored
 * value is read; when it is neither 2 nor 4, 2 (PCM) is written once and PCM shown.
 */
public final class AudioOutputModeSession extends AudioValueSession {
    public static final String KEY = "g_audio__spdif";
    public static final int PCM = 2, RAW = 4;
    /** Row i holds this value (array_output_mode_menu order: RAW, PCM). */
    private static final int[] VALUES = {RAW, PCM};

    public static int[] values() {
        return VALUES.clone();
    }

    public static int rowOf(int value) {
        for (int i = 0; i < VALUES.length; i++) if (VALUES[i] == value) return i;
        return -1;
    }

    /** VAVA's open fix: the value to write when the menu opens with {@code stored}, or {@link #UNREAD} for none. */
    public static int openFix(int stored) {
        return stored == PCM || stored == RAW ? UNREAD : PCM;
    }

    /** The menu's value text: RAW for 4, PCM for anything else (after the open fix it is 2). */
    public static int shown(int stored) {
        return stored == RAW ? RAW : PCM;
    }

    @Override
    public boolean isValid(int v) {
        return rowOf(v) >= 0;
    }
}
