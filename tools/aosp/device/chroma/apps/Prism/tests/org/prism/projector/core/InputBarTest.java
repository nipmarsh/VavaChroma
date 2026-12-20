package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public class InputBarTest {
    private static final String CEC = "com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI300004";

    private static int[] numbers(InputBar b) {
        List<InputBar.Tile> t = b.tiles();
        int[] r = new int[t.size()];
        for (int i = 0; i < r.length; i++) r[i] = t.get(i).number;
        return r;
    }

    private static boolean[] dots(InputBar b) {
        List<InputBar.Tile> t = b.tiles();
        boolean[] r = new boolean[t.size()];
        for (int i = 0; i < r.length; i++) r[i] = t.get(i).connected;
        return r;
    }

    @Test public void orderIsVavas() {
        assertArrayEquals(new int[] {7, 6, 5, 2}, numbers(new InputBar(false)));
        assertArrayEquals(new int[] {7, 6, 5, 2, -2}, numbers(new InputBar(true)));
    }

    @Test public void stateChangeMovesOnlyThatDot() {
        InputBar b = new InputBar(true);
        assertTrue(b.setState(InputIds.tifId(6), 0));
        assertArrayEquals(new boolean[] {false, true, false, false, false}, dots(b));
        assertTrue(b.setState(InputIds.tifId(6), 1));
        assertFalse(b.tiles().get(1).connected);
        b.setState(InputIds.tifId(6), 0);
        b.setState(InputIds.tifId(6), 2);
        assertFalse(b.tiles().get(1).connected);
        b.setState(InputIds.tifId(7), 0);
        b.setState(InputIds.tifId(2), 0);
        assertArrayEquals(new boolean[] {true, false, false, true, false}, dots(b));
        assertArrayEquals(new int[] {7, 6, 5, 2, -2}, numbers(b));
    }

    @Test public void foreignIdsIgnored() {
        InputBar b = new InputBar(true);
        assertFalse(b.setState("com.mediatek.tvinput/.hdmi.HDMIInputService/HW8", 0));
        assertFalse(b.setState("com.mediatek.tvinput/.hdmi.HDMIInputService/HW2", 0));
        assertFalse(b.setState(CEC, 0));
        assertFalse(b.setState(null, 0));
        assertArrayEquals(new boolean[5], dots(b));
    }

    @Test public void customLabelNullIgnored() {
        InputBar b = new InputBar(false);
        String id = InputIds.tifId(7);
        b.setCustomLabel(id, "null");
        assertEquals("HDMI1", b.tiles().get(0).name);
        b.setCustomLabel(id, "");
        assertEquals("HDMI1", b.tiles().get(0).name);
        b.setCustomLabel(id, "  ");
        assertEquals("HDMI1", b.tiles().get(0).name);
        b.setCustomLabel(id, null);
        assertEquals("HDMI1", b.tiles().get(0).name);
        b.setCustomLabel(id, "Apple TV");
        assertEquals("Apple TV", b.tiles().get(0).name);
        b.setCustomLabel(id, "null");
        assertEquals("HDMI1", b.tiles().get(0).name);
        assertEquals("HDMI2", b.tiles().get(1).name);
    }

    @Test public void namesAreVavas() {
        InputBar b = new InputBar(true);
        String[] want = {"HDMI1", "HDMI2", "HDMI3", "AV", "USB"};
        for (int i = 0; i < want.length; i++) assertEquals(want[i], b.tiles().get(i).name);
    }

    @Test public void firstFocus() {
        InputBar b = new InputBar(true);
        assertEquals(0, b.firstFocus(6));
        assertEquals(0, b.firstFocus(0));
        assertEquals(0, b.firstFocus(2));
        assertEquals(0, b.firstFocus(-1));
    }

    @Test public void usbNeverHasDotOrLabel() {
        InputBar b = new InputBar(true);
        assertFalse(b.setState("UsbInput", 0));
        b.setCustomLabel("UsbInput", "x");
        assertEquals("USB", b.tiles().get(4).name);
        assertFalse(b.tiles().get(4).connected);
    }

    @Test public void cecNameReplacesPortNameAndUsesChildState() {
        InputBar b = new InputBar(false);
        String port = InputIds.tifId(7);
        b.setState(port, 0);
        b.setCustomLabel(port, "Apple TV");
        assertTrue(b.tiles().get(0).connected);
        assertTrue(b.setCecDevice(port, CEC, "Living Room", 1));
        assertEquals("Living Room", b.tiles().get(0).name);
        assertFalse(b.tiles().get(0).connected);   // child state 1, port state 0 is ignored
        assertTrue(b.setState(CEC, 0));
        assertTrue(b.tiles().get(0).connected);
        b.setState(port, 1);
        assertTrue(b.tiles().get(0).connected);
        b.setCecDevice(port, null, null, -1);
        assertEquals("Apple TV", b.tiles().get(0).name);
        assertFalse(b.tiles().get(0).connected);   // port state 1
        assertFalse(b.setState(CEC, 0));
    }

    @Test public void cecDeviceWithPortIdRefused() {
        InputBar b = new InputBar(false);
        String hw7 = InputIds.tifId(7);
        assertFalse(b.setCecDevice(hw7, InputIds.tifId(6), "Box", 0));
        assertEquals("HDMI1", b.tiles().get(0).name);
        assertFalse(b.setCecDevice(hw7, hw7, "Box", 0));
        assertTrue(b.setCecDevice(hw7, CEC, "Box", 0));
    }

    @Test public void noSignalFollowsPortStateAndCec() {
        InputBar b = new InputBar(true);
        assertFalse(b.noSignal(6));                            // never read: unknown, not blocked
        b.setState(InputIds.tifId(6), 1);
        assertTrue(b.noSignal(6));
        b.setState(InputIds.tifId(6), 2);
        assertTrue(b.noSignal(6));
        b.setState(InputIds.tifId(6), 0);
        assertFalse(b.noSignal(6));
        b.setState(InputIds.tifId(7), 1);
        assertTrue(b.setCecDevice(InputIds.tifId(7), CEC, "Salon", 1));
        assertFalse(b.noSignal(7));                            // CEC device on the port: switch (can wake it)
        b.setCecDevice(InputIds.tifId(7), null, null, -1);
        assertTrue(b.noSignal(7));
        b.setState(InputIds.tifId(2), 1);
        assertTrue(b.noSignal(2));
        assertFalse(b.noSignal(InputIds.USB));
        assertFalse(b.noSignal(8));
        assertFalse(b.noSignal(InputIds.NONE));
    }

    @Test public void cecChildStateDoesNotChangePortRule() {
        InputBar b = new InputBar(false);
        b.setState(InputIds.tifId(5), 1);
        b.setCecDevice(InputIds.tifId(5), CEC, "Box", 0);
        b.setState(CEC, 1);                                   // the child's state moves the dot only
        assertFalse(b.noSignal(5));
        assertFalse(b.tiles().get(2).connected);
    }
}
