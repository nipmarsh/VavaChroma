package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;

public class ImageSessionTest {
    private final Map<String, Integer> tv = new HashMap<>();
    private final Map<String, Integer> global = new HashMap<>();
    private final List<String> writes = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();
    private boolean tvBroken;
    /** As the real chip: a slider value written in a preset turns the mode to Customized (0). */
    private boolean chipLeavesPreset;
    /** Global keys whose put fails (not stored). */
    private final java.util.Set<String> failPut = new java.util.HashSet<>();

    private final ImageSession.Backend backend = new ImageSession.Backend() {
        @Override
        public Integer tvGet(String key) {
            return tvBroken ? null : tv.get(key);
        }

        @Override
        public boolean tvSet(String key, int value, boolean restore) {
            if (tvBroken) return false;
            writes.add("tv " + key + "=" + value + (restore ? " r" : ""));
            tv.put(key, value);
            if (chipLeavesPreset && !ImageValues.PICTURE_MODE.equals(key)) tv.put(ImageValues.PICTURE_MODE, 0);
            return true;
        }

        @Override
        public Integer globalGet(String key) {
            return global.get(key);
        }

        @Override
        public boolean globalPut(String key, Integer value) {
            if (failPut.contains(key)) return false;
            writes.add("g " + key + "=" + value);
            if (value == null) global.remove(key); else global.put(key, value);
            return true;
        }
    };

    private ImageSession s;

    @Before
    public void setUp() {
        ImageSession.resetBypassForTest();
        tv.put(ImageValues.PICTURE_MODE, 9);
        tv.put(ImageValues.BRIGHTNESS, 50);
        tv.put(ImageValues.CONTRAST, 48);
        tv.put(ImageValues.SATURATION, 52);
        tv.put(ImageValues.HUE, -3);
        tv.put(ImageValues.SHARPNESS, 10);
        tv.put(ImageValues.CLR_TEMP, 1);
        tv.put(ImageValues.LUMA, 1);
        tv.put(ImageValues.MAXVIVID, 1);
        tv.put(ImageValues.MJC, 3);
        tv.put(ImageValues.GAIN_R, 12);
        tv.put(ImageValues.GAIN_G, -7);
        tv.put(ImageValues.GAIN_B, 0);
        global.put(ImageValues.NEW_CLR_TEMP, 1);
        s = new ImageSession(backend, logs::add);
    }

    @Test
    public void imageParamsWriteTheirRangeOnly() {
        assertTrue(s.setTv(ImageValues.BRIGHTNESS, 51, "test"));
        assertFalse(s.setTv(ImageValues.BRIGHTNESS, 101, "test"));
        assertTrue(s.setTv(ImageValues.HUE, -50, "test"));
        assertFalse(s.setTv(ImageValues.HUE, -51, "test"));
        assertEquals(List.of("tv g_video__brightness=51", "tv g_video__vid_hue=-50"), writes);
        assertTrue(logs.stream().anyMatch(l -> l.contains("brightness=101 result=refused")));
    }

    @Test
    public void allowListsAreVavasValues() {
        for (int m : new int[] {0, 2, 3, 7, 9, 10, 11}) assertTrue(ImageValues.tvWriteAllowed(ImageValues.PICTURE_MODE, m));
        for (int m : new int[] {-1, 1, 4, 5, 6, 8, 12}) assertFalse(ImageValues.tvWriteAllowed(ImageValues.PICTURE_MODE, m));
        assertTrue(ImageValues.tvWriteAllowed(ImageValues.LUMA, 2));
        assertFalse(ImageValues.tvWriteAllowed(ImageValues.LUMA, 1));
        assertFalse(ImageValues.tvWriteAllowed(ImageValues.MAXVIVID, 1));
        for (ImageValues.Param[] list : new ImageValues.Param[][] {ImageValues.IMAGE_PARAMS, ImageValues.GAINS}) {
            for (ImageValues.Param p : list) {           // the sliders: every value they can show, nothing beyond
                assertTrue(p.key, ImageValues.tvWriteAllowed(p.key, p.min()));
                assertTrue(p.key, ImageValues.tvWriteAllowed(p.key, p.top()));
                assertFalse(p.key, ImageValues.tvWriteAllowed(p.key, p.min() - 1));
                assertFalse(p.key, ImageValues.tvWriteAllowed(p.key, p.top() + 1));
            }
        }
        assertFalse(ImageValues.tvWriteAllowed(ImageValues.MJC, 4));
        assertFalse(ImageValues.tvWriteAllowed("g_video__backlight", 1));
        assertFalse(ImageValues.tvWriteAllowed(null, 0));
        assertTrue(ImageValues.globalWriteAllowed(ImageValues.GAIN_G, -100));
        assertFalse(ImageValues.globalWriteAllowed(ImageValues.GAIN_G, 101));
        assertFalse(ImageValues.globalWriteAllowed(ImageValues.LIGHT_MODEL, 1));
        assertFalse(ImageValues.globalWriteAllowed("light_brightness", 9));
        assertEquals("[7, 9, 3, 2, 10, 11, 0]", java.util.Arrays.toString(ImageValues.MODES));
        assertEquals("[2, 1, 3, 0]", java.util.Arrays.toString(ImageValues.COLOR_TEMPS));
        assertEquals(0, ImageValues.modeIndex(42));        // unknown shows as Standard
        assertEquals(1, ImageValues.modeIndex(9));
    }

