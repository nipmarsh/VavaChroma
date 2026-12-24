package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/** The Audio menu and its screens against VAVA's GFSettings (SoundFragment, SoundModelFragment,
 *  OutPutDeviceFragment + AudioUtils, OutputTypeFragment, SyncFragment, ConfirmWindow.resetSound). */
public class AudioSessionTest {
    private static final int U = AudioValueSession.UNREAD;

    // ---- menu ------------------------------------------------------------------------------------------------

    @Test
    public void rowsHideOutputModeExceptForSpdifAndArc() {
        List<Integer> four = Arrays.asList(AudioSession.MODE, AudioSession.SURROUND, AudioSession.DEVICE, AudioSession.SYNC, AudioSession.RESET);
        List<Integer> five = Arrays.asList(AudioSession.MODE, AudioSession.SURROUND, AudioSession.DEVICE, AudioSession.OUTPUT_MODE,
                AudioSession.SYNC, AudioSession.RESET);
        assertEquals(four, AudioSession.rows(0));
        assertEquals(five, AudioSession.rows(1));
        assertEquals(five, AudioSession.rows(2));
        assertEquals(four, AudioSession.rows(3));
        assertEquals(four, AudioSession.rows(9));      // unknown device: shown as Built-in, no Output Mode
    }

    @Test
    public void descriptionsFollowVavasPositionQuirk() {
        assertEquals(AudioSession.MODE, AudioSession.descriptionAt(0, false));
        assertEquals(AudioSession.DEVICE, AudioSession.descriptionAt(2, true));
        assertEquals(AudioSession.SYNC, AudioSession.descriptionAt(3, false));               // Sync at 3
        assertEquals(AudioSession.NO_DESCRIPTION, AudioSession.descriptionAt(1, false));     // Prism's Surround Sound
        assertEquals(AudioSession.NO_DESCRIPTION, AudioSession.descriptionAt(3, true));      // Output Mode: none
        assertEquals(AudioSession.NO_DESCRIPTION, AudioSession.descriptionAt(4, true));      // Sync at 4: none
        assertEquals(AudioSession.NO_DESCRIPTION, AudioSession.descriptionAt(4, false));     // Reset
        assertEquals(AudioSession.NO_DESCRIPTION, AudioSession.descriptionAt(5, true));      // Reset
    }

    @Test
    public void rightOpensEverythingButReset() {
        assertTrue(AudioSession.rightOpens(AudioSession.MODE));
        assertTrue(AudioSession.rightOpens(AudioSession.DEVICE));
        assertTrue(AudioSession.rightOpens(AudioSession.OUTPUT_MODE));
        assertTrue(AudioSession.rightOpens(AudioSession.SYNC));
        assertFalse(AudioSession.rightOpens(AudioSession.RESET));
    }

    @Test
    public void focusReturnsToTheLastPositionIfItStillExists() {
        assertEquals(3, AudioSession.focusOnReturn(3, 5));
        assertEquals(3, AudioSession.focusOnReturn(3, 4));     // Sync at 3 was clicked, now Reset sits there
        assertEquals(-1, AudioSession.focusOnReturn(4, 4));
        assertEquals(0, AudioSession.focusOnReturn(0, 4));
    }

    @Test
    public void resetIsVavasDefaultsAndUndoesOnce() {
        assertArrayEquals(new int[] {1, 0, 0, 2}, AudioSession.resetValues());
        AudioSession s = new AudioSession();
        assertNull(s.undoReset());
        AudioSession.Values v = new AudioSession.Values(4, 2, 7, 4, 1);
        s.open(v);
        s.resetting();
        assertEquals(v, s.undoReset());
        assertNull(s.undoReset());
    }

    // ---- open fix of g_audio__spdif ---------------------------------------------------------------------------

    @Test
    public void openFixWritesPcmOnlyWhenNeitherPcmNorRaw() {
        assertEquals(U, AudioOutputModeSession.openFix(2));
        assertEquals(U, AudioOutputModeSession.openFix(4));
        assertEquals(2, AudioOutputModeSession.openFix(0));
        assertEquals(2, AudioOutputModeSession.openFix(3));
        assertEquals(2, AudioOutputModeSession.openFix(-1));
        assertEquals(AudioOutputModeSession.RAW, AudioOutputModeSession.shown(4));
        assertEquals(AudioOutputModeSession.PCM, AudioOutputModeSession.shown(2));
        assertEquals(AudioOutputModeSession.PCM, AudioOutputModeSession.shown(0));
    }

    @Test
    public void outputModeRowsAreRawThenPcm() {
        assertArrayEquals(new int[] {4, 2}, AudioOutputModeSession.values());
        assertEquals(0, AudioOutputModeSession.rowOf(4));
        assertEquals(1, AudioOutputModeSession.rowOf(2));
        assertEquals(-1, AudioOutputModeSession.rowOf(3));
        AudioOutputModeSession s = new AudioOutputModeSession();
        assertFalse(s.accepts(2));             // not read yet
        s.open(4);
        assertTrue(s.accepts(2));
        assertFalse(s.accepts(3));
    }

