package org.prism.projector.core;

/**
 * The Bluetooth Connection Mode screen, as VAVA's ModeFragment does it (UI thread, no Android).
 *
 * <p>VAVA's rows come from array_bluetooth_connection_mode_option with its third entry ("PC") removed:
 * row 0 "Cell phone", row 1 "Speaker/earphone". The checked row is {@code getTvMode() == 1 ? 0 : 1} (MediaTek's
 * hidden {@code BluetoothAdapter.getTvMode()}: 0 = the projector is an A2DP source that plays to a speaker, 1 = it is
 * a sink that a phone plays to). OK on row {@code r} calls {@code setTvMode(r == 0 ? 1 : 0)} (skipped when there is
 * no adapter), then reads the mode again and checks the row that matches what the adapter now reports. Nothing is
 * written on open or Back. {@link #undo()} sets the mode read on open again (only the test hook and code use it).
 *
 * <p>On our Android 13 build the framework's getTvMode() always answers 0 and setTvMode(m) does nothing (it returns
 * {@code m == 0}): "Cell phone" is accepted by the call but the re-read keeps "Speaker/earphone" checked, exactly
 * what VAVA's code would show on that framework.
 */
public final class BluetoothModeSession {
    public static final int TV_MODE_SOURCE = 0, TV_MODE_SINK = 1;
    public static final int ROW_PHONE = 0, ROW_STEREO = 1, ROWS = 2;

    /** The adapter calls (null adapter: {@link #hasAdapter()} false). */
    public interface Out {
        boolean hasAdapter();

        /** Returns the call's answer; never throws. */
        boolean setTvMode(int mode);

        int getTvMode();

        void log(String line);
    }

    private final Out out;
    private final int modeAtOpen;
    private int mode;

    public BluetoothModeSession(Out out) {
        this.out = out;
        modeAtOpen = read();
        mode = modeAtOpen;
        out.log("bluetooth mode open: tvMode=" + modeAtOpen + " checked row=" + rowForMode(modeAtOpen)
                + " (nothing written on open)");
    }

    /** Any value but 1 counts as 0, as VAVA's {@code == 1} test does. */
    public static int clampMode(int m) {
        return m == TV_MODE_SINK ? TV_MODE_SINK : TV_MODE_SOURCE;
    }

    public static int rowForMode(int m) {
        return clampMode(m) == TV_MODE_SINK ? ROW_PHONE : ROW_STEREO;
    }

    public static int modeForRow(int row) {
        return row == ROW_PHONE ? TV_MODE_SINK : TV_MODE_SOURCE;
    }

    private int read() {
        return out.hasAdapter() ? clampMode(out.getTvMode()) : TV_MODE_SOURCE;
    }

    public int checkedRow() {
        return rowForMode(mode);
    }

    public int mode() {
        return mode;
    }

    public int modeAtOpen() {
        return modeAtOpen;
    }

    /** OK on {@code row} (clamped to the two rows). Returns the checked row after the re-read. */
    public int click(int row) {
        int r = row <= ROW_PHONE ? ROW_PHONE : ROW_STEREO;
        set(modeForRow(r));
        return checkedRow();
    }

    private void set(int m) {
        if (!out.hasAdapter()) {
            out.log("bluetooth mode: no adapter, setTvMode(" + m + ") skipped");
        } else {
            boolean ok = out.setTvMode(m);
            out.log("bluetooth mode: setTvMode(" + m + ") = " + ok);
        }
        mode = read();
        out.log("bluetooth mode: re-read tvMode=" + mode + " checked row=" + checkedRow());
    }

    /** Sets the mode read on open again when it differs. Returns true when it wrote. */
    public boolean undo() {
        mode = read();
        if (mode == modeAtOpen) {
            out.log("bluetooth mode undo: already tvMode=" + modeAtOpen + ", nothing written");
            return false;
        }
        set(modeAtOpen);
        return true;
    }
}
