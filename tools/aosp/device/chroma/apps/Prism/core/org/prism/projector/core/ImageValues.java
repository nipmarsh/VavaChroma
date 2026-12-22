package org.prism.projector.core;

/**
 * The values of VAVA's Image menu (GFSettings PictureFragment, ImageSettingsFragment, ImageParamFragment,
 * AdvanceFragment, MPCBottomFragment, ColorTempFragment, CTBottomFragment, RGBFragment), and the allow-lists of
 * what Prism may write. Plain Java: tools/tests/test_smc_interface.py and ImageSessionTest check it.
 *
 * <p>Two stores, as VAVA uses them: MediaTek's TvConfig (MtkTvConfig get/setConfigValue, keys {@code g_video__*})
 * and Settings.Global. VAVA's sliders write Settings.Global only (MultiSeekBarView with setSettingGlobal(true)).
 */
public final class ImageValues {
    private ImageValues() {}

    // TvConfig keys (MtkTvConfigTypeBase)
    public static final String PICTURE_MODE = "g_video__picture_mode";
    public static final String CLR_TEMP = "g_video__clr_temp";
    public static final String LUMA = "g_video__vid_luma";
    public static final String LOCAL_CONTRAST = "g_video__vid_local_contrast";
    public static final String MAXVIVID = "g_video__vid_maxvivid";
    /** MEMC level. VAVA's MtkTvFApiDisplay.setMfcLevel ends with setConfigValue(this key, level). */
    public static final String MJC = "g_video__vid_mjc_effect";
    public static final String BRIGHTNESS = "g_video__brightness";
    public static final String CONTRAST = "g_video__contrast";
    public static final String SATURATION = "g_video__vid_sat";
    public static final String HUE = "g_video__vid_hue";
    public static final String SHARPNESS = "g_video__vid_shp";
    public static final String GAIN_R = "g_video__clr_gain_r";
    public static final String GAIN_G = "g_video__clr_gain_g";
    public static final String GAIN_B = "g_video__clr_gain_b";
    /** First setup's Complete (VAVA's time zone step): the clock stops following a TV broadcast. Written as 0 only, never read. */
    public static final String TIME_SYNC = "g_time__dt_sync_with_ts";
    // HDMI menu (LiveTV's MENU panel), read only until a group-B task puts one key on the write list.
    public static final String HDR = "g_video__vid_hdr";
    /** 0 = HDMI 1.4, 1 = HDMI 2.0, 2 = auto (MtkTvConfigTypeBase ACFG_PIC_HDMI_EDID_*). */
    public static final String EDID = "g_fusion_picture__hdmi_edid_version";
    public static final String PICTURE_FORMAT = "g_fusion_picture__pictrue_format";
    public static final String SCREEN_MODE = "g_video__screen_mode";
    public static final String VID_3D = "g_video__vid_3d_mode";
    public static final String VID_3D_LR = "g_video__vid_3d_lr_switch";

    // Settings.Global keys (VAVA SettingKey)
    public static final String NEW_CLR_TEMP = "new_g_video__clr_temp";
    public static final String DYNAMIC_CONTRAST = "dynamic_contrast";
    public static final String GAME_MODE = "tv_picture_video_game_mode";
    /** Read only here (the light screen owns it): VAVA's bypass rule looks at it, default 1. */
    public static final String LIGHT_MODEL = "light_model";
    // HDMI menu Settings.Global keys (VAVA's QuickSetting / LiveTV)
    public static final String HDR_ENABLED = "hdr_enabled";
    /** LiveTV's CEC remote passthrough (dispatchKeyEvent), default 0. */
    public static final String CEC_KEYEVENT = "hdmi_control_keyevent";
    public static final String CEC_WAKEUP = "hdmi_control_auto_wakeup_enabled";
    public static final String CEC_DEVICE_OFF = "hdmi_control_auto_device_off_enabled";
    public static final String EDID_GLOBAL = "tv_input_hdmi_edid_version";
    public static final String PICTURE_FORMAT_GLOBAL = "picture_format";
    public static final String THREE_D_GLOBAL = "tv_picture_advance_video_3d_mode";
    /** Read only here (the audio screen owns it). */
    public static final String SOUND_STYLE = "sound_style";