    // ---- Audio Mode ----------------------------------------------------------------------------------------------

    @Test
    public void audioModeTilesAndLabels() {
        assertArrayEquals(new int[] {1, 4, 6, 3, 5}, AudioModeSession.values());
        assertEquals(-1, AudioModeSession.tileOf(2));
        assertEquals(0, AudioModeSession.labelTile(1));
        assertEquals(1, AudioModeSession.labelTile(4));     // Movie
        assertEquals(2, AudioModeSession.labelTile(6));     // News
        assertEquals(3, AudioModeSession.labelTile(3));     // Sports
        assertEquals(4, AudioModeSession.labelTile(5));     // Music
        assertEquals(0, AudioModeSession.labelTile(0));     // unknown: Standard
        assertEquals(0, AudioModeSession.labelTile(7));
    }

    @Test
    public void sessionWritesNothingOnOpenAndUndoesToTheOpenValue() {
        AudioModeSession s = new AudioModeSession();
        assertNull(s.undoTarget());
        s.open(6);
        assertNull(s.undoTarget());           // open writes nothing, nothing to undo
        assertTrue(s.accepts(6));             // VAVA writes again the value in use
        assertFalse(s.accepts(2));
        s.written(5);
        assertEquals(Integer.valueOf(6), s.undoTarget());
        s.written(6);
        assertNull(s.undoTarget());
    }

    @Test
    public void undoPutsBackAnUnknownStoredValueAsIs() {
        AudioModeSession s = new AudioModeSession();
        s.open(2);                             // not one of VAVA's five
        s.written(4);
        assertEquals(Integer.valueOf(2), s.undoTarget());
    }

    // ---- Output Device ------------------------------------------------------------------------------------------

    private static String join(List<AudioDeviceSession.Step> steps) {
        StringBuilder b = new StringBuilder();
        for (AudioDeviceSession.Step s : steps) b.append(s).append("; ");
        return b.toString();
    }

    @Test
    public void builtInSequenceIsVavas() {
        assertEquals("put sound_output_device=0; put hdmi_system_audio_control_enabled=0; "
                + "put hdmi_arc_control_enabled=0; wired 0x8=0; wired 0x40000=0; mute path=7 true; mute path=2 true; "
                + "bt-open-then-speaker; ", join(AudioDeviceSession.steps(0)));
    }

    @Test
    public void spdifSequenceIsVavas() {
        assertEquals("put sound_output_device=1; bt-close; off-if-on hdmi_system_audio_control_enabled; "
                + "put hdmi_system_audio_control_enabled=1; put hdmi_arc_control_enabled=0; mute path=7 true; "
                + "mute path=0 true; mute path=2 false; ", join(AudioDeviceSession.steps(1)));
    }

    @Test
    public void arcSequenceIsVavas() {
        assertEquals("put sound_output_device=2; bt-close; off-if-on hdmi_system_audio_control_enabled; "
                + "put hdmi_system_audio_control_enabled=1; put hdmi_arc_control_enabled=1; wired 0x8=0; "
                + "wired 0x40000=1; mute path=7 false; mute path=0 false; mute path=2 true; mute path=4 true; ",
                join(AudioDeviceSession.steps(2)));
    }

    @Test
    public void headphoneSequenceIsVavas() {
        assertEquals("put sound_output_device=3; bt-close; put hdmi_system_audio_control_enabled=0; "
                + "put hdmi_arc_control_enabled=0; wired 0x8=1; wired 0x40000=0; mute path=0 false; "
                + "mute path=7 true; mute path=2 true; mute path=4 true; ", join(AudioDeviceSession.steps(3)));
    }

    @Test
    public void okStoresTheDeviceAgainAtTheEnd() {
        List<AudioDeviceSession.Step> s = AudioDeviceSession.okSteps(1);
        assertEquals(AudioDeviceSession.steps(1).size() + 1, s.size());
        assertEquals("put sound_output_device=1", s.get(s.size() - 1).toString());
        assertEquals("put sound_output_device=7; ", join(AudioDeviceSession.steps(7)));
    }

    @Test
    public void everyMuteUsesAnAllowedPath() {
        for (int d = 0; d <= 3; d++) {
            for (AudioDeviceSession.Step s : AudioDeviceSession.steps(d)) {
                if (s.op == AudioDeviceSession.Step.MUTE) assertTrue(s.toString(), AudioDeviceSession.isMutePath(s.a));
            }
        }
        assertFalse(AudioDeviceSession.isMutePath(1));
        assertFalse(AudioDeviceSession.isMutePath(5));
        assertFalse(AudioDeviceSession.isMutePath(9));
    }

