package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SurroundSessionTest {
    /** The keys switched on for an effect, and every key switched off comes before them. */
    private static String on(int effect) {
        StringBuilder b = new StringBuilder();
        for (String k : SurroundSession.tvKeys(effect)) {
            if (SurroundSession.tvValue(k, effect) == 1) b.append(k.substring("g_audio__".length())).append(' ');
            else assertEquals("off after on", 0, b.length());
        }
        return b.toString().trim();
    }

    @Test
    public void oneEffectAtATime() {
        assertEquals("", on(SurroundSession.NONE));
        assertEquals("dolby_audio_processing dolby_surround_virtualizer", on(SurroundSession.DOLBY));
        assertEquals("aud_surround", on(SurroundSession.MSTAR));
        assertEquals(4, SurroundSession.tvKeys(SurroundSession.DOLBY).length);
        for (int e : SurroundSession.values()) assertEquals(0, SurroundSession.tvValue(ImageValues.DTS_VIRTUAL_X, e));
    }

    @Test
    public void mstarIsTheDefault() {
        assertEquals(SurroundSession.MSTAR, SurroundSession.DEFAULT);
        assertEquals(SurroundSession.MSTAR, SurroundSession.effect(9));
        assertEquals(SurroundSession.MSTAR, SurroundSession.effect(AudioValueSession.UNREAD));
        assertEquals(SurroundSession.NONE, SurroundSession.effect(0));
        assertTrue(new SurroundSession().isValid(0));
        assertFalse(new SurroundSession().isValid(3));
    }
}