    /** Picture modes in the order of VAVA's bar (array_image_mode_option): Standard, Film, TV, PE, Game, PC, Customized. */
    public static final int[] MODES = {7, 9, 3, 2, 10, 11, 0};
    public static final int MODE_STANDARD = 7, MODE_GAME = 10;
    /** Colour temperature options in the order of VAVA's bar: Standard, Cool, Warm, Customized. */
    public static final int[] COLOR_TEMPS = {2, 1, 3, 0};
    /** MEMC options in VAVA's order (array_memc_option): Close, Resolution, Standard, Smooth = levels 0..3. */
    public static final int[] MEMC_LEVELS = {0, 1, 2, 3};

    /** One slider of VAVA's multi seek bar: TvConfig/Settings key (same name), SeekBar max, offset (value = progress - offset). */
    public static final class Param {
        public final String key;
        public final int max;
        public final int offset;

        Param(String key, int max, int offset) {
            this.key = key;
            this.max = max;
            this.offset = offset;
        }

        public int min() {
            return -offset;
        }

        public int top() {
            return max - offset;
        }
    }

    /** ImageParamFragment's five pages: brightness, contrast, chroma (saturation), hue, definition (sharpness). */
    public static final Param[] IMAGE_PARAMS = {
        new Param(BRIGHTNESS, 100, 0), new Param(CONTRAST, 100, 0), new Param(SATURATION, 100, 0),
        new Param(HUE, 100, 50), new Param(SHARPNESS, 20, 0),
    };
    /** RGBFragment's three pages: red, green, blue gain, -100..100. */
    public static final Param[] GAINS = {new Param(GAIN_R, 200, 100), new Param(GAIN_G, 200, 100), new Param(GAIN_B, 200, 100)};

    /** VAVA's getModeName index into MODES for a picture mode value; unknown values show as Standard (VAVA's default). */
    public static int modeIndex(int mode) {
        int i = indexOf(MODES, mode);
        return i >= 0 ? i : indexOf(MODES, MODE_STANDARD);
    }

    /** VAVA's getColorTemp: index into COLOR_TEMPS; unknown values show as Standard. */
    public static int colorTempIndex(int v) {
        int i = indexOf(COLOR_TEMPS, v);
        return i >= 0 ? i : 0;
    }

    /**
     * Contrast (user 2026-12-22, replaces VAVA's on/off switch): {vid_luma, vid_local_contrast} of Standard (VAVA's,
     * the default), Dynamic and Local. Left out on purpose: none (0, 0), strong dynamic (3: hides dark scenes) and local 2
     * or 3 as separate choices (hardly any difference).
     */
    public static final int[][] CONTRASTS = {{2, 2}, {2, 0}, {0, 3}};
    public static final int CONTRAST_STANDARD = 0;

    /** Index into CONTRASTS, or -1 for another pair. */
    public static int contrastIndex(int luma, int local) {
        for (int i = 0; i < CONTRASTS.length; i++) if (CONTRASTS[i][0] == luma && CONTRASTS[i][1] == local) return i;
        return -1;
    }

    /** VAVA's getMPC: index into MEMC_LEVELS, or -1 (VAVA shows nothing for other values). */
    public static int memcIndex(int v) {
        return indexOf(MEMC_LEVELS, v);
    }

    public static int indexOf(int[] a, int v) {
        for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
        return -1;
    }

    private static Param param(String key) {
        for (Param p : IMAGE_PARAMS) if (p.key.equals(key)) return p;
        for (Param p : GAINS) if (p.key.equals(key)) return p;
        return null;
    }

