package org.prism.projector.core;

/**
 * The dial of the power menu's Timed Shutdown tile (VAVA PowerMenu {@code ShutdownTimerView} + {@code MainActivity}),
 * plain Java. Row 0 = Close, then 15, 30, 60, 90, 120 minutes ({@link GeneralTimerSession#TIMEOUT_MS}).
 *
 * <p>What VAVA's smali does (MainActivity.onKeyDown / onFocusChange / onClick, ShutdownTimerView.onKeyEvent):
 * <ul>
 * <li>Focus on the tile with no timer set: the arrows are shown at once ({@link #focus}); with a timer set they stay
 *     hidden and the focus jumps to Cancel Timing. Focus lost: arrows hidden.</li>
 * <li>Up (19) / Down (20) step the row whenever the tile is focused ("selected"), with the arrows shown or not,
 *     and before any OK: Up goes back one row (0 wraps to 5 = 120), Down goes forward (5 wraps to 0).</li>
 * <li>OK with the arrows shown: the row is stored and the timer started ({@link #SET}); row 0 only closes the timer
 *     ({@link #CLOSE_TIMER}) and hides the arrows. OK with the arrows hidden shows them ({@link #ENTER}).</li>
 * <li>Back: with Cancel Timing focused the menu closes; otherwise with a timer set the focus goes to Cancel Timing;
 *     otherwise the menu closes. Back does not change the selection.</li>
 * </ul>
 */
public final class PowerDial {
    public static final int KEY_UP = 19, KEY_DOWN = 20;
    /** {@link #ok()} results. */
    public static final int ENTER = 0, SET = 1, CLOSE_TIMER = 2;
    /** {@link #back(boolean, boolean)} results. */
    public static final int FINISH = 0, FOCUS_CANCEL = 1;

    private static final int ROWS = GeneralTimerSession.TIMEOUT_MS.length;

    private int position;
    private boolean selecting;   // the arrows are shown
    private boolean focused;     // the tile has focus (VAVA: the view is "selected")

    /** A stored row outside 0..5 (VAVA never writes one) starts the dial on Close. */
    public PowerDial(int storedPosition) {
        position = GeneralTimerSession.valid(storedPosition) ? storedPosition : 0;
    }

    public int position() {
        return position;
    }

    /** The arrows are shown. */
    public boolean selecting() {
        return selecting;
    }

    public boolean focused() {
        return focused;
    }

    /**
     * The Timed Shutdown tile gained or lost focus. Gained with no timer set: arrows shown. Gained with a timer set:
     * arrows hidden, and the tile is not selected (the caller moves the focus to Cancel Timing). Lost: arrows hidden.
     */
    public void focus(boolean gained, boolean timerSet) {
        focused = gained && !timerSet;
        selecting = focused;
    }

    /** Up (19) / Down (20) step the row while the tile is focused; other keys, and any key when not focused, do nothing. */
    public void key(int keyCode) {
        if (!focused) return;
        if (keyCode == KEY_UP) position = (position + ROWS - 1) % ROWS;
        else if (keyCode == KEY_DOWN) position = (position + 1) % ROWS;
    }

    public int ok() {
        if (!selecting) {
            selecting = true;
            return ENTER;
        }
        selecting = false;
        return position == 0 ? CLOSE_TIMER : SET;
    }

    public int back(boolean cancelFocused, boolean timerSet) {
        if (cancelFocused) return FINISH;
        return timerSet ? FOCUS_CANCEL : FINISH;
    }
}
