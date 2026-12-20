package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BootInputTest {
    private static final int HOME = BootInput.HOME;

    @Test
    public void cecWakePorts() {
        for (int ch = 0; ch <= 5; ch++) {
            assertEquals(InputIds.HDMI3, BootInput.decide(0x14, ch, InputIds.AV));
            assertEquals(InputIds.HDMI2, BootInput.decide(0x24, ch, InputIds.AV));
            assertEquals(InputIds.HDMI1, BootInput.decide(0x34, ch, InputIds.AV));
        }
    }

    @Test
    public void channels() {
        assertEquals(HOME, BootInput.decide(0, 1, InputIds.HDMI1));
        assertEquals(InputIds.HDMI1, BootInput.decide(0, 2, 0));
        assertEquals(InputIds.HDMI2, BootInput.decide(0, 3, 0));
        assertEquals(InputIds.HDMI3, BootInput.decide(0, 4, 0));
        assertEquals(InputIds.AV, BootInput.decide(0, 5, 0));
    }

    @Test
    public void lastSignal() {
        for (int id : new int[] {InputIds.HDMI3, InputIds.HDMI2, InputIds.HDMI1, InputIds.AV})
            assertEquals(id, BootInput.decide(0, 0, id));
        assertEquals(HOME, BootInput.decide(0, 0, 0));
        assertEquals(HOME, BootInput.decide(0, 0, 3));
        assertEquals(HOME, BootInput.decide(0, 0, InputIds.NONE));
    }

    @Test
    public void unknownChannelGoesHome() {
        assertEquals(HOME, BootInput.decide(0, 9, InputIds.HDMI1));
        assertEquals(HOME, BootInput.decide(0, -3, InputIds.HDMI1));
    }

    @Test
    public void wakeReadFailedUsesChannel() {
        assertEquals(InputIds.HDMI1, BootInput.decide(-1, 2, 0));
        assertEquals(InputIds.HDMI1, BootInput.decide(0x55, 2, 0));
    }

    @Test
    public void homeIsNoInput() {
        for (int id : InputIds.BAR) assertNotEquals(id, BootInput.HOME);
        assertNotEquals(BootInput.DONE, BootInput.HOME);
    }

    @Test
    public void keysAreVavas() {
        assertEquals("general_default_boot_channel", BootInput.KEY_BOOT_CHANNEL);
        assertEquals("general_last_channel", BootInput.KEY_LAST_CHANNEL);
        assertEquals(0x0e, BootInput.WAKE_REG_BANK);
        assertEquals(0x39, BootInput.WAKE_REG);
    }

    private static GeneralFakeStore store(String channel, String last) {
        return new GeneralFakeStore()
                .with(GeneralStore.GLOBAL, "general_default_boot_channel", channel)
                .with(GeneralStore.GLOBAL, "general_last_channel", last);
    }

    @Test
    public void storeParsesTheSettings() {
        assertEquals(InputIds.HDMI2, BootInput.decide(store("3", "7"), -1, 4));
        assertEquals(InputIds.HDMI1, BootInput.decide(store("0", "7"), -1, 4));
        assertEquals(HOME, BootInput.decide(store("1", "7"), -1, 4));
    }

    @Test
    public void storeUnsetOrGarbageMeansLastSignalThenHome() {
        assertEquals(HOME, BootInput.decide(store(null, null), -1, 1));
        assertEquals(InputIds.AV, BootInput.decide(store(null, "2"), -1, 1));
        assertEquals(InputIds.HDMI1, BootInput.decide(store("abc", "7"), -1, 1)); // not a number = 0 = last signal
        assertEquals(HOME, BootInput.decide(store("9", "7"), -1, 1));
    }

    @Test
    public void storeCecWakeBeatsTheSetting() {
        assertEquals(InputIds.HDMI3, BootInput.decide(store("1", "7"), 0x14, 1));
    }

    @Test
    public void onceForEachBootNotForEachProcess() {
        GeneralFakeStore s = store("2", "7");
        assertEquals(InputIds.HDMI1, BootInput.decide(s, -1, 12));
        assertEquals(BootInput.DONE, BootInput.decide(s, -1, 12));
        assertEquals(BootInput.DONE, BootInput.decide(s, 0x14, 12));
        assertEquals(InputIds.HDMI1, BootInput.decide(s, -1, 13));
    }

    @Test
    public void unknownBootCountFailsClosed() {
        GeneralFakeStore s = store("2", "7");
        assertEquals(BootInput.DONE, BootInput.decide(s, -1, -1));
        assertEquals(BootInput.DONE, BootInput.decide(s, 0x14, -1));
        assertEquals(0, s.writes.size());
        assertNull(s.value(GeneralStore.GLOBAL, BootInput.KEY_BOOT_MARKER));
    }

    @Test
    public void markerWriteFailureSkipsTheJump() {
        GeneralFakeStore s = store("2", "7");
        s.fail = true;
        assertEquals(BootInput.DONE, BootInput.decide(s, -1, 5));
    }

    @Test
    public void recordHomeIsTheSingleWriterOfLastChannelZero() {
        GeneralFakeStore s = store("1", "7");
        assertTrue(BootInput.recordHome(s));
        assertEquals("0", s.value(GeneralStore.GLOBAL, InputSwitchSession.LAST));
        assertEquals(1, s.writes.size());
    }

    @Test
    public void peekAnswersLikeDecideButWritesNothing() {
        GeneralFakeStore s = store("2", "7");
        assertEquals(InputIds.HDMI1, BootInput.peek(s, -1, 5));
        assertEquals(InputIds.HDMI3, BootInput.peek(s, 0x14, 5));
        assertEquals(BootInput.DONE, BootInput.peek(s, -1, -1));
        assertEquals(0, s.writes.size());
        assertNull(s.value(GeneralStore.GLOBAL, BootInput.KEY_BOOT_MARKER));
        // a peek never uses the boot up: decide still jumps afterwards, then peek says done
        assertEquals(InputIds.HDMI1, BootInput.decide(s, -1, 5));
        assertEquals(BootInput.DONE, BootInput.peek(s, -1, 5));
    }

    @Test
    public void laterHomeAfterDoneStillRecordsHome() {
        GeneralFakeStore s = store("2", "7");
        assertEquals(InputIds.HDMI1, BootInput.decide(s, -1, 5));
        s.writes.clear();
        assertEquals(BootInput.DONE, BootInput.decide(s, -1, 5));      // a later Home press: no jump, no marker write
        assertEquals(0, s.writes.size());
        assertTrue(BootInput.recordHome(s));                          // ... and the Home record is the only write
        assertEquals("0", s.value(GeneralStore.GLOBAL, InputSwitchSession.LAST));
        assertEquals(1, s.writes.size());
        assertEquals("5", s.value(GeneralStore.GLOBAL, BootInput.KEY_BOOT_MARKER));
    }
}
