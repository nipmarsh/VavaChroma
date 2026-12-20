package org.prism.projector.core;

/**
 * The Bluetooth menu's switch row, as VAVA's BlueToothFragment + BTSwitchPresent do it (UI thread, no Android).
 *
 * <p>VAVA: on open, {@code attach()} registers for {@code BluetoothAdapter.ACTION_STATE_CHANGED} and shows the switch
 * on when {@code isEnabled()} (state ON) and off otherwise; nothing is written on open or Back. OK on the row flips
 * the SwitchView (a 200 ms animation); when the animation ends, on calls {@code BluetoothAdapter.enable()} and shows
 * the turning-on look, off calls {@code disable()} and shows the turning-off look. Every state broadcast then sets the
 * look: OFF (10) {@link #VIEW_OFF}, TURNING_ON (11) {@link #VIEW_TURNING_ON}, ON (12) {@link #VIEW_ON}, TURNING_OFF
 * (13) {@link #VIEW_TURNING_OFF}. VAVA's {@code refresh(state)}:
 * <ul>
 * <li>ON: switch on, the two other rows selectable;</li>
 * <li>OFF: switch off, the two other rows shown but not selectable;</li>
 * <li>TURNING_ON: the spinner in place of the switch, the two rows not selectable;</li>
 * <li>TURNING_OFF: the spinner, the two rows still selectable.</li>
 * </ul>
 * {@link #undo()} puts the adapter back to on/off as read on open (only the test hook and code use it; Back does not).
 */
public final class BluetoothSwitchSession {
    /** android.bluetooth.BluetoothAdapter states, spelled out so this class needs no Android. */
    public static final int STATE_OFF = 10, STATE_TURNING_ON = 11, STATE_ON = 12, STATE_TURNING_OFF = 13;
    /** VAVA's refresh() codes. */
    public static final int VIEW_ON = 0, VIEW_OFF = 1, VIEW_TURNING_ON = 2, VIEW_TURNING_OFF = 3;
    /** SwitchView's open/close animation (AnimatorSet.setDuration(200)); the call is made when it ends. */
    public static final long SWITCH_ANIM_MS = 200;

    /** Where the writes and log lines go. */
    public interface Out {
        void enable();

        void disable();

        void log(String line);
    }

    private final Out out;
    private final boolean onAtOpen;
    private int view;
    private boolean checked;

    /** Reads {@code adapterState} (clamped: anything unknown counts as OFF, as VAVA's isEnabled() is then false). */
    public BluetoothSwitchSession(int adapterState, Out out) {
        this.out = out;
        int s = clampState(adapterState);
        onAtOpen = s == STATE_ON;
        view = onAtOpen ? VIEW_ON : VIEW_OFF;         // attach(): isEnabled() ? onEnable() : onDisable()
        checked = onAtOpen;
        out.log("bluetooth open: state=" + s + " on=" + onAtOpen + " (nothing written on open)");
    }

    public static int clampState(int s) {
        return s >= STATE_OFF && s <= STATE_TURNING_OFF ? s : STATE_OFF;
    }

    /** VAVA's receiver: the look for an adapter state; -1 for a state VAVA ignores. */
    public static int viewFor(int state) {
        switch (state) {
            case STATE_OFF: return VIEW_OFF;
            case STATE_TURNING_ON: return VIEW_TURNING_ON;
            case STATE_ON: return VIEW_ON;
            case STATE_TURNING_OFF: return VIEW_TURNING_OFF;
            default: return -1;
        }
    }

    /** ACTION_STATE_CHANGED arrived. Returns true when the look changed. */
    public boolean onState(int state) {
        int v = viewFor(state);
        if (v < 0) return false;
        boolean changed = v != view;
        view = v;
        if (v == VIEW_ON) checked = true;
        else if (v == VIEW_OFF) checked = false;
        return changed;
    }

    public int view() {
        return view;
    }

    /** The SwitchView's position (meaningful while the switch, not the spinner, shows). */
    public boolean checked() {
        return checked;
    }

    public boolean showsSpinner() {
        return view == VIEW_TURNING_ON || view == VIEW_TURNING_OFF;
    }

    /** Rows 1 (Connection Mode) and 2 (Device Management) can be chosen. */
    public boolean rowsSelectable() {
        return view == VIEW_ON || view == VIEW_TURNING_OFF;
    }

    public boolean onAtOpen() {
        return onAtOpen;
    }

    /** OK on the switch row: SwitchView.setCheckState() flips the position; call {@link #commit} when the 200 ms
     *  animation ends. Returns the new position. */
    public boolean toggle() {
        checked = !checked;
        return checked;
    }

    /** The switch animation ended (VAVA onOpened/onClosed): BTSwitchPresent.open() or close(). */
    public void commit(boolean open) {
        if (open) {
            out.log("bluetooth switch: enable()");
            out.enable();
            view = VIEW_TURNING_ON;
        } else {
            out.log("bluetooth switch: disable()");
            out.disable();
            view = VIEW_TURNING_OFF;
        }
    }

    /** Back to on/off as read on open; writes only when different. Returns true when it wrote. */
    public boolean undo() {
        boolean onNow = view == VIEW_ON || view == VIEW_TURNING_ON;
        if (onNow == onAtOpen) {
            out.log("bluetooth undo: already " + (onAtOpen ? "on" : "off") + ", nothing written");
            return false;
        }
        checked = onAtOpen;
        commit(onAtOpen);
        return true;
    }
}
