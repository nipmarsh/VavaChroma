package org.prism.projector.core;

/**
 * The light source current table and the command that applies a row of it.
 *
 * The rows must stay exactly equal to the table the projector's own settings app uses (R, G, B current per
 * step, dimmest first); tools/tests/test_smc_interface.py compares them to the original on every run.
 */
public final class LightPresets {
    private LightPresets() {}

    /** One row per brightness step 1..10 (index 0..9): {R, G, B}. */
    public static final int[][] ROWS = {
        {70, 50, 80},
        {100, 80, 110},
        {130, 110, 140},
        {160, 140, 170},
        {190, 170, 200},
        {220, 200, 230},
        {250, 230, 260},
        {280, 260, 290},
        {310, 290, 320},
        {340, 320, 350},
    };

    /** Light model 0 and 1 are fixed rows of the table, model 2 is the user's own brightness. */
    public static final int MODEL_FIRST_FIXED = 0;
    public static final int MODEL_SECOND_FIXED = 1;
    public static final int MODEL_CUSTOM = 2;

    private static final int FIXED_ROW_MODEL_0 = 9;
    private static final int FIXED_ROW_MODEL_1 = 8;
    private static final int STORED_MIN = 1;
    private static final int STORED_MAX = 10;
    private static final int CURRENT_Y = 100;

    /** The command string for one row, ready for setGeneralStrCmd. */
    public static String command(int index) {
        if (index < 0 || index >= ROWS.length) {
            throw new IllegalArgumentException("light row " + index + " is outside 0.." + (ROWS.length - 1));
        }
        int[] row = ROWS[index];
        return "AT+SetCurrent=R:" + row[0] + ",G:" + row[1] + ",B:" + row[2] + ",Y:" + CURRENT_Y + "\n";
    }

    /** The stored brightness (1..10) forced into its valid range. */
    public static int clampStored(int lightBrightness) {
        return Math.max(STORED_MIN, Math.min(STORED_MAX, lightBrightness));
    }

    /** True when the stored brightness is valid; a clamped value is only shown, never sent to the light. */
    public static boolean storedNeedsSend(int lightBrightness) {
        return lightBrightness >= STORED_MIN && lightBrightness <= STORED_MAX;
    }

    /** Table row for a light model and the stored custom brightness. */
    public static int indexFor(int lightModel, int lightBrightness) {
        switch (lightModel) {
            case MODEL_FIRST_FIXED:
                return FIXED_ROW_MODEL_0;
            case MODEL_SECOND_FIXED:
                return FIXED_ROW_MODEL_1;
            case MODEL_CUSTOM:
                return clampStored(lightBrightness) - 1;
            default:
                throw new IllegalArgumentException("unknown light model " + lightModel);
        }
    }
}
