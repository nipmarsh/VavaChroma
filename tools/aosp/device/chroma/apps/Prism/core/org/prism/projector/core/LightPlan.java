package org.prism.projector.core;

/**
 * What one light request writes, in VAVA's order: Settings.Global keys before the {@code AT+SetCurrent} command, the
 * table row of the command, and Settings keys after it. Two kinds of request, as VAVA's two light screens:
 *
 * <ul>
 * <li><b>mode</b> (VAVA LSMBottomFragment.onOptionClick, OK on Bright / Standard / Customized):
 *     {@code light_model} = model first; then
 *     <ul>
 *     <li>model 0 (Bright): command row 9, then {@code light_brightness} = 10;</li>
 *     <li>model 1 (Standard): command row 8, then {@code light_brightness} = 9;</li>
 *     <li>model 2 (Customized): the stored {@code light_brightness_customer} (missing = 9) forced into 1..10, written
 *         back only when it was outside; command row customer - 1; {@code light_brightness} is not written.</li>
 *     </ul></li>
 * <li><b>slider</b> (VAVA LightBrightnessFragment.updateValues, 500 ms after the last move): {@code light_model} = 2,
 *     {@code light_brightness} = b, {@code light_brightness_customer} = b, then command row b - 1.</li>
 * </ul>
 * The row is always {@link LightPresets#indexFor}{@code (model, brightness)}; this class never builds a command.
 * Plain Java, immutable.
 */
public final class LightPlan {
    public static final String KEY_MODEL = "light_model";
    public static final String KEY_BRIGHTNESS = "light_brightness";
    public static final String KEY_CUSTOMER = "light_brightness_customer";

    /** VAVA's value for a missing key: getLightMode(...) defaults to 1, getSettingGlobalInt(..., 9) to 9. */
    public static final int DEFAULT_MODEL = 1;
    public static final int DEFAULT_BRIGHTNESS = 9;

    /** The brightness argument of a mode request: the stored brightness is used, read when the write runs. */
    public static final int STORED = -1;

    public static final int MIN = 1;
    public static final int MAX = 10;

    /** True for a slider request, false for a mode request. */
    public final boolean slider;
    /** The light model the command is for (0, 1 or 2). */
    public final int model;
    /** The stored brightness (1..10) the row stands for: 10 for model 0, 9 for model 1, else the custom value. */
    public final int brightness;

    private final String[] beforeKeys;
    private final int[] beforeValues;
    private final String[] afterKeys;
    private final int[] afterValues;

    private LightPlan(boolean slider, int model, int brightness, String[] bk, int[] bv, String[] ak, int[] av) {
        this.slider = slider;
        this.model = model;
        this.brightness = brightness;
        this.beforeKeys = bk;
        this.beforeValues = bv;
        this.afterKeys = ak;
        this.afterValues = av;
    }

    /** A request the guard accepts: model 0/1/2 with {@link #STORED} (mode), or model 2 with 1..10 (slider). */
    public static boolean valid(int model, int brightness) {
        if (brightness == STORED) return model >= LightPresets.MODEL_FIRST_FIXED && model <= LightPresets.MODEL_CUSTOM;
        return model == LightPresets.MODEL_CUSTOM && brightness >= MIN && brightness <= MAX;
    }

    /**
     * The plan for a request. {@code storedCustomer} is Settings {@code light_brightness_customer} read just before
     * (missing = {@link #DEFAULT_BRIGHTNESS}); only a mode-2 request uses it.
     */
    public static LightPlan of(int model, int brightness, int storedCustomer) {
        if (!valid(model, brightness)) {
            throw new IllegalArgumentException("not a light request: model " + model + " brightness " + brightness);
        }
        return brightness == STORED ? forMode(model, storedCustomer) : forSlider(brightness);
    }

