package org.prism.projector.core;

/**
 * The light during the cool-down before a restart (user decisions 2026-12-19 and, for the lowest level, 2026-12-23): dimmed to VAVA's own brightness level
 * {@link #LEVEL} (of 1..10) while the fans cool the projector, only when the light runs above it, and the user's own
 * light given back exactly once.
 * <ul>
 * <li><b>Dim</b>: VAVA's brightness slider at {@link #LEVEL} ({@link #dimPlan}: {@code light_model=2,
 *     light_brightness=1, light_brightness_customer=1}, then LightPresets row 0) — the light screen's own request,
 *     never a current value. The fixed modes (Bright = 10, Standard = 9) have no brightness of their own: the slider
 *     is the only VAVA way below them, so the light passes to Customized 1 for the cooling. The three keys
 *     as they were are saved first ({@link #KEY_SAVED}, {@link #encode}), so a restart or a crash mid-cooling still
 *     finds them.</li>
 * <li><b>Restore</b> ({@link #plan}): when every key still holds either our dim value or the saved one (nobody else
 *     wrote since), the saved custom value goes back, then the light screen's mode request for the saved model
 *     (Bright: row 9, Standard: row 8, Customized: the saved custom row), then every key exactly as saved. When
 *     someone else wrote one (VAVA's PoweronService at the next start, or the user's own choice), nothing is sent
 *     and only the brightness keys still holding our dim value are put back (the model is theirs). The saved marker goes only once that is done.</li>
 * </ul>
 * Plain Java: the guard reads and writes Settings.Global and sends through {@code HardwareGuard.setLight}.
 */
public final class LightDim {
    /** VAVA's light brightness level during the cool-down (1..10; 10 = Bright, 9 = Standard). */
    public static final int LEVEL = 1;
    /** The dim request's model: the slider's (Customized). */
    public static final int DIM_MODEL = LightPresets.MODEL_CUSTOM;
    /** Settings.Global: the three light keys as they were before the dim ({@link #encode}); missing = not dimmed. */
    public static final String KEY_SAVED = "prism_cooldown_light_saved";
    /** The light keys the dim writes, in this order everywhere here. */
    public static final String[] KEYS = {LightPlan.KEY_MODEL, LightPlan.KEY_BRIGHTNESS, LightPlan.KEY_CUSTOMER};
    /** What the dim leaves in {@link #KEYS}. */
    public static final String[] DIMMED = {String.valueOf(DIM_MODEL), String.valueOf(LEVEL), String.valueOf(LEVEL)};

    private static final String SEP = "|";
    private static final String MISSING = "~";

    private LightDim() {}

    /** The dim request: VAVA's slider at {@link #LEVEL}. */
    public static LightPlan dimPlan() {
        return LightPlan.forSlider(LEVEL);
    }

    /** The level the light runs at for the stored {@link #KEYS} strings (VAVA's defaults for a missing key). */
    public static int level(String[] keys) {
        int model = intOf(keys[0], LightPlan.DEFAULT_MODEL);
        return LightPlan.shownBrightness(model, intOf(keys[1], LightPlan.DEFAULT_BRIGHTNESS),
                intOf(keys[2], LightPlan.DEFAULT_BRIGHTNESS));
    }

    /** The light runs above {@link #LEVEL}: the dim is worth doing. */
    public static boolean needed(String[] keys) {
        return keys != null && keys.length == KEYS.length && level(keys) > LEVEL;
    }

    /** The three stored strings as one value for {@link #KEY_SAVED} (a missing key kept as missing). */
    public static String encode(String[] keys) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < KEYS.length; i++) {
            if (i > 0) b.append(SEP);
            String v = keys[i];
            if (v != null && (v.contains(SEP) || v.startsWith(MISSING))) {
                throw new IllegalArgumentException("light key " + KEYS[i] + " value " + v);
            }
            b.append(v == null ? MISSING : v);
        }
        return b.toString();
    }

    /** {@link #encode}'s value back as three strings, or null when there is none or it is not one. */
    public static String[] decode(String saved) {
        if (saved == null) return null;
        String[] p = saved.split("\\|", -1);
        if (p.length != KEYS.length) return null;
        for (int i = 0; i < p.length; i++) {
            if (MISSING.equals(p[i])) p[i] = null;
        }
        return p;
    }

    /** What a restore does. */
    public static final class Restore {
        /** Send the light screen's mode request for {@link #model} (after the saved custom value is back). */
        public final boolean send;
        /** The mode request's model (0..2): the saved model as VAVA's light menu shows it. */
        public final int model;
        /** Per key of {@link #KEYS}: write the saved string back. */
        public final boolean[] put;

        Restore(boolean send, int model, boolean[] put) {
            this.send = send;
            this.model = model;
            this.put = put;
        }
    }

    /** The restore for the {@code saved} keys when the keys hold {@code now} (null: unreadable). */
    public static Restore plan(String[] saved, String[] now) {
        int model = LightPlan.shownModel(intOf(saved[0], LightPlan.DEFAULT_MODEL));
        boolean[] put = new boolean[KEYS.length];
        if (now == null || now.length != KEYS.length) return new Restore(false, model, put);
        boolean ours = true;
        for (int i = 0; i < KEYS.length; i++) {
            if (!eq(now[i], DIMMED[i]) && !eq(now[i], saved[i])) ours = false;
        }
        for (int i = 0; i < KEYS.length; i++) {
            // someone else wrote: the model is theirs (2 may be the user's own Customized), a value still at ours goes back
            put[i] = ours || (i > 0 && eq(now[i], DIMMED[i]) && !eq(now[i], saved[i]));
        }
        return new Restore(ours, model, put);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static int intOf(String v, int def) {
        return GeneralStore.intOf(v, def);
    }
}
