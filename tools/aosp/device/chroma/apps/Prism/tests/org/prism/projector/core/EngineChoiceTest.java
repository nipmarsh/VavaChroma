package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class EngineChoiceTest {
    @Test
    public void media3IsFirst() {
        assertEquals(EngineChoice.Engine.MEDIA3, EngineChoice.first());
    }

    @Test
    public void fallsBackOnlyForFormatAndDecoderErrors() {
        for (int code : new int[] {3001, 3003, 4001, 4003, 4004, 4005}) {
            assertEquals(EngineChoice.Engine.PLATFORM, EngineChoice.fallback(EngineChoice.Engine.MEDIA3, code));
        }
        assertNull(EngineChoice.fallback(EngineChoice.Engine.MEDIA3, 2001));
        assertNull(EngineChoice.fallback(EngineChoice.Engine.MEDIA3, 1000));
    }

    @Test
    public void platformNeverFallsBack() {
        assertNull(EngineChoice.fallback(EngineChoice.Engine.PLATFORM, 3003));
    }
}