    /** The sound chip's effects, on or off ({@link SurroundSession}); VAVA leaves them all off. */
    public static final String DOLBY_SOUND = "g_audio__dolby_audio_processing";
    public static final String DOLBY_SURROUND = "g_audio__dolby_surround_virtualizer";
    public static final String DTS_VIRTUAL_X = "g_audio__dts_virtual_x";
    public static final String MSTAR_SURROUND = "g_audio__aud_surround";

    /** TvConfig keys Prism reads. */
    public static boolean tvReadable(String key) {
        return key != null && (PICTURE_MODE.equals(key) || CLR_TEMP.equals(key) || LUMA.equals(key) || MAXVIVID.equals(key)
                || LOCAL_CONTRAST.equals(key)
                || MJC.equals(key) || param(key) != null || HDR.equals(key) || EDID.equals(key)
                || PICTURE_FORMAT.equals(key) || DOLBY_SOUND.equals(key) || DOLBY_SURROUND.equals(key)
                || DTS_VIRTUAL_X.equals(key) || MSTAR_SURROUND.equals(key) || SCREEN_MODE.equals(key) || VID_3D.equals(key) || VID_3D_LR.equals(key));
    }

    /**
     * TvConfig writes VAVA's Image menu makes, exactly: picture mode (one of the 7), colour temperature 0..3,
     * dynamic contrast luma 0 or 2 and maxvivid 0, MEMC 0..3, the gains 0 (reset and bypass), and the reset's
     * re-write of brightness/contrast/saturation/hue/sharpness: VAVA only writes back the value it just read, so
     * these are allowed only when {@code v} equals {@code current} (the value last read; null = refused).
     * Undo may also write back a value read in the same session (HardwareGuard checks that one separately).
     */
    public static boolean tvWriteAllowed(String key, int v, Integer current) {
        if (key == null) return false;
        if (tvRewriteOnly(key)) return current != null && current == v && tvWriteInRange(key, v);
        // HDMI menu, plan Task 9: the aspect ratio key in use (HdmiMenu.ASPECT_KEY), VAVA's six values only
        if (key.equals(HdmiMenu.ASPECT_KEY)) return HdmiMenu.aspectIndex(v) >= 0;
        switch (key) {
            case HDR: return v == 0 || v == 1;                                    // HDMI menu, plan Task 10
            case EDID: return v == 0 || v == 1;                                   // plan Task 11: 1.4 / 2.0, never 2 (auto)
            case VID_3D: return HdmiMenu.threeDKnown(v);                          // plan Task 12: VAVA's five 3D choices
            case VID_3D_LR: return v == 0 || v == 1;                              // plan Task 12: 3D Sync Invert off / on
            case PICTURE_MODE: return indexOf(MODES, v) >= 0;
            case CLR_TEMP: return v >= 0 && v <= 3;
            case LUMA: return v == 0 || v == 2;
            case LOCAL_CONTRAST: return v == 0 || v == 2 || v == 3;               // CONTRASTS
            case MAXVIVID: return v == 0;
            case MJC: return indexOf(MEMC_LEVELS, v) >= 0;
            case GAIN_R: case GAIN_G: case GAIN_B: return v == 0;
            case TIME_SYNC: return v == 0;
            case DOLBY_SOUND: case DOLBY_SURROUND: case DTS_VIRTUAL_X: case MSTAR_SURROUND:   // SurroundSession
                return v == 0 || v == 1;
            default: return false;
        }
    }

    /**
     * Keeps a TvConfig read in a session's first-read table: only the FIRST read of each key counts (the value the
     * screen found when it opened), a later read never replaces it. HardwareGuard keeps one table per Image session.
     */
    public static void tvRecordRead(java.util.Map<String, Integer> firstRead, String key, int v) {
        if (!firstRead.containsKey(key)) firstRead.put(key, v);
    }

