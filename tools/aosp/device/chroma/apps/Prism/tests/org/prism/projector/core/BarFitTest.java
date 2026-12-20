package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class BarFitTest {
    // 1920 screen - 2 x 48 bar margins - 2 x 14 bar padding; tiles have 6 + 6 px margins
    private static final int AVAIL = 1796, MARGINS = 12, PAD_MAX = 64, PAD_MIN = 56;

    private static int total(BarFit f, int[] widths) {
        int max = 0, t = 0;
        for (int w : widths) max = Math.max(max, w);
        for (int w : widths) {
            int text = (int) Math.ceil((double) w * f.textSize / BarFit.TEXT);
            int maxText = (int) Math.ceil((double) max * f.textSize / BarFit.TEXT);
            t += (f.equal ? maxText : text) + 2 * f.pad + MARGINS;
        }
        return t;
    }

    @Test
    public void shortLabelsKeepFullPaddingEqualWidthsAndText() {
        int[] w = {170, 70, 120, 140};        // Built-in Speaker, SPDIF, HDMI ARC, Headphone
        BarFit f = BarFit.of(AVAIL, w, MARGINS, PAD_MAX, PAD_MIN);
        assertEquals(64, f.pad);
        assertTrue(f.equal);
        assertEquals(28, f.textSize);
    }

    @Test
    public void lessPaddingFirstWhenThatIsEnough() {
        int[] w = {320, 320, 320, 320};
        BarFit f = BarFit.of(AVAIL, w, MARGINS, PAD_MAX, PAD_MIN);
        assertEquals(58, f.pad);
        assertTrue(f.equal);
        assertEquals(28, f.textSize);
        assertTrue(total(f, w) <= AVAIL);
    }

    @Test
    public void projectionModeLabelsFitTheScreen() {
        int[] w = {340, 330, 345, 360};       // the four placements: 4 x 488 px before, wider than the screen
        BarFit f = BarFit.of(AVAIL, w, MARGINS, PAD_MAX, PAD_MIN);
        assertEquals(PAD_MIN, f.pad);
        assertFalse(f.equal);
        assertTrue(f.textSize < 28 && f.textSize >= BarFit.MIN_TEXT);
        assertTrue("total " + total(f, w), total(f, w) <= AVAIL);
    }

    @Test
    public void ownWidthsAloneWhenTheyFit() {
        int[] w = {500, 200, 200, 200};       // one long label: equal widths too wide, own widths fit at full size
        BarFit f = BarFit.of(AVAIL, w, MARGINS, PAD_MAX, PAD_MIN);
        assertFalse(f.equal);
        assertEquals(28, f.textSize);
        assertTrue(total(f, w) <= AVAIL);
    }

    @Test
    public void textNeverUnderTheMinimum() {
        int[] w = {900, 900, 900, 900};
        BarFit f = BarFit.of(AVAIL, w, MARGINS, PAD_MAX, PAD_MIN);
        assertEquals(BarFit.MIN_TEXT, f.textSize);
        assertEquals(PAD_MIN, f.pad);
    }

    @Test
    public void noLabels() {
        BarFit f = BarFit.of(AVAIL, new int[0], MARGINS, PAD_MAX, PAD_MIN);
        assertEquals(64, f.pad);
        assertEquals(28, f.textSize);
    }
}
