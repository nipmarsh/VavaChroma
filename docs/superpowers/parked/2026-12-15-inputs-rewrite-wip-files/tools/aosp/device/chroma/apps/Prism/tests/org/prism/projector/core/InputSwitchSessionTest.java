package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;
import org.prism.projector.core.InputSwitchSession.Decision;

public class InputSwitchSessionTest {
    private static final String G = GeneralStore.GLOBAL;
    private static final String LAST = InputSwitchSession.LAST;

    private static InputSwitchSession open(GeneralFakeStore s) {
        InputSwitchSession x = new InputSwitchSession(s);
        x.open();
        return x;
    }

    @Test public void missingExtraShowsBar() {
        GeneralFakeStore s = new GeneralFakeStore();
        InputSwitchSession x = open(s);
        assertEquals(Decision.SHOW_BAR, x.fromIntent(-1));
        assertEquals(Decision.SHOW_BAR, open(s).fromExtra(null));
        assertTrue(s.writes.isEmpty());
    }

    @Test public void unknownSourceIdWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        for (int id : new int[] {0, 3, 8, 99, -2, -5}) assertEquals(Decision.REFUSED, open(s).fromIntent(id));
        assertTrue(s.writes.isEmpty());
    }

    @Test public void nonIntExtraRefused() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(Decision.REFUSED, open(s).fromExtra("6"));
        assertEquals(Decision.REFUSED, open(s).fromExtra(6L));
        assertEquals(Decision.REFUSED, open(s).fromExtra(Boolean.TRUE));
        assertEquals(Decision.REFUSED, open(s).fromExtra(99));
        assertTrue(s.writes.isEmpty());
        assertEquals(Decision.SWITCH, open(s).fromExtra(6));
        assertEquals("6", s.value(G, LAST));
    }

    @Test public void showSourceIdWritesThenSwitches() {
        GeneralFakeStore s = new GeneralFakeStore();
        InputSwitchSession x = open(s);
        assertEquals(Decision.SWITCH, x.fromIntent(6));
        assertEquals("6", s.value(G, LAST));
        assertEquals(InputIds.tifId(6), x.target());
    }

    @Test public void switchNeedsNoInputList() {
        InputSwitchSession x = open(new GeneralFakeStore());
        assertEquals(Decision.SWITCH, x.fromIntent(2));
        assertEquals("com.mediatek.tvinput/.composite.CompositeInputService/HW2", x.target());
    }

    @Test public void sameInputOnTopOnlyCloses() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, LAST, "7");
        InputSwitchSession x = open(s);
        assertEquals(Decision.CLOSE_ONLY, x.choose(7, true));
        assertTrue(s.writes.isEmpty());
        assertNull(x.target());
    }

    @Test public void sameInputFromHomeSwitches() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, LAST, "7");
        assertEquals(Decision.SWITCH, open(s).choose(7, false));
        assertEquals(1, s.writes.size());
    }

    @Test public void secondChooseIgnored() {
        GeneralFakeStore s = new GeneralFakeStore();
        InputSwitchSession x = open(s);
        assertEquals(Decision.SWITCH, x.choose(6, false));
        assertEquals(Decision.REFUSED, x.choose(5, false));
        assertEquals(Decision.REFUSED, x.fromIntent(2));
        assertEquals(1, s.writes.size());
        assertEquals("6", s.value(G, LAST));
    }

    @Test public void newIntentOpensNewSession() {
        GeneralFakeStore s = new GeneralFakeStore();
        InputSwitchSession x = open(s);
        assertEquals(Decision.SWITCH, x.fromIntent(6));
        x.open();
        assertEquals(Decision.SWITCH, x.fromIntent(5));
        assertEquals("5", s.value(G, LAST));
        assertEquals(InputIds.tifId(5), x.target());
    }

    @Test public void usbOpensFilesWithoutWrite() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(Decision.OPEN_FILES, open(s).choose(InputIds.USB, true));
        assertTrue(s.writes.isEmpty());
    }

    @Test public void unknownChooseRefused() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(Decision.REFUSED, open(s).choose(8, false));
        assertEquals(Decision.REFUSED, open(s).choose(InputIds.NONE, true));
        assertTrue(s.writes.isEmpty());
    }

    @Test public void failedWriteDoesNotSwitch() {
        GeneralFakeStore s = new GeneralFakeStore();
        s.fail = true;
        InputSwitchSession x = open(s);
        assertEquals(Decision.REFUSED, x.choose(6, false));
        assertNull(x.target());
        assertFalse(x.undo());
    }

    @Test public void undoRestoresOnce() {
        GeneralFakeStore s = new GeneralFakeStore();
        InputSwitchSession x = open(s);
        assertEquals(Decision.SWITCH, x.choose(6, false));
        assertEquals("6", s.value(G, LAST));
        assertTrue(x.undo());
        assertFalse(s.has(G, LAST));
        assertFalse(x.undo());
    }

    @Test public void undoPutsBackOldValue() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, LAST, "7");
        InputSwitchSession x = open(s);
        x.choose(2, false);
        assertTrue(x.undo());
        assertEquals("7", s.value(G, LAST));
    }
}
