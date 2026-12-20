package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class InputIdsTest {
    @Test public void tifIdsAreFixed() {
        assertEquals("com.mediatek.tvinput/.hdmi.HDMIInputService/HW7", InputIds.tifId(7));
        assertEquals("com.mediatek.tvinput/.hdmi.HDMIInputService/HW6", InputIds.tifId(6));
        assertEquals("com.mediatek.tvinput/.hdmi.HDMIInputService/HW5", InputIds.tifId(5));
        assertEquals("com.mediatek.tvinput/.composite.CompositeInputService/HW2", InputIds.tifId(2));
        assertNull(InputIds.tifId(8));
        assertNull(InputIds.tifId(0));
        assertNull(InputIds.tifId(3));
        assertNull(InputIds.tifId(InputIds.USB));
    }

    @Test public void numberIsInverse() {
        for (int n : InputIds.BAR) assertEquals(n, InputIds.number(InputIds.tifId(n)));
        assertEquals(InputIds.NONE, InputIds.number(null));
    }

    @Test public void wrongAvIdIsNotAv() {
        assertEquals(InputIds.NONE, InputIds.number("com.mediatek.tvinput/.hdmi.HDMIInputService/HW2"));
        assertEquals(InputIds.NONE, InputIds.number("com.mediatek.tvinput/.hdmi.HDMIInputService/HW8"));
        assertEquals(InputIds.NONE, InputIds.number("com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI4"));
        assertEquals(InputIds.NONE, InputIds.number("com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI300004"));
    }

    @Test public void namesSwapOneAndThree() {
        assertEquals("HDMI1", InputIds.vavaName(7));
        assertEquals("HDMI2", InputIds.vavaName(6));
        assertEquals("HDMI3", InputIds.vavaName(5));
        assertEquals("AV", InputIds.vavaName(2));
        assertEquals("USB", InputIds.vavaName(InputIds.USB));
        assertNull(InputIds.vavaName(8));
    }

    @Test public void validIsTheBar() {
        for (int n : InputIds.BAR) assertTrue(InputIds.valid(n));
        assertFalse(InputIds.valid(8));
        assertFalse(InputIds.valid(0));
        assertFalse(InputIds.valid(3));
        assertFalse(InputIds.valid(InputIds.USB));
        assertFalse(InputIds.valid(InputIds.NONE));
    }

    @Test public void usbTarget() {
        assertEquals("com.xming.xmexplorer", InputIds.USB_PACKAGE);
        assertEquals("com.xming.xmexplorer.MainActivity", InputIds.USB_ACTIVITY);
    }
}
