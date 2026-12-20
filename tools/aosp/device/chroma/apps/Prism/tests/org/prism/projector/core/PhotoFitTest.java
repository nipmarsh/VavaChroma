package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PhotoFitTest {
    @Test public void landscapeFitsScreen() {
        assertArrayEquals(new int[] {1620, 1080}, PhotoFit.decodeSize(6000, 4000, 0, 1920, 1080));
    }
    @Test public void smallNotUpscaled() {
        assertArrayEquals(new int[] {800, 600}, PhotoFit.decodeSize(800, 600, 0, 1920, 1080));
    }
    @Test public void rotation90SwapsSides() {
        assertArrayEquals(new int[] {1620, 1080}, PhotoFit.decodeSize(4000, 6000, 90, 1920, 1080));
    }
    @Test public void rotation270SwapsSides() {
        assertArrayEquals(new int[] {1620, 1080}, PhotoFit.decodeSize(4000, 6000, 270, 1920, 1080));
    }
    @Test public void rotation180KeepsSides() {
        assertArrayEquals(new int[] {1620, 1080}, PhotoFit.decodeSize(6000, 4000, 180, 1920, 1080));
    }
    @Test public void smallRotatedIsSwappedNotScaled() {
        assertArrayEquals(new int[] {600, 800}, PhotoFit.decodeSize(800, 600, 90, 1920, 1080));
    }
    @Test public void zeroOrNegativeGivesZero() {
        assertArrayEquals(new int[] {0, 0}, PhotoFit.decodeSize(0, 600, 0, 1920, 1080));
        assertArrayEquals(new int[] {0, 0}, PhotoFit.decodeSize(800, -1, 90, 1920, 1080));
        assertArrayEquals(new int[] {0, 0}, PhotoFit.decodeSize(800, 600, 0, 0, 1080));
        assertArrayEquals(new int[] {0, 0}, PhotoFit.decodeSize(800, 600, 0, 1920, -5));
    }
    @Test public void extremeRatioStaysAtLeastOnePixel() {
        int[] s = PhotoFit.decodeSize(100000, 10, 0, 1920, 1080);
        assertEquals(1920, s[0]);
        assertEquals(1, s[1]);
    }

    @Test public void panAtZoom1IsZero() {
        assertArrayEquals(new int[] {0, 0}, PhotoFit.pan(1, 0, 0, 1, -1, 1920, 1080));
        assertArrayEquals(new int[] {0, 0}, PhotoFit.pan(1, 500, -300, 1, 1, 1920, 1080));
        assertArrayEquals(new int[] {0, 0}, PhotoFit.pan(0, 5, 5, 1, 1, 1920, 1080));
    }
    @Test public void panStepsEighthOfView() {
        assertArrayEquals(new int[] {240, -135}, PhotoFit.pan(2, 0, 0, 1, -1, 1920, 1080));
    }
    @Test public void panClampsAtZoom2() {
        assertArrayEquals(new int[] {960, 540}, PhotoFit.pan(2, 900, 500, 1, 1, 1920, 1080));
        assertArrayEquals(new int[] {-960, -540}, PhotoFit.pan(2, -900, -500, -1, -1, 1920, 1080));
    }
    @Test public void panClampsAtZoom3() {
        assertArrayEquals(new int[] {1920, 1080}, PhotoFit.pan(3, 1900, 1000, 5, 5, 1920, 1080));
    }
    @Test public void panReclampsAnOldPositionWhenZoomDrops() {
        assertArrayEquals(new int[] {960, 0}, PhotoFit.pan(2, 1920, 0, 0, 0, 1920, 1080));
    }

    @Test public void rotateAdds90() {
        assertEquals(90, PhotoFit.rotate(0));
        assertEquals(180, PhotoFit.rotate(90));
        assertEquals(0, PhotoFit.rotate(270));
        assertEquals(90, PhotoFit.rotate(360));
        assertEquals(270, PhotoFit.rotate(180));
        assertEquals(0, PhotoFit.rotate(-90));
    }

    @Test public void letterboxedPhotoClampsToFittedSize() {
        int[] fit = PhotoFit.decodeSize(4000, 3000, 0, 1920, 1080);
        assertArrayEquals(new int[] {1440, 1080}, fit);
        assertArrayEquals(new int[] {720, 0}, PhotoFit.pan(2, 0, 0, 20, 0, fit[0], fit[1]));
        assertArrayEquals(new int[] {-720, 0}, PhotoFit.pan(2, 0, 0, -20, 0, fit[0], fit[1]));
    }

    @Test public void panStepIsRounded() {
        // 1001 / 8 = 125.125 -> 125; 1004 / 8 = 125.5 -> 126
        assertArrayEquals(new int[] {125, 0}, PhotoFit.pan(3, 0, 0, 1, 0, 1001, 1000));
        assertArrayEquals(new int[] {126, 0}, PhotoFit.pan(3, 0, 0, 1, 0, 1004, 1000));
    }
}