    @Test
    public void refusedWritesTouchNothing() {
        assertFalse(s.setTv(ImageValues.PICTURE_MODE, 5, "t"));
        assertFalse(s.setTv("g_video__backlight", 1, "t"));
        assertFalse(s.putGlobal(ImageValues.LIGHT_MODEL, 0, "t"));
        assertTrue(writes.isEmpty());
        assertTrue(s.written().isEmpty());
        assertTrue(logs.get(0).contains("result=refused"));
    }

    @Test
    public void unreadableTvRefusesTheWrite() {
        tvBroken = true;
        assertFalse(s.setTv(ImageValues.PICTURE_MODE, 7, "t"));
        assertTrue(writes.isEmpty());
        assertTrue(logs.get(0).contains("the value before cannot be read"));
    }

    @Test
    public void modeWriteReadBackAndUndo() {
        assertTrue(s.chooseMode(7));
        assertEquals(7, (int) tv.get(ImageValues.PICTURE_MODE));
        assertEquals(0, (int) global.get(ImageValues.GAME_MODE));
        assertTrue(logs.get(0).startsWith("write tv g_video__picture_mode=7 result=ok read=7"));
        assertTrue(s.undo());
        assertEquals(9, (int) tv.get(ImageValues.PICTURE_MODE));
        assertNull(global.get(ImageValues.GAME_MODE));     // had no value: removed again
        assertTrue(writes.contains("tv g_video__picture_mode=9 r"));
        assertTrue(s.written().isEmpty());
    }

    @Test
    public void gameModeSetsTheGameFlag() {
        s.chooseMode(10);
        assertEquals(1, (int) global.get(ImageValues.GAME_MODE));
    }

    @Test
    public void bypassRuleAsVava() {
        global.put(ImageValues.LIGHT_MODEL, 0);
        tv.put(ImageValues.CLR_TEMP, 2);
        s.chooseMode(7);
        assertTrue(ImageSession.bypass());
        assertEquals(0, (int) tv.get(ImageValues.GAIN_R));
        assertEquals(0, (int) tv.get(ImageValues.GAIN_G));
        // a slider step clears it, as VAVA's onProgressChanged
        int p = s.sliderStart(ImageValues.IMAGE_PARAMS[0]);
        s.sliderStep(ImageValues.IMAGE_PARAMS[0], p, 1);
        assertFalse(ImageSession.bypass());
        assertTrue(s.undo());
        assertEquals(12, (int) tv.get(ImageValues.GAIN_R));
        // undo puts the gains and the flag back
        ImageSession t = new ImageSession(backend, logs::add);
        t.chooseMode(7);
        assertTrue(ImageSession.bypass());
        assertTrue(t.undo());
        assertFalse(ImageSession.bypass());
        assertEquals(12, (int) tv.get(ImageValues.GAIN_R));
        assertEquals(-7, (int) tv.get(ImageValues.GAIN_G));
    }

    @Test
    public void noBypassWithLightModelDefault() {
        tv.put(ImageValues.CLR_TEMP, 2);
        s.chooseMode(7);                    // light_model unset = 1: no bypass
        assertFalse(ImageSession.bypass());
        assertEquals(12, (int) tv.get(ImageValues.GAIN_R));
    }

