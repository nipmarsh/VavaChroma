package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class PersonalizationScreensaverSessionTest {
    private static final class Fake implements PersonalizationScreensaverSession.Store {
        String value;
        List<String> files;
        final List<String> writes = new ArrayList<>();

        Fake(String value, String... files) {
            this.value = value;
            this.files = Arrays.asList(files);
        }

        @Override
        public String read() {
            return value;
        }

        @Override
        public boolean write(String v) {
            writes.add(v);
            value = v;
            return true;
        }

        @Override
        public List<String> fileNames() {
            return files;
        }
    }

    @Test
    public void openListsDefaultFirstAndWritesNothing() {
        Fake f = new Fake(null, "a.png", "b.jpg");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertEquals(3, s.count());
        assertNull(s.fileAt(0));
        assertEquals("a.png", s.fileAt(1));
        assertEquals("b.jpg", s.fileAt(2));
        assertEquals(0, s.checked());
        assertTrue(f.writes.isEmpty());
    }

    @Test
    public void checkStartsOnTheFileWhoseNameWithoutExtensionIsStored() {
        Fake f = new Fake("b", "a.png", "b.jpg", "c.tar.gz");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertEquals(2, s.checked());
        f.value = "c.tar";                  // only the last extension is cut
        s.open();
        assertEquals(3, s.checked());
        f.value = PersonalizationScreensaverSession.DEFAULT_VALUE;
        s.open();
        assertEquals(0, s.checked());
        f.value = "";
        s.open();
        assertEquals(0, s.checked());
    }

    @Test
    public void lastMatchWins() {
        Fake f = new Fake("x", "x.png", "x.jpg");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertEquals(2, s.checked());
    }

    @Test
    public void chooseWritesTheValueEveryTimeAndClamps() {
        Fake f = new Fake(null, "a.png", "b");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertTrue(s.choose(1));
        assertEquals("a", f.value);
        assertEquals(1, s.checked());
        assertTrue(s.choose(2));
        assertEquals("b", f.value);          // no extension: the whole name (VAVA would crash)
        assertTrue(s.choose(0));
        assertEquals("null,null,null", f.value);
        assertTrue(s.choose(0));             // same again: written again
        assertTrue(s.choose(99));            // clamped to the last picture
        assertEquals("b", f.value);
        assertTrue(s.choose(-4));
        assertEquals("null,null,null", f.value);
        assertEquals(Arrays.asList("a", "b", "null,null,null", "null,null,null", "b", "null,null,null"), f.writes);
    }

    @Test
    public void undoGoesBackToTheValueReadOnOpen() {
        Fake f = new Fake("a", "a.png", "b.png");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertTrue(s.undo(false));
        assertTrue(f.writes.isEmpty());
        s.choose(2);
        assertTrue(s.undo(false));
        assertEquals("a", f.value);
        assertEquals(1, s.checked());
    }

    @Test
    public void undoRestoresAnUnsetKeyAsUnset() {
        Fake f = new Fake(null, "a.png");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        s.choose(1);
        assertEquals("a", f.value);
        assertTrue(s.undo(false));
        assertNull(f.value);
    }

    @Test
    public void emptyFolderLeavesOnlyTheDefault() {
        Fake f = new Fake("zzz");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        assertEquals(1, s.count());
        assertEquals(0, s.checked());
        assertFalse(s.choose(0) && f.writes.isEmpty());
    }

    @Test
    public void unopenedSessionWritesNothing() {
        Fake f = new Fake("a", "a.png");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        assertFalse(s.choose(1));
        assertTrue(f.writes.isEmpty());
    }

    @Test
    public void refreshMovesTheCheckOnly() {
        Fake f = new Fake(null, "a.png", "b.png");
        PersonalizationScreensaverSession s = new PersonalizationScreensaverSession(f);
        s.open();
        f.value = "b";
        assertEquals(2, s.refresh());
        assertNull(s.openRaw());
        assertEquals(3, s.count());
    }
}
