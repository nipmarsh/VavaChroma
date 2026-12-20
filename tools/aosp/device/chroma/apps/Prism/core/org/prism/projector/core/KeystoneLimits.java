package org.prism.projector.core;

/**
 * Limits of the keystone (trapezoid) correction, per coordinate.
 *
 * A coordinate is the index of a value in the TrapezoidSetting parcel after CoordinatesIndex:
 * 0 TopLeftX, 1 TopLeftY, 2 TopMiddleX, 3 TopMiddleY, 4 TopRightX, 5 TopRightY, 6 LeftMiddleX, 7 LeftMiddleY,
 * 8 MiddleX, 9 MiddleY, 10 RightMiddleX, 11 RightMiddleY, 12 BottomLeftX, 13 BottomLeftY, 14 BottomMiddleX,
 * 15 BottomMiddleY, 16 BottomRightX, 17 BottomRightY.
 *
 * The values are the ones the projector's own settings app enforces; tools/tests/test_smc_interface.py proves it.
 */
public final class KeystoneLimits {
    private KeystoneLimits() {}

    public static final int MIN_X = -0x190;
    public static final int MAX_X = 0x190;
    public static final int MIN_Y = -0x12c;
    public static final int MAX_Y = 0x12c;
    /** Two neighbouring Y values may be at most this far apart. */
    public static final int MAX_SPAN = 0x14a;

    public static final int COORDINATES = 18;

    private static final int[] LOW = {
        0, 0,        // top left: X 0..MAX_X, Y 0..MAX_Y
        MIN_X, 0,    // top middle
        MIN_X, 0,    // top right: X MIN_X..0
        0, MIN_Y,    // left middle
        0, 0,        // middle: never moved
        MIN_X, MIN_Y, // right middle
        0, MIN_Y,    // bottom left: Y MIN_Y..0
        MIN_X, MIN_Y, // bottom middle
        MIN_X, MIN_Y, // bottom right
    };
    private static final int[] HIGH = {
        MAX_X, MAX_Y,
        MAX_X, MAX_Y,
        0, MAX_Y,
        MAX_X, MAX_Y,
        0, 0,
        0, MAX_Y,
        MAX_X, 0,
        MAX_X, 0,
        0, 0,
    };

    /** {upper, lower} coordinates (both Y) whose difference upper - lower may not exceed MAX_SPAN. */
    public static final int[][] SPAN_PAIRS = {{1, 7}, {7, 13}, {5, 11}, {11, 17}};

    /** Value forced into the range of the coordinate. */
    public static int clamp(int coordinate, int value) {
        if (coordinate < 0 || coordinate >= COORDINATES) {
            throw new IllegalArgumentException("keystone coordinate " + coordinate + " is outside 0..17");
        }
        return Math.max(LOW[coordinate], Math.min(HIGH[coordinate], value));
    }

    /** True when the two Y values of a SPAN_PAIRS pair are close enough. */
    public static boolean spanOk(int upperY, int lowerY) {
        return upperY - lowerY <= MAX_SPAN;
    }

    /** The values of the original's reset: every coordinate back to 0. */
    public static int[] reset() {
        return new int[COORDINATES];
    }
}