    @Test
    public void slidersWriteTheChipAndSettingsWithOffsetAndClamp() {
        ImageValues.Param hue = ImageValues.IMAGE_PARAMS[3];
        int p = s.sliderStart(hue);
        assertEquals(47, p);                // -3 + 50
        p = s.sliderStep(hue, p, -1);
        assertEquals(46, p);
        assertEquals(-4, (int) tv.get(ImageValues.HUE));      // the picture itself: Settings.Global alone changes nothing
        assertEquals(-4, (int) global.get(ImageValues.HUE));
        assertEquals(List.of("tv g_video__vid_hue=-4", "g g_video__vid_hue=-4"), writes);
        ImageValues.Param shp = ImageValues.IMAGE_PARAMS[4];
        assertEquals(20, s.sliderStep(shp, 20, 1));            // at the end: no write
        assertEquals(2, writes.size());
        s.sliderStep(ImageValues.GAINS[0], s.sliderStart(ImageValues.GAINS[0]), 1);
        assertEquals(13, (int) tv.get(ImageValues.GAIN_R));
        tv.put(ImageValues.GAIN_B, 150);                       // out of range shows clamped
        assertEquals(200, s.sliderStart(ImageValues.GAINS[2]));
        assertTrue(s.undo());
        assertNull(global.get(ImageValues.HUE));
        assertEquals(-3, (int) tv.get(ImageValues.HUE));
        assertEquals(12, (int) tv.get(ImageValues.GAIN_R));
    }

    @Test
    public void aSliderTheChipRefusesStaysWhereItIs() {
        ImageValues.Param sat = ImageValues.IMAGE_PARAMS[2];
        int p = s.sliderStart(sat);
        tvBroken = true;
        assertEquals(p, s.sliderStep(sat, p, 1));
        assertTrue(writes.isEmpty());                          // Settings never says what the picture does not show
    }

    /** The chip goes to Customized by itself when a value of a preset is changed: the game flag must follow. */
    @Test
    public void aSliderThatLeavesGameModeClearsTheGameFlag() {
        s.chooseMode(ImageValues.MODE_GAME);
        chipLeavesPreset = true;
        s.sliderStep(ImageValues.IMAGE_PARAMS[2], 52, 1);
        assertEquals(0, (int) tv.get(ImageValues.PICTURE_MODE));
        assertEquals(0, (int) global.get(ImageValues.GAME_MODE));
        writes.clear();
        s.sliderStep(ImageValues.IMAGE_PARAMS[2], 53, 1);      // already Customized: the slider's two writes only
        assertEquals(2, writes.size());
    }

    @Test
    public void advancedOpenRewritesColourTemperature() {
        s.openAdvanced();
        assertEquals(1, (int) tv.get(ImageValues.CLR_TEMP));
        assertEquals(List.of("tv g_video__clr_temp=1"), writes);
        assertTrue(logs.get(0).contains("write-on-open: VAVA AdvanceFragment"));
        global.remove(ImageValues.NEW_CLR_TEMP);
        s.openAdvanced();
        assertEquals(2, (int) tv.get(ImageValues.CLR_TEMP));    // default 2
        assertTrue(s.undo());
        assertEquals(1, (int) tv.get(ImageValues.CLR_TEMP));
    }

    @Test
    public void memcOpenRewritesTheLevel() {
        s.openMemc();
        assertEquals(List.of("tv g_video__vid_mjc_effect=3"), writes);
        assertTrue(s.chooseMemc(1));
        assertEquals(1, (int) tv.get(ImageValues.MJC));
        assertTrue(s.undo());
        assertEquals(3, (int) tv.get(ImageValues.MJC));
    }

    @Test
    public void dynamicContrastSwitch() {
        assertTrue(s.dynamicContrast());
        s.setDynamicContrast(false);
        assertEquals(0, (int) tv.get(ImageValues.LUMA));
        assertEquals(0, (int) global.get(ImageValues.DYNAMIC_CONTRAST));
        s.setDynamicContrast(true);
        assertEquals(2, (int) tv.get(ImageValues.LUMA));
        assertEquals(0, (int) tv.get(ImageValues.MAXVIVID));
        assertTrue(s.undo());
        assertEquals(1, (int) tv.get(ImageValues.LUMA));         // original, outside VAVA's values: restore path
        assertEquals(1, (int) tv.get(ImageValues.MAXVIVID));
        assertTrue(writes.contains("tv g_video__vid_luma=1 r"));
    }

    @Test
    public void colourTemperature() {
        tv.put(ImageValues.CLR_TEMP, 0);
        s.openColorTemp();
        assertEquals(0, (int) global.get(ImageValues.NEW_CLR_TEMP));
        assertTrue(s.chooseColorTemp(3));
        assertEquals(3, (int) tv.get(ImageValues.CLR_TEMP));
        assertEquals(3, s.colorTemp());
        assertTrue(s.undo());
        assertEquals(1, (int) global.get(ImageValues.NEW_CLR_TEMP));
        assertEquals(0, (int) tv.get(ImageValues.CLR_TEMP));
    }

