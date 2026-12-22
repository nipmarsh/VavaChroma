package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/** The TvConfig undo rule HardwareGuard.tvConfigSet applies: only the session's FIRST read per key may be restored. */
public class ImageValuesTest {
    @Test
    public void onlyTheFirstReadIsKept() {
        Map<String, Integer> first = new HashMap<>();
        ImageValues.tvRecordRead(first, ImageValues.BRIGHTNESS, 50);
        ImageValues.tvRecordRead(first, ImageValues.BRIGHTNESS, 70);      // a later read (e.g. after a mode change)
        ImageValues.tvRecordRead(first, ImageValues.PICTURE_MODE, 9);
        assertEquals(Integer.valueOf(50), first.get(ImageValues.BRIGHTNESS));
        assertEquals(Integer.valueOf(9), first.get(ImageValues.PICTURE_MODE));
    }

    @Test
    public void undoAcceptsTheFirstReadOnly() {
        Map<String, Integer> first = new HashMap<>();
        ImageValues.tvRecordRead(first, ImageValues.BRIGHTNESS, 50);
        ImageValues.tvRecordRead(first, ImageValues.BRIGHTNESS, 70);
        assertTrue(ImageValues.tvUndoAllowed(ImageValues.BRIGHTNESS, 50, first.get(ImageValues.BRIGHTNESS)));
        assertFalse("a later read is not an undo target",
                ImageValues.tvUndoAllowed(ImageValues.BRIGHTNESS, 70, first.get(ImageValues.BRIGHTNESS)));
        assertFalse("any other value", ImageValues.tvUndoAllowed(ImageValues.BRIGHTNESS, 51, first.get(ImageValues.BRIGHTNESS)));
    }

    @Test
    public void undoRefusedWithoutARead() {
        Map<String, Integer> first = new HashMap<>();
        assertFalse(ImageValues.tvUndoAllowed(ImageValues.CONTRAST, 48, first.get(ImageValues.CONTRAST)));
    }

    @Test
    public void undoRefusedForAKeyNotOnTheReadList() {
        Map<String, Integer> first = new HashMap<>();
        ImageValues.tvRecordRead(first, "g_misc__anything", 1);
        assertFalse(ImageValues.tvUndoAllowed("g_misc__anything", 1, first.get("g_misc__anything")));
        assertFalse(ImageValues.tvUndoAllowed(null, 1, 1));
    }

    @Test public void setupTimeSyncMayOnlyBeSwitchedOff() {
        assertTrue(ImageValues.tvWriteAllowed(ImageValues.TIME_SYNC, 0, null));
        assertFalse(ImageValues.tvWriteAllowed(ImageValues.TIME_SYNC, 1, null));
        assertFalse(ImageValues.tvReadable(ImageValues.TIME_SYNC));
    }

    // HDMI menu (plan 2026-12-18 Task 2)
    @Test public void hdmiMenuKeysReadable() {
        for (String k : new String[] {"g_video__vid_hdr", "g_fusion_picture__hdmi_edid_version", "g_fusion_picture__pictrue_format",
                "g_video__screen_mode", "g_video__vid_3d_mode", "g_video__vid_3d_lr_switch"}) assertTrue(k, ImageValues.tvReadable(k));
        for (String k : new String[] {"hdr_enabled", "hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled",
                "hdmi_control_auto_device_off_enabled", "tv_input_hdmi_edid_version", "picture_format",
                "tv_picture_advance_video_3d_mode", "sound_style"}) assertTrue(k, ImageValues.globalReadable(k));
    }

    @Test public void cecWritesZeroOrOneOnly() {
        for (String k : new String[] {"hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled", "hdmi_control_auto_device_off_enabled"}) {
            assertTrue(ImageValues.globalWriteAllowed(k, 0)); assertTrue(ImageValues.globalWriteAllowed(k, 1));
            assertFalse(ImageValues.globalWriteAllowed(k, 2)); assertFalse(ImageValues.globalWriteAllowed(k, -1));
        }
    }

    @Test public void groupBWritesStillRefusedInGroupA() {   // flipped key by key in Tasks 9-12 (9: aspect, 10: HDR, 11: EDID, 12: 3D)
        assertFalse(ImageValues.tvWriteAllowed("g_video__screen_mode", 10, null));       // the aspect fallback key: off until used
        assertFalse(ImageValues.globalWriteAllowed("sound_style", 1));
    }

    // Task 12: 3D, TvConfig g_video__vid_3d_mode and Global tv_picture_advance_video_3d_mode, VAVA's five values only;
    // 3D Sync Invert, TvConfig g_video__vid_3d_lr_switch 0/1 only (no Global).
    @Test public void threeDAllowList() {
        for (int v : new int[] {0, 4, 5, 11, 3}) {
            assertTrue("tv " + v, ImageValues.tvWriteAllowed("g_video__vid_3d_mode", v, null));
            assertTrue("global " + v, ImageValues.globalWriteAllowed("tv_picture_advance_video_3d_mode", v));
        }
        for (int v : new int[] {1, 2, 6, 7, 8, 9, 10, 12, -1, 255}) {
            assertFalse("tv " + v, ImageValues.tvWriteAllowed("g_video__vid_3d_mode", v, null));
            assertFalse("global " + v, ImageValues.globalWriteAllowed("tv_picture_advance_video_3d_mode", v));
        }
        for (int v : new int[] {0, 1}) assertTrue("sync " + v, ImageValues.tvWriteAllowed("g_video__vid_3d_lr_switch", v, null));
        for (int v : new int[] {2, -1, 4}) assertFalse("sync " + v, ImageValues.tvWriteAllowed("g_video__vid_3d_lr_switch", v, null));
        assertEquals("g_video__vid_3d_mode", ImageValues.VID_3D);
        assertEquals("g_video__vid_3d_lr_switch", ImageValues.VID_3D_LR);
        assertEquals("tv_picture_advance_video_3d_mode", ImageValues.THREE_D_GLOBAL);
    }

