package org.prism.projector.core;

/**
 * Audio Mode (VAVA SoundModelFragment): Settings.Global {@code sound_style}, default 1. The bar shows VAVA's five
 * options left to right as Standard, Movie, News, Sports, Music = values 1, 4, 6, 3, 5. OK writes the value (also
 * the one in use) and the bar stays open; Left/Right only move the focus; Back closes without a write. Nothing else
 * reads sound_style (VAVA's TVService watches g_audio__sound_mode, not this key), so the write is Settings only.
 */
public final class AudioModeSession extends AudioValueSession {
    public static final String KEY = "sound_style";
    public static final int DEFAULT = 1;
    /** Tile i holds this value (array_audio_mode_option order). */
    private static final int[] VALUES = {1, 4, 6, 3, 5};

    public static int[] values() {
        return VALUES.clone();
    }

    /** The tile of {@code value}, or -1 (VAVA then checks no tile and leaves the focus on the first). */
    public static int tileOf(int value) {
        for (int i = 0; i < VALUES.length; i++) if (VALUES[i] == value) return i;
        return -1;
    }

    /**
     * The Audio menu's value text (RightBaseFragment.getSoundMode): 1 Standard, 3 Sports, 4 Movie, 5 Music,
     * 6 News, anything else Standard. Returned as the tile index of that label.
     */
    public static int labelTile(int value) {
        int t = tileOf(value);
        return t < 0 ? 0 : t;
    }

    @Override
    public boolean isValid(int v) {
        return tileOf(v) >= 0;
    }
}
