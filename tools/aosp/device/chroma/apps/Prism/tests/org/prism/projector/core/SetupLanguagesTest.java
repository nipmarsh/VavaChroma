package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupLanguagesTest {
    private static final List<String> ALL = Arrays.asList("pt-PT", "ja-JP", "es-ES", "ar-EG", "it-IT", "fr-FR", "de-DE", "zh-CN", "zh-TW", "en-US", "ko-KR");

    @Test public void tilesInFixedOrder() {
        assertEquals(Arrays.asList(SetupLanguages.TAGS), SetupLanguages.tiles(ALL));
    }

    @Test public void missingTagIsLeftOut() {
        List<String> a = new ArrayList<>(ALL);
        a.remove("zh-CN");
        List<String> t = SetupLanguages.tiles(a);
        assertEquals(9, t.size());
        assertFalse(t.contains("zh-CN"));
        assertEquals("zh-TW", t.get(1));
        assertEquals("de-DE", t.get(2));
    }

    @Test public void focusOnCurrentLocale() {
        List<String> t = SetupLanguages.tiles(ALL);
        assertEquals(0, SetupLanguages.currentIndex(t, "en-US"));
        assertEquals(4, SetupLanguages.currentIndex(t, "fr-FR"));
        assertEquals(4, SetupLanguages.currentIndex(t, "fr-CA"));
        assertEquals(1, SetupLanguages.currentIndex(t, "zh-Hant-TW"));
        assertEquals(2, SetupLanguages.currentIndex(t, "zh-Hans-CN"));
        assertEquals(2, SetupLanguages.currentIndex(t, "zh"));
        assertEquals(0, SetupLanguages.currentIndex(t, "ko-KR"));
        assertEquals(0, SetupLanguages.currentIndex(t, null));
    }

    @Test public void okOnCurrentMovesOn() {
        assertFalse(SetupLanguages.changesLanguage(3, 3));
        assertTrue(SetupLanguages.changesLanguage(4, 3));
    }

    @Test public void gridKeysWrapRows() {
        assertEquals(5, SetupLanguages.move(4, 10, 5, 'R'));
        assertEquals(4, SetupLanguages.move(5, 10, 5, 'L'));
        assertEquals(-1, SetupLanguages.move(0, 10, 5, 'L'));
        assertEquals(-1, SetupLanguages.move(9, 10, 5, 'R'));
        assertEquals(5, SetupLanguages.move(0, 10, 5, 'D'));
        assertEquals(-1, SetupLanguages.move(2, 4, 5, 'D'));
        assertEquals(-1, SetupLanguages.move(2, 10, 5, 'U'));
    }
}