    @Test
    public void btAudioClassesAreVavas() {
        assertTrue(AudioDeviceSession.isBtAudio(true, 0x50C));
        for (int c : new int[] {0x404, 0x408, 0x414, 0x418, 0x420, 0x428}) assertTrue(AudioDeviceSession.isBtAudio(false, c));
        for (int c : new int[] {0x50C, 0x540, 0x200, 0x41C, 0x424, 0}) assertFalse(AudioDeviceSession.isBtAudio(false, c));
    }

    @Test
    public void deviceLabelsAndValidity() {
        assertEquals(2, AudioDeviceSession.labelIndex(2));
        assertEquals(0, AudioDeviceSession.labelIndex(4));
        assertEquals(0, AudioDeviceSession.labelIndex(-1));
        AudioDeviceSession s = new AudioDeviceSession();
        s.open(0);
        assertTrue(s.accepts(3));
        assertFalse(s.accepts(4));
    }

    // ---- Audio-video Sync ---------------------------------------------------------------------------------------

    /** Measured 2026-12-24: the driver's own lip-sync sets 110 ms on HDMI, 418 or 446 ms in Prism's player. */
    @Test
    public void syncAddsToTheAutomaticDelay() {
        assertEquals(110, AudioSyncSession.delayOf(110, 0));
        assertEquals(124, AudioSyncSession.delayOf(110, 1));
        assertEquals(250, AudioSyncSession.delayOf(110, 10));
        assertEquals(150, AudioSyncSession.delayOf(0, 6));                    // VAVA's 25 ms where there is room
        assertEquals(418, AudioSyncSession.delayOf(418, 10));                 // over what the service takes: left alone
        for (int base = 0; base <= AudioSyncSession.DELAY_MAX; base++) {
            for (int p = 0; p <= AudioSyncSession.MAX; p++) {
                int d = AudioSyncSession.delayOf(base, p);
                assertTrue(AudioSyncSession.isDelay(d));
                assertTrue(d >= base);                                         // never earlier than automatic
            }
        }
        assertFalse(AudioSyncSession.isDelay(251));
        assertFalse(AudioSyncSession.isDelay(-1));
    }

    @Test
    public void syncIsAppliedAgainWhenTheDriverRecalculates() {
        AudioSyncSession.Keeper k = new AudioSyncSession.Keeper(AudioValueSession.UNREAD, AudioValueSession.UNREAD);
        assertNull(k.next(110, 0));                                            // automatic: nothing to write
        assertEquals(Integer.valueOf(152), k.next(110, 3));
        assertNull(k.next(152, 3));                                            // ours still stands
        assertEquals(Integer.valueOf(180), k.next(152, 5));                    // from the automatic value, not from ours
        assertEquals(Integer.valueOf(180), k.next(110, 5));                    // the source changed: the driver's value again
        assertNull(k.next(418, 5));                                            // Prism's player: out of the service's range
        assertEquals(Integer.valueOf(180), k.next(110, 5));
        assertEquals(Integer.valueOf(110), k.next(180, 0));                    // back to 0 = automatic, not 0 ms
        assertNull(k.next(110, 0));
    }

    @Test
    public void syncKeeperGoesOnAfterARestartOfPrism() {
        AudioSyncSession.Keeper k = new AudioSyncSession.Keeper(110, 180);     // as saved before the restart
        assertNull(k.next(180, 5));                                            // not added twice
        assertEquals(Integer.valueOf(110), k.next(180, 0));
    }

    @Test
    public void syncBarClampsAndStepsByOne() {
        assertEquals(10, AudioSyncSession.progressOf(15));
        assertEquals(0, AudioSyncSession.progressOf(-3));
        assertEquals(1, AudioSyncSession.step(0, 1));
        assertEquals(0, AudioSyncSession.step(0, -1));
        assertEquals(10, AudioSyncSession.step(10, 1));
        assertEquals(9, AudioSyncSession.step(10, -1));
        AudioSyncSession s = new AudioSyncSession();
        s.open(15);
        assertFalse(s.accepts(11));
        s.written(3);
        assertEquals(Integer.valueOf(15), s.undoTarget());      // the raw stored value comes back
    }

    @Test public void focusOnReturnSkipsAGreyedRow() {
        boolean[] rows = {true, true, false, true, true};      // Output Mode greyed at 2
        org.junit.Assert.assertEquals(3, AudioSession.focusOnReturn(2, rows));
        org.junit.Assert.assertEquals(1, AudioSession.focusOnReturn(1, rows));
        org.junit.Assert.assertEquals(-1, AudioSession.focusOnReturn(5, rows));
        org.junit.Assert.assertEquals(1, AudioSession.focusOnReturn(2, new boolean[] {true, true, false}));
        org.junit.Assert.assertEquals(-1, AudioSession.focusOnReturn(0, new boolean[] {false}));
    }
}