    @Test
    public void resetsInVavasOrder() {
        s.resetImageSettings();
        assertEquals("tv g_video__picture_mode=7", writes.get(0));
        assertEquals("g tv_picture_video_game_mode=0", writes.get(1));
        assertEquals("tv g_video__brightness=50", writes.get(2));
        assertEquals("tv g_video__vid_hue=-3", writes.get(5));
        assertEquals("tv g_video__picture_mode=7", writes.get(7));
        writes.clear();
        s.resetAdvance();
        assertEquals(List.of("tv g_video__vid_mjc_effect=2", "g dynamic_contrast=1", "tv g_video__vid_luma=2",
                "g new_g_video__clr_temp=2", "tv g_video__clr_gain_r=0", "tv g_video__clr_gain_g=0", "tv g_video__clr_gain_b=0",
                "tv g_video__clr_temp=2"), writes);
        assertFalse(ImageSession.bypass());
        assertTrue(s.undo());
        assertEquals(9, (int) tv.get(ImageValues.PICTURE_MODE));
        assertEquals(12, (int) tv.get(ImageValues.GAIN_R));
        assertEquals(1, (int) tv.get(ImageValues.CLR_TEMP));
        assertEquals(3, (int) tv.get(ImageValues.MJC));
        assertEquals(1, (int) global.get(ImageValues.NEW_CLR_TEMP));
    }

    @Test
    public void resetAdvanceKeepsBypassInStandardWithLightModelZero() {
        tv.put(ImageValues.PICTURE_MODE, 7);
        global.put(ImageValues.LIGHT_MODEL, 0);
        s.resetAdvance();
        assertTrue(ImageSession.bypass());
        assertEquals(1, (int) tv.get(ImageValues.CLR_TEMP));     // not written in that case
    }

    @Test
    public void undoWithNothingWrittenIsOk() {
        assertTrue(s.undo());
        assertTrue(writes.isEmpty());
        assertTrue(s.status().contains("tv.picture_mode=9"));
    }

    // HDMI menu (plan 2026-12-18 Task 2): the CEC switch writes VAVA's three Global keys, LiveTV's default off.
    @Test public void cecDefaultsOffWhenUnset() { assertFalse(s.cec()); }

    @Test public void setCecWritesThreeKeysAndUndoes() {
        assertTrue(s.setCec(true));
        assertEquals(Integer.valueOf(1), global.get("hdmi_control_keyevent"));
        assertEquals(Integer.valueOf(1), global.get("hdmi_control_auto_wakeup_enabled"));
        assertEquals(Integer.valueOf(1), global.get("hdmi_control_auto_device_off_enabled"));
        assertTrue(s.cec());
        assertTrue(s.undo());
        assertNull(global.get("hdmi_control_keyevent"));      // was unset: removed again
        assertNull(global.get("hdmi_control_auto_wakeup_enabled"));
        assertNull(global.get("hdmi_control_auto_device_off_enabled"));
    }

    @Test public void setCecOffWritesZerosInVavaOrder() {
        global.put("hdmi_control_keyevent", 1);
        assertTrue(s.cec());
        assertTrue(s.setCec(false));
        assertEquals(List.of("g hdmi_control_keyevent=0", "g hdmi_control_auto_wakeup_enabled=0",
                "g hdmi_control_auto_device_off_enabled=0"), writes);
        assertFalse(s.cec());
    }

    @Test public void setCecStopsAtFirstFailure() {
        failPut.add("hdmi_control_keyevent");
        assertFalse(s.setCec(true));
        assertNull(global.get("hdmi_control_auto_wakeup_enabled"));
        assertNull(global.get("hdmi_control_auto_device_off_enabled"));
    }

    // Review minor (2026-12-18): LiveTV tests hdmi_control_keyevent with if-nez, so any non-zero value is on.
    @Test public void cecAnyNonZeroIsOn() {
        global.put("hdmi_control_keyevent", 2);
        assertTrue(s.cec());
        global.put("hdmi_control_keyevent", -1);
        assertTrue(s.cec());
        global.put("hdmi_control_keyevent", 0);
        assertFalse(s.cec());
    }

