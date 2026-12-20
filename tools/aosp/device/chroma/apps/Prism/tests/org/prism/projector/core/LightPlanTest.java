package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class LightPlanTest {
    private static String cmd(LightPlan p) {
        return LightPresets.command(p.index());
    }

    @Test
    public void modeBrightWritesModelThenCommandRow9ThenBrightness10() {
        LightPlan p = LightPlan.forMode(0, 3);
        assertEquals("light_model=0,CMD,light_brightness=10", p.sequence());
        assertEquals(9, p.index());
        assertEquals(10, p.brightness);
        assertFalse(p.slider);
        assertEquals("AT+SetCurrent=R:340,G:320,B:350,Y:100\n", cmd(p));
    }

    @Test
    public void modeStandardWritesModelThenCommandRow8ThenBrightness9() {
        LightPlan p = LightPlan.forMode(1, 3);
        assertEquals("light_model=1,CMD,light_brightness=9", p.sequence());
        assertEquals(8, p.index());
        assertEquals(9, p.brightness);
    }

    @Test
    public void modeCustomUsesStoredCustomer() {
        LightPlan p = LightPlan.forMode(2, 3);
        assertEquals("light_model=2,CMD", p.sequence());
        assertEquals(2, p.index());
        assertEquals(3, p.brightness);
        assertEquals("AT+SetCurrent=R:" + LightPresets.ROWS[2][0] + ",G:" + LightPresets.ROWS[2][1] + ",B:"
                + LightPresets.ROWS[2][2] + ",Y:100\n", cmd(p));
    }

    @Test
    public void modeCustomClampsAndStoresBadCustomer() {
        assertEquals("light_model=2,light_brightness_customer=10,CMD", LightPlan.forMode(2, 14).sequence());
        assertEquals(9, LightPlan.forMode(2, 14).index());
        assertEquals("light_model=2,light_brightness_customer=1,CMD", LightPlan.forMode(2, 0).sequence());
        assertEquals(0, LightPlan.forMode(2, -5).index());
    }

    @Test
    public void missingCustomerDefaultsTo9() {
        assertEquals(9, LightPlan.DEFAULT_BRIGHTNESS);
        assertEquals(8, LightPlan.forMode(2, LightPlan.DEFAULT_BRIGHTNESS).index());
    }

    @Test
    public void sliderWritesThreeKeysThenCommand() {
        for (int b = 1; b <= 10; b++) {
            LightPlan p = LightPlan.forSlider(b);
            assertEquals("light_model=2,light_brightness=" + b + ",light_brightness_customer=" + b + ",CMD", p.sequence());
            assertEquals(b - 1, p.index());
            assertTrue(p.slider);
            assertEquals("slider:" + b, p.request());
        }
    }

    @Test
    public void ofRoutesAndRejects() {
        assertEquals("mode:0", LightPlan.of(0, LightPlan.STORED, 9).request());
        assertEquals("slider:4", LightPlan.of(2, 4, 9).request());
        int[][] bad = {{0, 5}, {1, 5}, {2, 0}, {2, 11}, {3, LightPlan.STORED}, {-1, LightPlan.STORED}, {2, -2}};
        for (int[] b : bad) {
            assertFalse(LightPlan.valid(b[0], b[1]));
            try {
                LightPlan.of(b[0], b[1], 9);
                fail("accepted " + b[0] + "," + b[1]);
            } catch (IllegalArgumentException expected) {
            }
        }
        for (int b : new int[] {0, 11}) {
            try {
                LightPlan.forSlider(b);
                fail("slider accepted " + b);
            } catch (IllegalArgumentException expected) {
            }
        }
    }

    @Test
    public void shownValuesAsVava() {
        assertEquals(1, LightPlan.shownModel(LightPlan.DEFAULT_MODEL));
        assertEquals(2, LightPlan.shownModel(7));
        assertEquals(0, LightPlan.shownModel(-3));
        assertEquals(10, LightPlan.shownBrightness(0, 4, 4));
        assertEquals(9, LightPlan.shownBrightness(1, 4, 4));
        assertEquals(3, LightPlan.shownBrightness(2, 9, 3));
        assertEquals(3, LightPlan.shownBrightness(5, 9, 3));   // model > 2 shows as customised
        assertEquals(10, LightPlan.shownBrightness(2, 9, 40));
        assertEquals(1, LightPlan.shownBrightness(2, 9, -1));
    }
}
