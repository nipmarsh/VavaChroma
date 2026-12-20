package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeneralLanguageSessionTest {
    private static final String G = GeneralStore.GLOBAL, K = GeneralLanguageSession.KEY;
    private static final String[] TAGS = {"en-US", "zh-TW", "de-DE", "fr-FR", "it-IT", "ar-EG", "es-ES", "ja-JP", "pt-PT"};

    @Test
    public void notSetChecksNothingAndWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralLanguageSession l = new GeneralLanguageSession(s, TAGS);
        assertEquals(-1, l.open("en-US"));
        assertEquals("", l.current());
        assertTrue(s.writes.isEmpty());
    }

    @Test
    public void checksStoredTag() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "ja-JP");
        assertEquals(7, new GeneralLanguageSession(s, TAGS).open("ja-JP"));
    }

    @Test
    public void chooseStoresTag() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralLanguageSession l = new GeneralLanguageSession(s, TAGS);
        l.open("en-US");
        assertTrue(l.choose(2));
        assertEquals("de-DE", s.value(G, K));
        assertEquals(2, l.checked());
        assertFalse(l.choose(9));
        assertEquals(1, s.writes.size());
    }

    @Test
    public void undoRestoresSettingAndReturnsOpenLocale() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "fr-FR");
        GeneralLanguageSession l = new GeneralLanguageSession(s, TAGS);
        l.open("fr-FR");
        l.choose(0);
        assertEquals("fr-FR", l.undo());
        assertEquals("fr-FR", s.value(G, K));
        GeneralFakeStore s2 = new GeneralFakeStore();
        GeneralLanguageSession l2 = new GeneralLanguageSession(s2, TAGS);
        l2.open("en-US");
        l2.choose(1);
        assertEquals("en-US", l2.undo());
        assertNull(s2.value(G, K));
    }

    @Test
    public void undoBeforeOpenOrFailedGivesNull() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralLanguageSession l = new GeneralLanguageSession(s, TAGS);
        assertNull(l.undo());
        l.open("en-US");
        s.fail = true;
        assertNull(l.undo());
    }

    @Test
    public void isTag() {
        assertTrue(GeneralLanguageSession.isTag(TAGS, "pt-PT"));
        assertFalse(GeneralLanguageSession.isTag(TAGS, "pt-BR"));
    }
}