    // Task 9: the aspect ratio. TvConfig first, the Global only after the TvConfig read-back; undo puts both back.
    @Test public void chooseAspectWritesTvThenGlobal() {
        tv.put(ImageValues.PICTURE_FORMAT, 10);
        global.put(ImageValues.PICTURE_FORMAT_GLOBAL, 10);
        assertTrue(s.chooseAspect(8));
        assertEquals(List.of("tv g_fusion_picture__pictrue_format=8", "g picture_format=8"), writes);
        assertEquals(List.of("tv:g_fusion_picture__pictrue_format", "global:picture_format"), s.written());
        assertTrue(s.undo());
        assertEquals(List.of("tv g_fusion_picture__pictrue_format=8", "g picture_format=8", "g picture_format=10",
                "tv g_fusion_picture__pictrue_format=10 r"), writes);
        assertEquals(Integer.valueOf(10), tv.get(ImageValues.PICTURE_FORMAT));
        assertEquals(Integer.valueOf(10), global.get(ImageValues.PICTURE_FORMAT_GLOBAL));
    }

    @Test public void chooseAspectUndoRemovesAGlobalThatWasUnset() {
        tv.put(ImageValues.PICTURE_FORMAT, 7);
        assertTrue(s.chooseAspect(9));
        assertTrue(s.undo());
        assertNull(global.get(ImageValues.PICTURE_FORMAT_GLOBAL));
        assertEquals(Integer.valueOf(7), tv.get(ImageValues.PICTURE_FORMAT));
    }