    /** OK on a mode tile (VAVA LSMBottomFragment.onOptionClick). */
    public static LightPlan forMode(int model, int storedCustomer) {
        switch (model) {
            case LightPresets.MODEL_FIRST_FIXED:
                return new LightPlan(false, model, MAX, new String[] {KEY_MODEL}, new int[] {model},
                        new String[] {KEY_BRIGHTNESS}, new int[] {MAX});
            case LightPresets.MODEL_SECOND_FIXED:
                return new LightPlan(false, model, MAX - 1, new String[] {KEY_MODEL}, new int[] {model},
                        new String[] {KEY_BRIGHTNESS}, new int[] {MAX - 1});
            case LightPresets.MODEL_CUSTOM: {
                int c = LightPresets.clampStored(storedCustomer);
                if (c != storedCustomer) {
                    return new LightPlan(false, model, c, new String[] {KEY_MODEL, KEY_CUSTOMER}, new int[] {model, c},
                            new String[0], new int[0]);
                }
                return new LightPlan(false, model, c, new String[] {KEY_MODEL}, new int[] {model}, new String[0], new int[0]);
            }
            default:
                throw new IllegalArgumentException("unknown light model " + model);
        }
    }

    /** The slider settled on {@code brightness} 1..10 (VAVA LightBrightnessFragment.updateValues). */
    public static LightPlan forSlider(int brightness) {
        if (brightness < MIN || brightness > MAX) {
            throw new IllegalArgumentException("slider brightness " + brightness + " is outside " + MIN + ".." + MAX);
        }
        int m = LightPresets.MODEL_CUSTOM;
        return new LightPlan(true, m, brightness, new String[] {KEY_MODEL, KEY_BRIGHTNESS, KEY_CUSTOMER},
                new int[] {m, brightness, brightness}, new String[0], new int[0]);
    }

    /** The table row: {@link LightPresets#indexFor}{@code (model, brightness)}. */
    public int index() {
        return LightPresets.indexFor(model, brightness);
    }

    public int beforeCount() { return beforeKeys.length; }
    public String beforeKey(int i) { return beforeKeys[i]; }
    public int beforeValue(int i) { return beforeValues[i]; }
    public int afterCount() { return afterKeys.length; }
    public String afterKey(int i) { return afterKeys[i]; }
    public int afterValue(int i) { return afterValues[i]; }

    /** "mode:2" or "slider:5", for log lines. */
    public String request() {
        return slider ? "slider:" + brightness : "mode:" + model;
    }

    /** The writes in order, e.g. "light_model=0,CMD,light_brightness=10", for log lines and tests. */
    public String sequence() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < beforeKeys.length; i++) b.append(beforeKeys[i]).append('=').append(beforeValues[i]).append(',');
        b.append("CMD");
        for (int i = 0; i < afterKeys.length; i++) b.append(',').append(afterKeys[i]).append('=').append(afterValues[i]);
        return b.toString();
    }

    // -------------------------------------------------------------------------------------------------------------
    // What VAVA's screens show (read only; we never write on open)
    // -------------------------------------------------------------------------------------------------------------

    /** The mode VAVA's light menu shows for the stored {@code light_model} (missing = 1): above 2 shows as 2
     *  (LightSettingFragment.updateData); below 0, where VAVA would fail, shows as 0. */
    public static int shownModel(int stored) {
        return Math.max(LightPresets.MODEL_FIRST_FIXED, Math.min(LightPresets.MODEL_CUSTOM, stored));
    }

    /**
     * The brightness VAVA's light menu and slider show: 10 for model 0 and 9 for model 1 (what VAVA's light menu
     * stores in {@code light_brightness} each time it opens), the stored custom brightness (missing = 9) for model 2,
     * forced into 1..10. {@code lightBrightness} is used for any other model, as VAVA's slider does.
     */
    public static int shownBrightness(int storedModel, int lightBrightness, int customer) {
        int m = Math.min(LightPresets.MODEL_CUSTOM, storedModel);
        if (m == LightPresets.MODEL_FIRST_FIXED) return MAX;
        if (m == LightPresets.MODEL_SECOND_FIXED) return MAX - 1;
        if (m == LightPresets.MODEL_CUSTOM) return LightPresets.clampStored(customer);
        return LightPresets.clampStored(lightBrightness);
    }
}
