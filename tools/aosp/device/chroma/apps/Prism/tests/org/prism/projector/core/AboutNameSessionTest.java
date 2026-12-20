package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class AboutNameSessionTest {
    @Test
    public void emptyFieldWritesNothing() {
        assertNull(AboutNameSession.valueFor(""));
        assertNull(AboutNameSession.valueFor(null));
        assertNull(AboutNameSession.valueFor("   "));
        assertNull(AboutNameSession.valueFor("\n\t"));
    }

    @Test
    public void nameIsStoredAsTyped() {
        assertEquals("Salon VAVA", AboutNameSession.valueFor("Salon VAVA"));
        assertEquals(" x ", AboutNameSession.valueFor(" x "));
    }

    @Test
    public void controlCharactersAreDropped() {
        assertEquals("ab", AboutNameSession.valueFor("a\nb"));
        assertEquals("ab", AboutNameSession.clamp("a\u0000b\r"));
    }

    @Test
    public void longNameIsCutAtTheByteLimit() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            b.append('a');
        }
        assertEquals(AboutNameSession.MAX_BYTES, AboutNameSession.clamp(b.toString()).length());
        // multi-byte characters are never split
        StringBuilder e = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            e.append('é');     // 2 bytes
        }
        String cut = AboutNameSession.clamp(e.toString());
        assertEquals(124, cut.length());
        assertTrue(cut.getBytes(StandardCharsets.UTF_8).length <= AboutNameSession.MAX_BYTES);
        // a character outside the BMP (4 bytes) that does not fit is left out whole
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 247; i++) {
            s.append('a');
        }
        s.append("😀");
        assertEquals(247, AboutNameSession.clamp(s.toString()).length());
    }

    @Test
    public void undoGoesBackToTheOpeningValue() {
        AboutNameSession s = new AboutNameSession();
        assertFalse(s.hasUndo());
        s.open("VAVA 4K");
        assertTrue(s.hasUndo());
        assertEquals("VAVA 4K", s.undoValue());
    }

    @Test
    public void undoOfAnUnsetNameClearsIt() {
        AboutNameSession s = new AboutNameSession();
        s.open(null);
        assertTrue(s.hasUndo());
        assertNull(s.undoValue());
        AboutNameSession t = new AboutNameSession();
        t.open("");
        assertNull(t.undoValue());
    }
}
