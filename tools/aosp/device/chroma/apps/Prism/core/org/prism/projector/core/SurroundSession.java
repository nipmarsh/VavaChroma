package org.prism.projector.core;

/**
 * Surround Sound (Prism's own row in the Audio menu, user 2026-12-22): Settings.Global {@link #KEY}, one of the sound
 * chip's effects or none. VAVA leaves them all off. {@code SetupTvService} writes the choice to the TV library, at every
 * start and after a change; only one effect is on at a time.
 */
public final class SurroundSession extends AudioValueSession {
    public static final String KEY = "prism_surround_sound";
    public static final int NONE = 0, DOLBY = 1, MSTAR = 2;
    private static final int NEVER = -1;      // DTS Virtual:X: tried and not wanted (user 2026-12-22), only switched off
    public static final int DEFAULT = MSTAR;

    private static final String[] TV_KEYS = {ImageValues.DOLBY_SOUND, ImageValues.DOLBY_SURROUND,
        ImageValues.DTS_VIRTUAL_X, ImageValues.MSTAR_SURROUND};
    private static final int[] EFFECT_OF_KEY = {DOLBY, DOLBY, NEVER, MSTAR};

    public static int[] values() {
        return new int[] {NONE, DOLBY, MSTAR};
    }

    /** {@code stored}, or the default when it is not one of ours. */
    public static int effect(int stored) {
        return stored >= NONE && stored <= MSTAR ? stored : DEFAULT;
    }

    /** The TV library's keys in the order to write them for {@code effect}: the others off first, then its own on. */
    public static String[] tvKeys(int effect) {
        String[] r = new String[TV_KEYS.length];
        int n = 0;
        for (int on = 0; on <= 1; on++) {
            for (String k : TV_KEYS) if (tvValue(k, effect) == on) r[n++] = k;
        }
        return r;
    }

    public static int tvValue(String key, int effect) {
        for (int i = 0; i < TV_KEYS.length; i++) if (TV_KEYS[i].equals(key)) return EFFECT_OF_KEY[i] == effect ? 1 : 0;
        throw new IllegalArgumentException(key);
    }

    @Override
    public boolean isValid(int v) {
        return v == effect(v);
    }
}
