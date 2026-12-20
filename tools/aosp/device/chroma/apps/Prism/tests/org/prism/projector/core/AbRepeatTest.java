package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AbRepeatTest {
    @Test
    public void fullCycle() {
        AbRepeat r = new AbRepeat();
        assertEquals(AbRepeat.State.A_SET, r.press(10000, 60000));
        assertEquals(AbRepeat.State.A_SET, r.press(10500, 60000));
        assertEquals(AbRepeat.State.ON, r.press(11500, 60000));
        assertEquals(10000, r.seekTarget(11500));
        assertEquals(10000, r.seekTarget(12000));
        assertEquals(-1, r.seekTarget(11000));
        assertEquals(AbRepeat.State.OFF, r.press(5000, 60000));
        assertEquals(-1, r.seekTarget(99999));
    }

    @Test
    public void unknownDurationRefused() {
        AbRepeat r = new AbRepeat();
        assertEquals(AbRepeat.State.OFF, r.press(0, 0));
    }
}
