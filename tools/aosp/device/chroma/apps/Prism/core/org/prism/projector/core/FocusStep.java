package org.prism.projector.core;

/** The motor focus step one key press sends: {motorMode, direction, circleNumber}. */
public final class FocusStep {
    private FocusStep() {}

    /** android.view.KeyEvent.KEYCODE_DPAD_LEFT / _RIGHT, spelled out so this class needs no Android. */
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;

    /** Left or right key: the focus step, a new array each call. Any other key: null. */
    public static int[] forKey(int keyCode) {
        switch (keyCode) {
            case KEYCODE_DPAD_LEFT:
                return new int[] {1, 1, 1};
            case KEYCODE_DPAD_RIGHT:
                return new int[] {1, 2, 1};
            default:
                return null;
        }
    }
}
