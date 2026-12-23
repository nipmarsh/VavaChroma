package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The light dimmed to VAVA's level 5 during the cool-down, and the user's own light given back (user 2026-12-19). */
public class LightDimTest {
    private static String[] k(String model, String brightness, String customer) {
        return new String[] {model, brightness, customer};
    }

    @Test
    public void valuesAreTheUsersDecision() {
        assertEquals(1, LightDim.LEVEL);
        assertArrayEquals(new String[] {"light_model", "light_brightness", "light_brightness_customer"}, LightDim.KEYS);
        assertArrayEquals(new String[] {"2", "1", "1"}, LightDim.DIMMED);
        assertTrue(LightDim.KEY_SAVED.startsWith("prism_"));
    }

    @Test
    public void dimIsVavasSliderAtItsLowest() {
        LightPlan p = LightDim.dimPlan();
        assertTrue(p.slider);
        assertEquals(LightPresets.MODEL_CUSTOM, p.model);
        assertEquals(1, p.brightness);
        assertEquals("light_model=2,light_brightness=1,light_brightness_customer=1,CMD", p.sequence());
        assertTrue(LightPlan.valid(LightDim.DIM_MODEL, LightDim.LEVEL));
    }

    @Test
    public void levelIsWhatTheLightRuns() {
        assertEquals(10, LightDim.level(k("0", "10", "3")));      // Bright: 10 whatever the custom value
        assertEquals(9, LightDim.level(k("1", "9", "2")));        // Standard: 9
        assertEquals(7, LightDim.level(k("2", "7", "7")));        // Customized: the custom value
        assertEquals(9, LightDim.level(k(null, null, null)));     // VAVA's defaults: Standard
        assertEquals(9, LightDim.level(k("2", "x", null)));       // custom missing: 9
    }

    @Test
    public void dimOnlyAboveTheLowest() {
        assertTrue(LightDim.needed(k("0", "10", "3")));
        assertTrue(LightDim.needed(k("1", "9", "9")));
        assertTrue(LightDim.needed(k("2", "6", "6")));
        assertTrue(LightDim.needed(k("2", "2", "2")));
        assertFalse(LightDim.needed(k("2", "1", "1")));
        assertFalse(LightDim.needed(null));
    }

    @Test
    public void savedValuesRoundTripIncludingMissingKeys() {
        String[][] cases = {k("0", "10", "3"), k(null, null, null), k("2", "7", null), k("1", "", "9")};
        for (String[] c : cases) {
            String s = LightDim.encode(c);
            assertArrayEquals(c, LightDim.decode(s));
        }
        assertNull(LightDim.decode(null));
        assertNull(LightDim.decode(""));
        assertNull(LightDim.decode("0|10"));
        assertNull(LightDim.decode("junk"));
    }

    @Test
    public void restoreWhileStillDimmedSendsTheUsersModeAndPutsEveryKeyBack() {
        // Bright, custom 3: the mode tile for Bright, then every key as it was
        LightDim.Restore r = LightDim.plan(k("0", "10", "3"), LightDim.DIMMED.clone());
        assertTrue(r.send);
        assertEquals(0, r.model);
        assertArrayEquals(new boolean[] {true, true, true}, r.put);
        // Customized 7: the mode tile for Customized (after the custom value is back: row 6)
        r = LightDim.plan(k("2", "7", "7"), LightDim.DIMMED.clone());
        assertTrue(r.send);
        assertEquals(2, r.model);
        // missing keys stay missing (written back as null); a missing model is VAVA's Standard
        r = LightDim.plan(k(null, null, null), LightDim.DIMMED.clone());
        assertTrue(r.send);
        assertEquals(1, r.model);
        // a stored model above 2 is shown (and sent) as Customized, as VAVA's menu does
        assertEquals(2, LightDim.plan(k("3", "8", "8"), LightDim.DIMMED.clone()).model);
    }

    @Test
    public void restoreAfterTheKeysWereAlreadyPutBackSendsAgain() {
        // the command was refused before (heat lock): the keys are back, the light may still run dimmed
        String[] saved = k("1", "9", "6");
        LightDim.Restore r = LightDim.plan(saved, saved.clone());
        assertTrue(r.send);
        assertEquals(1, r.model);
    }

    @Test
    public void someoneElsesWriteWinsNoCommandOnlyOurKeysBack() {
        // VAVA's PoweronService at the next start: Standard (1, 9), the custom value still ours (1)
        LightDim.Restore r = LightDim.plan(k("0", "10", "3"), k("1", "9", "1"));
        assertFalse(r.send);
        assertArrayEquals(new boolean[] {false, false, true}, r.put);
        // the user moved VAVA's slider to 8 meanwhile: nothing of theirs is undone
        r = LightDim.plan(k("0", "10", "3"), k("2", "8", "8"));
        assertFalse(r.send);
        assertArrayEquals(new boolean[] {false, false, false}, r.put);
    }

    @Test
    public void malformedNowCountsAsSomeoneElses() {
        LightDim.Restore r = LightDim.plan(k("0", "10", "3"), null);
        assertFalse(r.send);
        assertArrayEquals(new boolean[] {false, false, false}, r.put);
    }
}
