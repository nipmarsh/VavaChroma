package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class GridNavTest {
    private static final int[] SIZES = {2, 4, 4, 0, 2};

    @Test public void rightWrapsToTheNextRow() {
        assertArrayEquals(new int[] {1, 0}, GridNav.move(SIZES, 0, 1, 'R'));
        assertArrayEquals(new int[] {4, 0}, GridNav.move(SIZES, 2, 3, 'R'));      // empty row skipped
        assertNull(GridNav.move(SIZES, 4, 1, 'R'));
    }

    @Test public void leftWrapsToThePreviousRow() {
        assertArrayEquals(new int[] {0, 1}, GridNav.move(SIZES, 1, 0, 'L'));
        assertArrayEquals(new int[] {2, 3}, GridNav.move(SIZES, 4, 0, 'L'));
        assertNull(GridNav.move(SIZES, 0, 0, 'L'));
    }

    @Test public void upAndDownKeepTheColumn() {
        assertArrayEquals(new int[] {1, 1}, GridNav.move(SIZES, 0, 1, 'D'));
        assertArrayEquals(new int[] {4, 1}, GridNav.move(SIZES, 2, 3, 'D'));
        assertArrayEquals(new int[] {0, 1}, GridNav.move(SIZES, 1, 3, 'U'));
        assertNull(GridNav.move(SIZES, 0, 0, 'U'));
        assertNull(GridNav.move(SIZES, 4, 0, 'D'));
    }
}
