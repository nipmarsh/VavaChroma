package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TopMenuTest {
    @Test
    public void vavasSevenRowsThenToolbox() {
        String[] want = {"Image", "Audio", "Network", "Bluetooth", "Personalization", "General", "About", "Toolbox"};
        assertEquals(want.length, TopMenu.COUNT);
        for (int i = 0; i < want.length; i++) assertEquals(want[i] + "Activity", TopMenu.screenName(i));
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void noRowAfterTheLast() {
        TopMenu.screenName(TopMenu.COUNT);
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void noRowBeforeTheFirst() {
        TopMenu.screenName(-1);
    }

    @Test
    public void focusStaysAtTheEnds() {
        assertEquals(0, TopMenu.move(0, -1));
        assertEquals(1, TopMenu.move(0, 1));
        assertEquals(7, TopMenu.move(6, 1));
        assertEquals(7, TopMenu.move(7, 1));
        assertEquals(6, TopMenu.move(7, -1));
    }
}
