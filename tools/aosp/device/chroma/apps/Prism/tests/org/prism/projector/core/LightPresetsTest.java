package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LightPresetsTest {
    @Test
    public void commandFormat() {
        assertEquals("AT+SetCurrent=R:70,G:50,B:80,Y:100\n", LightPresets.command(0));
        assertEquals("AT+SetCurrent=R:340,G:320,B:350,Y:100\n", LightPresets.command(9));
    }

    @Test
    public void outOfRangeThrows() {
        for (int i : new int[] {-1, 10}) {
            try {
                LightPresets.command(i);
                org.junit.Assert.fail("expected IllegalArgumentException for " + i);
            } catch (IllegalArgumentException expected) {
            }
        }
    }

    @Test
    public void storedValueOutOfRange() {
        assertEquals(1, LightPresets.clampStored(0));
        assertEquals(10, LightPresets.clampStored(12));
        // a clamped stored value is shown, not sent
        assertFalse(LightPresets.storedNeedsSend(0));
        assertFalse(LightPresets.storedNeedsSend(12));
        assertTrue(LightPresets.storedNeedsSend(1));
        assertTrue(LightPresets.storedNeedsSend(10));
    }
}
