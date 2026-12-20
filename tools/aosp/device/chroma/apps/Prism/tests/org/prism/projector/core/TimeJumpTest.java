package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TimeJumpTest {
    @Test
    public void toMs() {
        assertEquals(3723000L, TimeJump.toMs(1, 2, 3));
    }

    @Test
    public void clampKeepsOneSecondBeforeTheEnd() {
        assertEquals(59000L, TimeJump.clamp(9000000L, 60000));
        assertEquals(0L, TimeJump.clamp(-5, 60000));
        assertEquals(1234L, TimeJump.clamp(1234, 60000));
        assertEquals(0L, TimeJump.clamp(5000, 500));
    }
}
