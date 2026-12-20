package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.prism.projector.core.HdmiMenu.MenuKey.CLOSE;
import static org.prism.projector.core.HdmiMenu.MenuKey.IGNORE;
import static org.prism.projector.core.HdmiMenu.MenuKey.PASS;
import static org.prism.projector.core.HdmiMenu.Row.ASPECT;
import static org.prism.projector.core.HdmiMenu.Row.AUDIO_MODE;
import static org.prism.projector.core.HdmiMenu.Row.CEC;
import static org.prism.projector.core.HdmiMenu.Row.FOCUS;
import static org.prism.projector.core.HdmiMenu.Row.HDMI20;
import static org.prism.projector.core.HdmiMenu.Row.HDR;
import static org.prism.projector.core.HdmiMenu.Row.IMAGE_MODE;
import static org.prism.projector.core.HdmiMenu.Row.KEYSTONE;
import static org.prism.projector.core.HdmiMenu.Row.LIGHT_MODE;
import static org.prism.projector.core.HdmiMenu.Row.THREE_D;
import static org.prism.projector.core.HdmiMenu.Row.THREE_D_SYNC;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.junit.Test;
import org.prism.projector.core.HdmiMenu.Row;

/** The HDMI menu's decisions (plan 2026-12-18, Task 3). */
public class HdmiMenuTest {
    private static List<Integer> dividerIndexes(List<Row> rows) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) if (HdmiMenu.dividerBefore(rows, i)) out.add(i);
        return out;
    }

    @Test public void hdmiHasElevenRowsInVavaOrder() {
        assertEquals(Arrays.asList(Row.values()), HdmiMenu.rows(7));
        assertEquals(Arrays.asList(IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, THREE_D, THREE_D_SYNC, HDMI20, CEC, HDR, KEYSTONE,
                FOCUS, ASPECT), Arrays.asList(Row.values()));
        assertEquals(11, HdmiMenu.rows(6).size());
        assertEquals(11, HdmiMenu.rows(5).size());
    }

    @Test public void avHidesHdmi20AndCec() {
        assertEquals(Arrays.asList(IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, THREE_D, THREE_D_SYNC, HDR, KEYSTONE, FOCUS, ASPECT),
                HdmiMenu.rows(2));
    }

    @Test public void sourceFromLastChannel() {
        assertEquals(7, HdmiMenu.source(null));
        assertEquals(7, HdmiMenu.source(0));
        assertEquals(2, HdmiMenu.source(2));
        assertEquals(99, HdmiMenu.source(99));
        assertEquals(11, HdmiMenu.rows(99).size());
        assertEquals(11, HdmiMenu.rows(InputIds.USB).size());
    }

    @Test public void dividersBetweenGroups() {   // HDMI: before 3D, HDMI20, KEYSTONE; AV: before 3D, HDR, KEYSTONE
        List<Row> h = HdmiMenu.rows(7), a = HdmiMenu.rows(2);
        assertEquals(Arrays.asList(3, 5, 8), dividerIndexes(h));
        assertEquals(Arrays.asList(3, 5, 6), dividerIndexes(a));
    }

    @Test public void groupAOnlyCecAndOpenersWritable() {    // group B added its rows task by task (9: ASPECT, 10: HDR, 11: HDMI20, 12: 3D, 3D Sync)
        for (Row r : Row.values())
            assertEquals(r.name(), EnumSet.of(IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, CEC, KEYSTONE, FOCUS, ASPECT, HDR, HDMI20,
                    THREE_D, THREE_D_SYNC).contains(r), HdmiMenu.writable(r));
    }

    @Test public void aspectWritable() {
        assertTrue(HdmiMenu.writable(ASPECT));
        assertTrue(HdmiMenu.choosable(ASPECT, true, false));
        assertFalse(HdmiMenu.choosable(ASPECT, false, false));     // waits for the TvConfig door
    }

    @Test public void hdrWritable() {
        assertTrue(HdmiMenu.writable(HDR));
        assertTrue(HdmiMenu.choosable(HDR, true, false));
        assertFalse(HdmiMenu.choosable(HDR, false, false));        // waits for the TvConfig door
    }

    // Task 11: HDMI 2.0 (EDID)
    @Test public void edidWritable() {
        assertTrue(HdmiMenu.writable(HDMI20));
        assertTrue(HdmiMenu.choosable(HDMI20, true, false));
        assertFalse(HdmiMenu.choosable(HDMI20, false, false));     // waits for the TvConfig door
    }

    @Test public void edidOnIsTwoPointZero() {     // Task 1: MtkTvConfigTypeBase ACFG_PIC_HDMI_EDID_1_4 = 0, _2_0 = 1
        assertEquals(1, HdmiMenu.EDID_ON);
        assertEquals(0, HdmiMenu.EDID_OFF);
        assertEquals(1, HdmiMenu.edidValue(true));
        assertEquals(0, HdmiMenu.edidValue(false));
    }

    @Test public void edidSwitchOnlyOnVavasValues() {   // 2 (auto) or unread: the switch is not offered (nothing written)
        assertTrue(HdmiMenu.edidKnown(0));
        assertTrue(HdmiMenu.edidKnown(1));
        assertFalse(HdmiMenu.edidKnown(2));
        assertFalse(HdmiMenu.edidKnown(-1));
        assertFalse(HdmiMenu.edidKnown(null));
    }

    @Test public void edidHiddenOnAv() {           // already part of rows(); kept as a guard
        assertFalse(HdmiMenu.rows(InputIds.AV).contains(HDMI20));
        assertTrue(HdmiMenu.rows(InputIds.HDMI1).contains(HDMI20));
    }

    @Test public void needsTvConfigRows() {
        for (Row r : Row.values())
            assertEquals(r.name(), EnumSet.of(IMAGE_MODE, THREE_D, THREE_D_SYNC, HDMI20, HDR, ASPECT).contains(r), HdmiMenu.needsTvConfig(r));
    }

    @Test public void tvRowsWaitForDoor() {
        assertFalse(HdmiMenu.choosable(IMAGE_MODE, false, false));
        assertTrue(HdmiMenu.choosable(IMAGE_MODE, true, false));
        assertTrue(HdmiMenu.choosable(CEC, false, false));
        assertTrue(HdmiMenu.choosable(KEYSTONE, false, false));
        assertTrue(HdmiMenu.choosable(LIGHT_MODE, false, false));
        assertTrue(HdmiMenu.choosable(AUDIO_MODE, false, false));
        assertTrue(HdmiMenu.choosable(FOCUS, false, false));
    }

    // Task 12: 3D and 3D Sync Invert
    @Test public void threeDWritable() {
        assertTrue(HdmiMenu.writable(THREE_D));
        assertTrue(HdmiMenu.choosable(THREE_D, true, false));
        assertFalse(HdmiMenu.choosable(THREE_D, false, false));    // waits for the TvConfig door
    }

    @Test public void syncOnlyWith3dOn() {
        assertTrue(HdmiMenu.writable(THREE_D_SYNC));
        assertFalse(HdmiMenu.choosable(THREE_D_SYNC, true, false));
        assertTrue(HdmiMenu.choosable(THREE_D_SYNC, true, true));
        assertFalse(HdmiMenu.choosable(THREE_D_SYNC, false, true));  // waits for the TvConfig door
    }

    @Test public void threeDOnlyOnVavasValues() {      // another MTK mode (auto 1, 2D to 3D 2, ...) or unread: not offered
        for (int v : new int[] {0, 4, 5, 11, 3}) assertTrue("" + v, HdmiMenu.threeDKnown(v));
        for (int v : new int[] {1, 2, 6, 7, 8, 9, 10, 12, -1}) assertFalse("" + v, HdmiMenu.threeDKnown(v));
        assertFalse(HdmiMenu.threeDKnown(null));
        assertTrue(HdmiMenu.syncKnown(0));
        assertTrue(HdmiMenu.syncKnown(1));
        assertFalse(HdmiMenu.syncKnown(2));
        assertFalse(HdmiMenu.syncKnown(-1));
        assertFalse(HdmiMenu.syncKnown(null));
    }

    @Test public void valueTables() {
        assertArrayEquals(new int[] {0, 4, 5, 11, 3}, HdmiMenu.THREE_D_VAVA);
        assertArrayEquals(new int[] {0, 4, 5, 11, 3}, HdmiMenu.THREE_D_TV);      // Task 1: MTK APP_CFG_3D_MODE_* = VAVA's
        assertArrayEquals(new int[] {10, 8, 3, 1, 9, 7}, HdmiMenu.ASPECT_TV);
        assertEquals(ImageValues.PICTURE_FORMAT, HdmiMenu.ASPECT_KEY);
        assertEquals(5, HdmiMenu.aspectIndex(7));
        assertEquals(0, HdmiMenu.aspectIndex(10));
        assertEquals(-1, HdmiMenu.aspectIndex(null));
        assertEquals(-1, HdmiMenu.aspectIndex(2));
        assertEquals(-1, HdmiMenu.threeDIndex(null));
        assertEquals(0, HdmiMenu.threeDIndex(0));
        assertEquals(3, HdmiMenu.threeDIndex(11));
        assertEquals(-1, HdmiMenu.threeDIndex(1));
        assertFalse(HdmiMenu.switchOn(null));
        assertFalse(HdmiMenu.switchOn(0));
        assertTrue(HdmiMenu.switchOn(1));
    }

    @Test public void menuClosesOnlyWhenStartedAsPanel() {
        assertEquals(CLOSE, HdmiMenu.onMenu(true, 0, false));
        assertEquals(PASS, HdmiMenu.onMenu(false, 0, false));
        assertEquals(PASS, HdmiMenu.onMenu(false, 3, true));
    }

    @Test public void menuRepeatIgnored() { assertEquals(IGNORE, HdmiMenu.onMenu(true, 1, false)); }

    @Test public void menuIgnoredWhileResetting() { assertEquals(IGNORE, HdmiMenu.onMenu(true, 0, true)); }

    @Test public void newIntentKeepsOpenPanel() {
        assertFalse(HdmiMenu.newIntentRebuilds(true, 2));
        assertTrue(HdmiMenu.newIntentRebuilds(false, 2));
    }

    @Test public void titleCustomLabelThenVavaName() {
        assertArrayEquals(new String[] {"HDMI1", "Apple TV"}, HdmiMenu.title(7, null, "Apple TV"));
        assertArrayEquals(new String[] {"Salon", null}, HdmiMenu.title(7, "Salon", ""));
        assertArrayEquals(new String[] {"HDMI1", null}, HdmiMenu.title(7, "null", null));
        assertArrayEquals(new String[] {"HDMI1", null}, HdmiMenu.title(7, "", null));
        assertArrayEquals(new String[] {"AV", null}, HdmiMenu.title(2, null, null));
    }

    @Test public void titleUnknownSourceHasNone() {
        assertArrayEquals(new String[] {null, null}, HdmiMenu.title(99, "x", "y"));
        assertArrayEquals(new String[] {null, null}, HdmiMenu.title(InputIds.USB, null, null));
    }
}