    // Task 10: HDR, TvConfig g_video__vid_hdr and Global hdr_enabled, 0 or 1 only.
    @Test public void hdrAllowList() {
        for (int v : new int[] {0, 1}) {
            assertTrue("tv " + v, ImageValues.tvWriteAllowed("g_video__vid_hdr", v, null));
            assertTrue("global " + v, ImageValues.globalWriteAllowed("hdr_enabled", v));
        }
        for (int v : new int[] {2, 3, -1, 255}) {
            assertFalse("tv " + v, ImageValues.tvWriteAllowed("g_video__vid_hdr", v, null));
            assertFalse("global " + v, ImageValues.globalWriteAllowed("hdr_enabled", v));
        }
        assertEquals("g_video__vid_hdr", ImageValues.HDR);
        assertEquals("hdr_enabled", ImageValues.HDR_ENABLED);
    }

    // Task 11: HDMI 2.0, TvConfig g_fusion_picture__hdmi_edid_version and Global tv_input_hdmi_edid_version, 0 or 1 only
    // (2 = auto is MediaTek's, not VAVA's switch: never written).
    @Test public void edidAllowList() {
        for (int v : new int[] {0, 1}) {
            assertTrue("tv " + v, ImageValues.tvWriteAllowed("g_fusion_picture__hdmi_edid_version", v, null));
            assertTrue("global " + v, ImageValues.globalWriteAllowed("tv_input_hdmi_edid_version", v));
        }
        for (int v : new int[] {2, 3, -1, 255}) {
            assertFalse("tv " + v, ImageValues.tvWriteAllowed("g_fusion_picture__hdmi_edid_version", v, null));
            assertFalse("global " + v, ImageValues.globalWriteAllowed("tv_input_hdmi_edid_version", v));
        }
        assertEquals("g_fusion_picture__hdmi_edid_version", ImageValues.EDID);
        assertEquals("tv_input_hdmi_edid_version", ImageValues.EDID_GLOBAL);
    }

    // Task 9: the aspect ratio, TvConfig g_fusion_picture__pictrue_format and Global picture_format, VAVA's six values.
    @Test public void aspectAllowList() {
        for (int v : new int[] {10, 8, 3, 1, 9, 7}) {
            assertTrue("tv " + v, ImageValues.tvWriteAllowed("g_fusion_picture__pictrue_format", v, null));
            assertTrue("global " + v, ImageValues.globalWriteAllowed("picture_format", v));
        }
        for (int v : new int[] {0, 2, 11, 4, 5, 6, -1}) {
            assertFalse("tv " + v, ImageValues.tvWriteAllowed("g_fusion_picture__pictrue_format", v, null));
            assertFalse("global " + v, ImageValues.globalWriteAllowed("picture_format", v));
        }
        assertEquals(HdmiMenu.ASPECT_KEY, ImageValues.PICTURE_FORMAT);
    }

    @Test public void hdmiMenuReadKeysAreNotUndoTargetsWithoutARead() {
        assertFalse(ImageValues.tvUndoAllowed("g_video__vid_hdr", 0, null));
    }

    // Review minor (2026-12-18): HardwareGuard accepts a restore only for a key written forward in the same session.
    @Test public void restoreNeedsAForwardWriteInTheSession() {
        Map<String, Integer> first = new HashMap<>();
        java.util.Set<String> written = new java.util.HashSet<>();
        ImageValues.tvRecordRead(first, "g_video__vid_hdr", 1);
        assertFalse("read but never written: no restore",
                ImageValues.tvRestoreAllowed("g_video__vid_hdr", 1, first.get("g_video__vid_hdr"), written));
        ImageValues.tvRecordWrite(written, "g_video__vid_hdr");
        assertTrue(ImageValues.tvRestoreAllowed("g_video__vid_hdr", 1, first.get("g_video__vid_hdr"), written));
        assertFalse("still only the first read", ImageValues.tvRestoreAllowed("g_video__vid_hdr", 0, first.get("g_video__vid_hdr"), written));
        ImageValues.tvRecordRead(first, ImageValues.BRIGHTNESS, 50);
        assertFalse("another key's write does not count", ImageValues.tvRestoreAllowed(ImageValues.BRIGHTNESS, 50, 50, written));
        assertFalse(ImageValues.tvRestoreAllowed(ImageValues.BRIGHTNESS, 50, 50, null));
    }

    @Test
    public void dolbySoundCanOnlyBeSwitchedOn() {
        for (String k : new String[] {ImageValues.DOLBY_SOUND, ImageValues.DOLBY_SURROUND}) {
            assertTrue(ImageValues.tvReadable(k));
            assertTrue(ImageValues.tvWriteAllowed(k, 1, 0));
            assertFalse(ImageValues.tvWriteAllowed(k, 0, 1));
            assertFalse(ImageValues.tvWriteAllowed(k, 2, 0));
        }
    }
}
