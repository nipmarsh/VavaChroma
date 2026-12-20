package org.prism.projector.core;

/**
 * The top-level menu's rows in VAVA's order (GFSettings array_main_menu; MainFragment.onChildClick opens the screen at
 * the same position). Positions 0-6 equal VAVA's index; position 7, Toolbox, is Prism's own (after About, on every
 * build: user 2026-12-17). Plain Java so the order and the screen names are unit-tested.
 */
public final class TopMenu {
    private TopMenu() {}

    /** The screens' simple class names, all in org.prism.projector, one per row. */
    private static final String[] SCREENS = {"ImageActivity", "AudioActivity", "NetworkActivity",
        "BluetoothActivity", "PersonalizationActivity", "GeneralActivity", "AboutActivity", "ToolboxActivity"};

    public static final int COUNT = SCREENS.length;

    /** The screen row {@code i} opens; throws for a position outside the menu. */
    public static String screenName(int i) {
        if (i < 0 || i >= COUNT) throw new IndexOutOfBoundsException("top menu row " + i);
        return SCREENS[i];
    }

    /** Where the focus goes for Up (-1) or Down (+1) from {@code row}: VAVA's list keeps it at the ends. */
    public static int move(int row, int dir) {
        int n = row + dir;
        return n < 0 || n >= COUNT ? row : n;
    }
}