    /**
     * The undo rule: a restore may write back only the session's first read of that key ({@code firstRead}, null =
     * never read in this session), nothing read later and nothing else.
     */
    public static boolean tvUndoAllowed(String key, int v, Integer firstRead) {
        return tvReadable(key) && firstRead != null && firstRead == v;
    }

    /** Records that {@code key} was written forward (not a restore) in this session. */
    public static void tvRecordWrite(java.util.Set<String> written, String key) {
        if (key != null) written.add(key);
    }

    /**
     * HardwareGuard's restore rule: {@link #tvUndoAllowed} and, in addition, the key was written forward in the same
     * session ({@code written}, see {@link #tvRecordWrite}). A key that was only read is never "restored".
     */
    public static boolean tvRestoreAllowed(String key, int v, Integer firstRead, java.util.Set<String> written) {
        return written != null && key != null && written.contains(key) && tvUndoAllowed(key, v, firstRead);
    }

    /** Brightness, contrast, saturation, hue, sharpness: TvConfig only rewrites the current value (VAVA's reset). */
    public static boolean tvRewriteOnly(String key) {
        return isImageParam(key);
    }

    private static boolean tvWriteInRange(String key, int v) {
        Param p = param(key);
        return p != null && v >= p.min() && v <= p.top();
    }

    private static boolean isImageParam(String key) {
        for (Param p : IMAGE_PARAMS) if (p.key.equals(key)) return true;
        return false;
    }

    /** Settings.Global writes VAVA's Image menu makes: the slider keys in their ranges, the colour temperature 0..3,
     *  dynamic contrast and the game-mode flag 0/1, the HDMI menu's CEC switch (VAVA's three keys) 0/1, its aspect
     *  ratio (picture_format, VAVA's six values), its HDR switch (hdr_enabled 0/1), its HDMI 2.0 switch
     *  (tv_input_hdmi_edid_version 0/1) and its 3D list (tv_picture_advance_video_3d_mode, VAVA's five values). */
    public static boolean globalWriteAllowed(String key, int v) {
        if (key == null) return false;
        switch (key) {
            case NEW_CLR_TEMP: return v >= 0 && v <= 3;
            case DYNAMIC_CONTRAST: case GAME_MODE: return v == 0 || v == 1;
            case CEC_KEYEVENT: case CEC_WAKEUP: case CEC_DEVICE_OFF: return v == 0 || v == 1;
            case PICTURE_FORMAT_GLOBAL: return HdmiMenu.aspectIndex(v) >= 0;     // plan Task 9, same values as TvConfig
            case HDR_ENABLED: return v == 0 || v == 1;                            // plan Task 10, VAVA's HDR switch
            case EDID_GLOBAL: return v == 0 || v == 1;                            // plan Task 11, VAVA's HDMI2.0 switch
            case THREE_D_GLOBAL: return indexOf(HdmiMenu.THREE_D_VAVA, v) >= 0;   // plan Task 12, VAVA's 3D list values
            default:
                Param p = param(key);
                return p != null && v >= p.min() && v <= p.top();
        }
    }

    /** Settings.Global keys Prism reads (the written ones, light_model and the HDMI menu's keys). */
    public static boolean globalReadable(String key) {
        return key != null && (NEW_CLR_TEMP.equals(key) || DYNAMIC_CONTRAST.equals(key) || GAME_MODE.equals(key)
                || LIGHT_MODEL.equals(key) || param(key) != null || HDR_ENABLED.equals(key) || CEC_KEYEVENT.equals(key)
                || CEC_WAKEUP.equals(key) || CEC_DEVICE_OFF.equals(key) || EDID_GLOBAL.equals(key)
                || PICTURE_FORMAT_GLOBAL.equals(key) || THREE_D_GLOBAL.equals(key) || SOUND_STYLE.equals(key));
    }

    /** {@code v} kept in 0..max (VAVA's SeekBar). */
    public static int clampProgress(Param p, int v) {
        return Math.max(0, Math.min(p.max, v));
    }
}