    @Test public void chooseAspectTvFailWritesNoGlobal() {
        tv.put(ImageValues.PICTURE_FORMAT, 10);
        tvBroken = true;          // the value before cannot be read: refused, nothing sent
        assertFalse(s.chooseAspect(8));
        assertTrue(writes.isEmpty());
        assertNull(global.get(ImageValues.PICTURE_FORMAT_GLOBAL));
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("write global picture_format=8 result=skipped")));
    }

    @Test public void chooseAspectReadBackMismatchWritesNoGlobal() {
        ImageSession bad = new ImageSession(new ImageSession.Backend() {
            @Override public Integer tvGet(String key) { return tv.get(key); }
            @Override public boolean tvSet(String key, int value, boolean restore) { writes.add("tv " + key + "=" + value); return true; }
            @Override public Integer globalGet(String key) { return global.get(key); }
            @Override public boolean globalPut(String key, Integer value) { writes.add("g " + key + "=" + value); return true; }
        }, logs::add);
        tv.put(ImageValues.PICTURE_FORMAT, 10);     // the set does not stick: read back 10
        assertFalse(bad.chooseAspect(8));
        assertEquals(List.of("tv g_fusion_picture__pictrue_format=8"), writes);
    }

    @Test public void chooseAspectRefusesOtherValues() {
        tv.put(ImageValues.PICTURE_FORMAT, 10);
        for (int v : new int[] {0, 2, 11}) assertFalse(s.chooseAspect(v));
        assertTrue(writes.isEmpty());
    }

    @Test public void statusShowsTheAspectKeys() {
        tv.put(ImageValues.PICTURE_FORMAT, 10);
        global.put(ImageValues.PICTURE_FORMAT_GLOBAL, 10);
        String st = s.status();
        assertTrue(st, st.contains(" tv.pictrue_format=10"));
        assertTrue(st, st.contains(" tv.screen_mode=null"));
        assertTrue(st, st.contains(" g.picture_format=10"));
    }

    // Task 10: HDR. TvConfig g_video__vid_hdr first, Global hdr_enabled only after the TvConfig read-back; undo both.
    @Test public void setHdrWritesTvThenGlobalAndUndoes() {
        tv.put(ImageValues.HDR, 0);
        global.put(ImageValues.HDR_ENABLED, 0);
        assertTrue(s.setHdr(true));
        assertEquals(List.of("tv g_video__vid_hdr=1", "g hdr_enabled=1"), writes);
        assertEquals(List.of("tv:g_video__vid_hdr", "global:hdr_enabled"), s.written());
        assertTrue(s.undo());
        assertEquals(List.of("tv g_video__vid_hdr=1", "g hdr_enabled=1", "g hdr_enabled=0", "tv g_video__vid_hdr=0 r"), writes);
        assertEquals(Integer.valueOf(0), tv.get(ImageValues.HDR));
        assertEquals(Integer.valueOf(0), global.get(ImageValues.HDR_ENABLED));
    }

    @Test public void setHdrOffWritesZero() {
        tv.put(ImageValues.HDR, 1);
        global.put(ImageValues.HDR_ENABLED, 1);
        assertTrue(s.setHdr(false));
        assertEquals(List.of("tv g_video__vid_hdr=0", "g hdr_enabled=0"), writes);
    }

    @Test public void setHdrUndoRemovesAGlobalThatWasUnset() {
        tv.put(ImageValues.HDR, 0);
        assertTrue(s.setHdr(true));
        assertTrue(s.undo());
        assertNull(global.get(ImageValues.HDR_ENABLED));
        assertEquals(Integer.valueOf(0), tv.get(ImageValues.HDR));
    }

    @Test public void setHdrTvFailWritesNoGlobal() {
        tv.put(ImageValues.HDR, 0);
        tvBroken = true;          // the value before cannot be read: refused, nothing sent
        assertFalse(s.setHdr(true));
        assertTrue(writes.isEmpty());
        assertNull(global.get(ImageValues.HDR_ENABLED));
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("write global hdr_enabled=1 result=skipped")));
    }

    @Test public void setHdrReadBackMismatchWritesNoGlobal() {
        ImageSession bad = new ImageSession(new ImageSession.Backend() {
            @Override public Integer tvGet(String key) { return tv.get(key); }
            @Override public boolean tvSet(String key, int value, boolean restore) { writes.add("tv " + key + "=" + value); return true; }
            @Override public Integer globalGet(String key) { return global.get(key); }
            @Override public boolean globalPut(String key, Integer value) { writes.add("g " + key + "=" + value); return true; }
        }, logs::add);
        tv.put(ImageValues.HDR, 0);     // the set does not stick: read back 0
        assertFalse(bad.setHdr(true));
        assertEquals(List.of("tv g_video__vid_hdr=1"), writes);
    }

    @Test public void statusShowsTheHdrKeys() {
        tv.put(ImageValues.HDR, 1);
        global.put(ImageValues.HDR_ENABLED, 1);
        String st = s.status();
        assertTrue(st, st.contains(" tv.vid_hdr=1"));
        assertTrue(st, st.contains(" g.hdr_enabled=1"));
    }

    // Task 11: HDMI 2.0. TvConfig g_fusion_picture__hdmi_edid_version first, Global tv_input_hdmi_edid_version only after
    // the TvConfig read-back (compat HdmiBridge then finds TvConfig "already" set); undo both, newest first.
    @Test public void setEdidWritesTvThenGlobalAndUndoes() {
        tv.put(ImageValues.EDID, 0);
        global.put(ImageValues.EDID_GLOBAL, 0);
        assertTrue(s.setEdid(true));
        assertEquals(List.of("tv g_fusion_picture__hdmi_edid_version=1", "g tv_input_hdmi_edid_version=1"), writes);
        assertEquals(List.of("tv:g_fusion_picture__hdmi_edid_version", "global:tv_input_hdmi_edid_version"), s.written());
        assertTrue(s.undo());
        assertEquals(List.of("tv g_fusion_picture__hdmi_edid_version=1", "g tv_input_hdmi_edid_version=1",
                "g tv_input_hdmi_edid_version=0", "tv g_fusion_picture__hdmi_edid_version=0 r"), writes);
        assertEquals(Integer.valueOf(0), tv.get(ImageValues.EDID));
        assertEquals(Integer.valueOf(0), global.get(ImageValues.EDID_GLOBAL));
    }

    @Test public void setEdidOffWritesZero() {
        tv.put(ImageValues.EDID, 1);
        global.put(ImageValues.EDID_GLOBAL, 1);
        assertTrue(s.setEdid(false));
        assertEquals(List.of("tv g_fusion_picture__hdmi_edid_version=0", "g tv_input_hdmi_edid_version=0"), writes);
    }

    @Test public void setEdidUndoRemovesAGlobalThatWasUnset() {
        tv.put(ImageValues.EDID, 0);
        assertTrue(s.setEdid(true));
        assertTrue(s.undo());
        assertNull(global.get(ImageValues.EDID_GLOBAL));
        assertEquals(Integer.valueOf(0), tv.get(ImageValues.EDID));
    }

    @Test public void setEdidTvFailWritesNoGlobal() {
        tv.put(ImageValues.EDID, 0);
        tvBroken = true;
        assertFalse(s.setEdid(true));
        assertTrue(writes.isEmpty());
        assertNull(global.get(ImageValues.EDID_GLOBAL));
        // TvConfig unreadable: one refusal line that names the Global as not written (fix round 1, Minor 3)
        assertTrue(logs.toString(), logs.stream().anyMatch(l -> l.startsWith("write tv g_fusion_picture__hdmi_edid_version=1 result=refused")
                && l.contains("tv_input_hdmi_edid_version not written either")));
        assertFalse(logs.toString(), logs.stream().anyMatch(l -> l.contains("did not read back (hdmi menu edid)")));
    }

    @Test public void setEdidReadBackMismatchWritesNoGlobal() {
        ImageSession bad = new ImageSession(new ImageSession.Backend() {
            @Override public Integer tvGet(String key) { return tv.get(key); }
            @Override public boolean tvSet(String key, int value, boolean restore) { writes.add("tv " + key + "=" + value); return true; }
            @Override public Integer globalGet(String key) { return global.get(key); }
            @Override public boolean globalPut(String key, Integer value) { writes.add("g " + key + "=" + value); return true; }
        }, logs::add);
        tv.put(ImageValues.EDID, 0);
        assertFalse(bad.setEdid(true));
        assertEquals(List.of("tv g_fusion_picture__hdmi_edid_version=1"), writes);
    }

    @Test public void setEdidRefusedFromAuto() {      // TvConfig 2 (auto, not VAVA's): nothing written, undo has nothing
        tv.put(ImageValues.EDID, 2);
        assertFalse(s.setEdid(false));
        assertTrue(writes.isEmpty());
        assertTrue(s.written().isEmpty());
        List<String> edid = logs.stream().filter(l -> l.contains("(hdmi menu edid)")).collect(java.util.stream.Collectors.toList());
        assertEquals(edid.toString(), 1, edid.size());       // one refusal line, no "did not read back"
        assertTrue(edid.get(0), edid.get(0).contains("result=refused: the value now is 2"));
    }

    @Test public void statusShowsTheEdidKeys() {
        tv.put(ImageValues.EDID, 1);
        global.put(ImageValues.EDID_GLOBAL, 1);
        String st = s.status();
        assertTrue(st, st.contains(" tv.hdmi_edid_version=1"));
        assertTrue(st, st.contains(" g.tv_input_hdmi_edid_version=1"));
    }

    // Task 12: 3D. TvConfig g_video__vid_3d_mode first (THREE_D_TV), Global tv_picture_advance_video_3d_mode (THREE_D_VAVA)
    // only after the TvConfig read-back; 3D Sync Invert writes TvConfig g_video__vid_3d_lr_switch only.
    @Test public void choose3dWritesTvThenVavaGlobal() {
        tv.put(ImageValues.VID_3D, 0);
        assertTrue(s.choose3d(1));
        assertEquals(List.of("tv g_video__vid_3d_mode=4", "g tv_picture_advance_video_3d_mode=4"), writes);
        assertEquals(List.of("tv:g_video__vid_3d_mode", "global:tv_picture_advance_video_3d_mode"), s.written());
        assertTrue(s.undo());
        assertEquals(List.of("tv g_video__vid_3d_mode=4", "g tv_picture_advance_video_3d_mode=4",
                "g tv_picture_advance_video_3d_mode=null", "tv g_video__vid_3d_mode=0 r"), writes);
        assertEquals(Integer.valueOf(0), tv.get(ImageValues.VID_3D));
        assertNull(global.get(ImageValues.THREE_D_GLOBAL));
    }

    @Test public void onlyThe3dKeysUseVideoInfo() {
        assertEquals(6, ImageValues.videoInfoType(ImageValues.VID_3D));
        assertEquals(8, ImageValues.videoInfoType(ImageValues.VID_3D_LR));
        for (String k : new String[] {ImageValues.PICTURE_MODE, ImageValues.LUMA, ImageValues.MJC, ImageValues.HDR, null})
            assertEquals(-1, ImageValues.videoInfoType(k));
        assertEquals(0, ImageValues.videoInfoShown(ImageValues.VID_3D, 1));     // automatic = VAVA's Off
        assertEquals(4, ImageValues.videoInfoShown(ImageValues.VID_3D, 4));
        assertEquals(1, ImageValues.videoInfoShown(ImageValues.VID_3D_LR, 1));  // the switch: on stays on
    }

    @Test public void choose3dEveryChoiceMapsBothTables() {
        for (int i = 0; i < 5; i++) {
            tv.put(ImageValues.VID_3D, 0);
            global.put(ImageValues.THREE_D_GLOBAL, 0);
            writes.clear();
            ImageSession t = new ImageSession(backend, logs::add);
            assertTrue("" + i, t.choose3d(i));
            assertEquals(List.of("tv g_video__vid_3d_mode=" + HdmiMenu.THREE_D_TV[i],
                    "g tv_picture_advance_video_3d_mode=" + HdmiMenu.THREE_D_VAVA[i]), writes);
        }
    }

    @Test public void choose3dBadIndexRefused() {
        tv.put(ImageValues.VID_3D, 0);
        assertFalse(s.choose3d(-1));
        assertFalse(s.choose3d(5));
        assertTrue(writes.isEmpty());
        assertTrue(s.written().isEmpty());
    }

    @Test public void choose3dRefusedFromAnotherMtkMode() {    // 1 = auto, not one of VAVA's: nothing written
        tv.put(ImageValues.VID_3D, 1);
        assertFalse(s.choose3d(0));
        assertTrue(writes.isEmpty());
        assertTrue(s.written().isEmpty());
        List<String> l = logs.stream().filter(x -> x.contains("(hdmi menu 3d)")).collect(java.util.stream.Collectors.toList());
        assertEquals(l.toString(), 1, l.size());
        assertTrue(l.get(0), l.get(0).contains("result=refused: the value now is 1"));
        assertTrue(l.get(0), l.get(0).contains("tv_picture_advance_video_3d_mode not written either"));
    }

    @Test public void choose3dTvFailWritesNoGlobal() {
        tv.put(ImageValues.VID_3D, 0);
        tvBroken = true;
        assertFalse(s.choose3d(1));
        assertTrue(writes.isEmpty());
        assertNull(global.get(ImageValues.THREE_D_GLOBAL));
    }

    @Test public void choose3dReadBackMismatchWritesNoGlobal() {
        ImageSession bad = new ImageSession(new ImageSession.Backend() {
            @Override public Integer tvGet(String key) { return tv.get(key); }
            @Override public boolean tvSet(String key, int value, boolean restore) { writes.add("tv " + key + "=" + value); return true; }
            @Override public Integer globalGet(String key) { return global.get(key); }
            @Override public boolean globalPut(String key, Integer value) { writes.add("g " + key + "=" + value); return true; }
        }, logs::add);
        tv.put(ImageValues.VID_3D, 0);
        assertFalse(bad.choose3d(1));
        assertEquals(List.of("tv g_video__vid_3d_mode=4"), writes);
        assertTrue(logs.toString(), logs.stream().anyMatch(l -> l.startsWith("write global tv_picture_advance_video_3d_mode=4 result=skipped")));
    }

    @Test public void set3dSyncTvOnly() {
        tv.put(ImageValues.VID_3D, 4);
        tv.put(ImageValues.VID_3D_LR, 0);
        assertTrue(s.set3dSync(true));
        assertEquals(List.of("tv g_video__vid_3d_lr_switch=1"), writes);
        assertEquals(List.of("tv:g_video__vid_3d_lr_switch"), s.written());
        assertTrue(global.isEmpty() || !global.containsKey(ImageValues.THREE_D_GLOBAL));
        assertTrue(s.undo());
        assertEquals(List.of("tv g_video__vid_3d_lr_switch=1", "tv g_video__vid_3d_lr_switch=0 r"), writes);
    }

    @Test public void set3dSyncRefusedWith3dOff() {
        tv.put(ImageValues.VID_3D, 0);
        tv.put(ImageValues.VID_3D_LR, 0);
        assertFalse(s.set3dSync(true));
        assertTrue(writes.isEmpty());
        assertTrue(s.written().isEmpty());
    }

    @Test public void set3dSyncRefusedFromAnUnknownValue() {
        tv.put(ImageValues.VID_3D, 4);
        tv.put(ImageValues.VID_3D_LR, 2);
        assertFalse(s.set3dSync(false));
        assertTrue(writes.isEmpty());
        tv.remove(ImageValues.VID_3D_LR);                       // unread
        assertFalse(s.set3dSync(true));
        assertTrue(writes.isEmpty());
    }

    @Test public void statusShowsThe3dKeys() {
        tv.put(ImageValues.VID_3D, 4);
        tv.put(ImageValues.VID_3D_LR, 1);
        global.put(ImageValues.THREE_D_GLOBAL, 4);
        String st = s.status();
        assertTrue(st, st.contains(" tv.vid_3d_mode=4"));
        assertTrue(st, st.contains(" tv.vid_3d_lr_switch=1"));
        assertTrue(st, st.contains(" g.tv_picture_advance_video_3d_mode=4"));
    }
}
