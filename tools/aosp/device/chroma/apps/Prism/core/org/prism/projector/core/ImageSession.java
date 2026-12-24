package org.prism.projector.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The writes of VAVA's Image menu, in VAVA's order, with an undo to the values read before the first write of each
 * key. Plain Java (the app gives a {@link Backend} over TvConfig and Settings.Global); ImageSessionTest covers it.
 *
 * <p>Every write is checked against {@link ImageValues}' allow-lists, read back and logged as
 * {@code write tv KEY=V result=...} or {@code write global KEY=V result=...}. The originals are recorded
 * lazily, just before the first write of a key (the write-on-open steps VAVA makes are recorded too), and
 * {@link #undo()} writes them back newest first.
 *
 * <p>VAVA keeps one flag across its screens, {@code SettingKey.is_bypass} (static, false at start): it is
 * kept here in a static as well, for the whole process.
 */
public final class ImageSession {
    /** TvConfig and Settings.Global. {@code null} = could not be read / no value. */
    public interface Backend {
        Integer tvGet(String key);

        /** Writes a TvConfig value; {@code restore} = the undo of the value first read (not one of VAVA's values). */
        boolean tvSet(String key, int value, boolean restore);

        Integer globalGet(String key);

        /** {@code value} null removes the value (the undo of a key that had none). */
        boolean globalPut(String key, Integer value);
    }

    public interface Log {
        void line(String text);
    }

    private static boolean bypass;      // VAVA SettingKey.is_bypass

    private final Backend b;
    private final Log log;
    /** key ("tv:" or "global:" + name) -> value before the first write (null = global had none); insertion order. */
    private final Map<String, Integer> originals = new LinkedHashMap<>();
    private final boolean bypassAtStart;

    public ImageSession(Backend b, Log log) {
        this.b = b;
        this.log = log;
        this.bypassAtStart = bypass;
    }

    public static boolean bypass() {
        return bypass;
    }

    /** Tests only: VAVA's start value. */
    static void resetBypassForTest() {
        bypass = false;
    }

    // -----------------------------------------------------------------------------------------------------------
    // reads
    // -----------------------------------------------------------------------------------------------------------

    /** A TvConfig value, or null when unreadable or not on the read list. */
    public Integer tv(String key) {
        if (!ImageValues.tvReadable(key)) return null;
        return b.tvGet(key);
    }

    /** VAVA's getTvConfigInt as used in a test: the value, or {@code def} when unreadable. */
    public int tvOr(String key, int def) {
        Integer v = tv(key);
        return v == null ? def : v;
    }

    /** VAVA's Settings.Global.getInt(key, def). */
    public int global(String key, int def) {
        if (!ImageValues.globalReadable(key)) return def;
        Integer v = b.globalGet(key);
        return v == null ? def : v;
    }

    // -----------------------------------------------------------------------------------------------------------
    // checked writes
    // -----------------------------------------------------------------------------------------------------------

    /** One TvConfig write: refused when not allowed or when the value before it cannot be read; read back. */
    public boolean setTv(String key, int v, String why) {
        String tag = why == null ? "" : " (" + why + ")";
        if (!ImageValues.tvWriteAllowed(key, v)) {
            log.line("write tv " + key + "=" + v + " result=refused: not on the allow-list" + tag);
            return false;
        }
        String k = "tv:" + key;
        if (!originals.containsKey(k)) {
            Integer before = b.tvGet(key);
            if (before == null) {
                log.line("write tv " + key + "=" + v + " result=refused: the value before cannot be read" + tag);
                return false;
            }
            originals.put(k, before);
        }
        boolean sent = b.tvSet(key, v, false);
        Integer back = b.tvGet(key);
        boolean ok = sent && back != null && back == v;
        log.line("write tv " + key + "=" + v + " result=" + (ok ? "ok" : sent ? "failed: read back " + back : "failed: not sent")
                + " read=" + back + tag);
        return ok;
    }

    /** One Settings.Global write: refused when not allowed; the value before is recorded (null = none); read back. */
    public boolean putGlobal(String key, int v, String why) {
        String tag = why == null ? "" : " (" + why + ")";
        if (!ImageValues.globalWriteAllowed(key, v)) {
            log.line("write global " + key + "=" + v + " result=refused: not on the allow-list" + tag);
            return false;
        }
        String k = "global:" + key;
        if (!originals.containsKey(k)) originals.put(k, b.globalGet(key));
        boolean sent = b.globalPut(key, v);
        Integer back = b.globalGet(key);
        boolean ok = sent && back != null && back == v;
        log.line("write global " + key + "=" + v + " result=" + (ok ? "ok" : sent ? "failed: read back " + back : "failed: not stored")
                + " read=" + back + tag);
        return ok;
    }

    /** Keys written so far (tests and the status line). */
    public List<String> written() {
        return new ArrayList<>(originals.keySet());
    }

    /**
     * Writes every recorded original back, newest first (TvConfig through the backend's restore path, Settings.Global
     * as it was, removed when it had no value), puts VAVA's bypass flag back, then forgets them. True when every value
     * read back equal.
     */
    public boolean undo() {
        List<String> keys = new ArrayList<>(originals.keySet());
        log.line("image undo: " + keys.size() + " value(s) to put back");
        boolean all = true;
        for (int i = keys.size() - 1; i >= 0; i--) {
            String k = keys.get(i);
            Integer v = originals.get(k);
            if (k.startsWith("tv:")) {
                String key = k.substring(3);
                boolean sent = b.tvSet(key, v, true);
                Integer back = b.tvGet(key);
                boolean ok = sent && back != null && back.equals(v);
                all &= ok;
                log.line("write tv " + key + "=" + v + " result=" + (ok ? "ok" : "failed: read back " + back) + " read=" + back + " (undo)");
            } else {
                String key = k.substring(7);
                boolean sent = b.globalPut(key, v);
                Integer back = b.globalGet(key);
                boolean ok = sent && (v == null ? back == null : v.equals(back));
                all &= ok;
                log.line("write global " + key + "=" + v + " result=" + (ok ? "ok" : "failed: read back " + back) + " read=" + back + " (undo)");
            }
        }
        originals.clear();
        bypass = bypassAtStart;
        log.line("image undo done " + (all ? "ok" : "FAILED") + " bypass=" + bypass);
        return all;
    }

    // -----------------------------------------------------------------------------------------------------------
    // VAVA's steps
    // -----------------------------------------------------------------------------------------------------------

    /** BaseFragment.checkByPass, after a picture mode or colour temperature change. */
    public void checkByPass() {
        int mode = tvOr(ImageValues.PICTURE_MODE, -1);
        putGlobal(ImageValues.GAME_MODE, mode == ImageValues.MODE_GAME ? 1 : 0, "checkByPass");
        if (mode == ImageValues.MODE_STANDARD && global(ImageValues.LIGHT_MODEL, 1) == 0
                && (tvOr(ImageValues.CLR_TEMP, -1) == 2 || global(ImageValues.NEW_CLR_TEMP, 0) == 2)) {
            bypass = true;
            setTv(ImageValues.GAIN_R, 0, "bypass");
            setTv(ImageValues.GAIN_G, 0, "bypass");
            setTv(ImageValues.GAIN_B, 0, "bypass");
        } else {
            bypass = false;
        }
    }

    /** ImageSchema bar, OK on a mode: the mode, then checkByPass. */
    public boolean chooseMode(int mode) {
        boolean ok = setTv(ImageValues.PICTURE_MODE, mode, "image mode");
        checkByPass();
        return ok;
    }

    /** The slider's start: TvConfig value + offset, kept in 0..max (unreadable: 0 + offset). */
    public int sliderStart(ImageValues.Param p) {
        return ImageValues.clampProgress(p, tvOr(p.key, 0) + p.offset);
    }

    /**
     * Left (-1) or Right (+1) on a slider at {@code progress}: the new progress in 0..max. progress - offset goes to
     * TvConfig (the picture), then to Settings.Global as VAVA's sliders do; clears the bypass flag as VAVA's
     * onProgressChanged. At the end of the range nothing is written; a value the chip does not take leaves the slider
     * where it is. In a preset the chip goes to Customized by itself (measured 2026-12-24: the preset keeps its own
     * values, so Reset still finds them), and the game flag follows the mode.
     */
    public int sliderStep(ImageValues.Param p, int progress, int dir) {
        int next = ImageValues.clampProgress(p, progress + (dir > 0 ? 1 : -1));
        if (next == progress) return progress;
        int mode = tvOr(ImageValues.PICTURE_MODE, -1);
        if (!setTv(p.key, next - p.offset, "slider")) return progress;
        bypass = false;
        putGlobal(p.key, next - p.offset, "slider");
        if (tvOr(ImageValues.PICTURE_MODE, -1) != mode) checkByPass();
        return next;
    }

    /** AdvanceFragment opening: unless bypass, TvConfig clr_temp = Settings new_g_video__clr_temp (default 2). */
    public void openAdvanced() {
        if (bypass) {
            log.line("image advanced opened: bypass, no write-on-open");
            return;
        }
        setTv(ImageValues.CLR_TEMP, global(ImageValues.NEW_CLR_TEMP, 2), "write-on-open: VAVA AdvanceFragment");
    }

    /** Dynamic contrast switch state: TvConfig vid_luma != 0. */
    public boolean dynamicContrast() {
        return tvOr(ImageValues.LUMA, 0) != 0;
    }

    /** The switch turned on or off. */
    public void setDynamicContrast(boolean on) {
        if (on) {
            putGlobal(ImageValues.DYNAMIC_CONTRAST, 1, "dynamic contrast");
            setTv(ImageValues.LUMA, 2, "dynamic contrast");
            setTv(ImageValues.MAXVIVID, 0, "dynamic contrast");
        } else {
            putGlobal(ImageValues.DYNAMIC_CONTRAST, 0, "dynamic contrast");
            setTv(ImageValues.LUMA, 0, "dynamic contrast");
        }
    }

    /** MEMC level shown (VAVA reads it from the display ini; here TvConfig vid_mjc_effect), -1 when unreadable. */
    public int memc() {
        return tvOr(ImageValues.MJC, -1);
    }

    /** MPCBottomFragment opening: VAVA writes the current level again (here its TvConfig part only). */
    public void openMemc() {
        int level = memc();
        if (level < 0) {
            log.line("image memc opened: level unreadable, no write-on-open");
            return;
        }
        setTv(ImageValues.MJC, level, "write-on-open: VAVA MPCBottomFragment");
    }

    public boolean chooseMemc(int level) {
        return setTv(ImageValues.MJC, level, "memc");
    }

    /** ColorTempFragment opening. */
    public void openColorTemp() {
        if (tvOr(ImageValues.CLR_TEMP, -1) == 0) putGlobal(ImageValues.NEW_CLR_TEMP, 0, "write-on-open: VAVA ColorTempFragment");
        if (bypass) putGlobal(ImageValues.NEW_CLR_TEMP, 2, "write-on-open: VAVA ColorTempFragment, bypass");
    }

    /** The colour temperature shown and checked: Settings new_g_video__clr_temp, default 2. */
    public int colorTemp() {
        return global(ImageValues.NEW_CLR_TEMP, 2);
    }

    /** CTBottomFragment, OK on an option. */
    public boolean chooseColorTemp(int v) {
        boolean ok = setTv(ImageValues.CLR_TEMP, v, "color temperature");
        ok &= putGlobal(ImageValues.NEW_CLR_TEMP, v, "color temperature");
        checkByPass();
        return ok;
    }

    /** resetImageSettings (Image > Reset, first step). */
    public void resetImageSettings() {
        setTv(ImageValues.PICTURE_MODE, ImageValues.MODE_STANDARD, "reset");
        putGlobal(ImageValues.GAME_MODE, 0, "reset");
        for (ImageValues.Param p : ImageValues.IMAGE_PARAMS) {
            Integer v = tv(p.key);
            if (v == null) log.line("write tv " + p.key + " result=skipped: unreadable (reset)");
            else setTv(p.key, v, "reset: its own value, as VAVA");
        }
        setTv(ImageValues.PICTURE_MODE, ImageValues.MODE_STANDARD, "reset");
    }

    /** resetAdvance (Advanced > Reset, and Image > Reset). The display-ini save of MEMC is not done (factory data). */
    public void resetAdvance() {
        setTv(ImageValues.MJC, 2, "reset");
        putGlobal(ImageValues.DYNAMIC_CONTRAST, 1, "reset");
        setTv(ImageValues.LUMA, 2, "reset");
        putGlobal(ImageValues.NEW_CLR_TEMP, 2, "reset");
        setTv(ImageValues.GAIN_R, 0, "reset");
        setTv(ImageValues.GAIN_G, 0, "reset");
        setTv(ImageValues.GAIN_B, 0, "reset");
        if (tvOr(ImageValues.PICTURE_MODE, -1) == ImageValues.MODE_STANDARD && global(ImageValues.LIGHT_MODEL, 1) == 0) {
            bypass = true;
        } else {
            bypass = false;
            setTv(ImageValues.CLR_TEMP, 2, "reset");
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // HDMI menu (LiveTV's MENU panel)
    // -----------------------------------------------------------------------------------------------------------

    /** CEC Function switch state: LiveTV reads hdmi_control_keyevent with default 0 (off) and tests it with if-nez. */
    public boolean cec() {
        return global(ImageValues.CEC_KEYEVENT, 0) != 0;
    }

    /**
     * VAVA's CEC switch (QuickSetting$5): hdmi_control_keyevent, then the two AOSP keys, all 0/1, in that order.
     * Stops at the first failed write; true only when all three read back.
     */
    public boolean setCec(boolean on) {
        int v = on ? 1 : 0;
        return putGlobal(ImageValues.CEC_KEYEVENT, v, "hdmi menu cec")
                && putGlobal(ImageValues.CEC_WAKEUP, v, "hdmi menu cec")
                && putGlobal(ImageValues.CEC_DEVICE_OFF, v, "hdmi menu cec");
    }

    /**
     * The Aspect ratio list, OK on a choice ({@link HdmiMenu#ASPECT_TV}): TvConfig {@link HdmiMenu#ASPECT_KEY} first;
     * only when it reads back, Global picture_format with the same value (compat HdmiBridge then finds TvConfig
     * "already" set). A failed TvConfig write writes nothing else. Undo puts both back (newest first).
     */
    public boolean chooseAspect(int value) {
        if (!setTv(HdmiMenu.ASPECT_KEY, value, "hdmi menu aspect")) {
            log.line("write global " + ImageValues.PICTURE_FORMAT_GLOBAL + "=" + value
                    + " result=skipped: the TvConfig write did not read back (hdmi menu aspect)");
            return false;
        }
        return putGlobal(ImageValues.PICTURE_FORMAT_GLOBAL, value, "hdmi menu aspect");
    }

    /**
     * The HDR switch (VAVA's QuickSetting$6, plan Task 10): TvConfig {@link ImageValues#HDR} = 1/0 first; only when it
     * reads back, Global hdr_enabled with the same value (compat HdmiBridge only fills hdr_enabled at boot when it is
     * unset, it never mirrors it back). A failed TvConfig write writes nothing else. Undo puts both back (newest first).
     */
    public boolean setHdr(boolean on) {
        int v = on ? 1 : 0;
        if (!setTv(ImageValues.HDR, v, "hdmi menu hdr")) {
            log.line("write global " + ImageValues.HDR_ENABLED + "=" + v
                    + " result=skipped: the TvConfig write did not read back (hdmi menu hdr)");
            return false;
        }
        return putGlobal(ImageValues.HDR_ENABLED, v, "hdmi menu hdr");
    }

    /**
     * The HDMI 2.0 switch (VAVA's QuickSetting$4, plan Task 11): TvConfig {@link ImageValues#EDID} = {@link
     * HdmiMenu#edidValue} first (the source re-handshakes); only when it reads back, Global tv_input_hdmi_edid_version
     * with the same value (compat HdmiBridge then finds TvConfig "already" set). Refused, nothing written, when the
     * value now is not 0 or 1 (unread, or MediaTek's auto). A failed TvConfig write writes nothing else. Undo puts
     * both back (newest first).
     */
    public boolean setEdid(boolean on) {
        int v = HdmiMenu.edidValue(on);
        Integer now = tv(ImageValues.EDID);
        if (!HdmiMenu.edidKnown(now)) {
            log.line("write tv " + ImageValues.EDID + "=" + v + " result=refused: the value now is " + now
                    + ", not 0 or 1; " + ImageValues.EDID_GLOBAL + " not written either (hdmi menu edid)");
            return false;
        }
        if (!setTv(ImageValues.EDID, v, "hdmi menu edid")) {
            log.line("write global " + ImageValues.EDID_GLOBAL + "=" + v
                    + " result=skipped: the TvConfig write did not read back (hdmi menu edid)");
            return false;
        }
        return putGlobal(ImageValues.EDID_GLOBAL, v, "hdmi menu edid");
    }

    /**
     * The 3D list, OK on choice {@code index} (plan Task 12; VAVA's on3DOptionClick): TvConfig {@link ImageValues#VID_3D}
     * = {@link HdmiMenu#THREE_D_TV}[index] first (the picture goes black for a moment); only when it reads back, Global
     * tv_picture_advance_video_3d_mode = {@link HdmiMenu#THREE_D_VAVA}[index] (VAVA's value; compat HdmiBridge does not
     * mirror it). Refused, nothing written, for an index outside the list or when the value now is not one of VAVA's
     * five (unread, or another MTK mode). A failed TvConfig write writes nothing else. Undo puts both back (newest first).
     */
    public boolean choose3d(int index) {
        if (index < 0 || index >= HdmiMenu.THREE_D_TV.length) {
            log.line("write tv " + ImageValues.VID_3D + " result=refused: no 3D choice " + index + " (hdmi menu 3d)");
            return false;
        }
        int v = HdmiMenu.THREE_D_TV[index], g = HdmiMenu.THREE_D_VAVA[index];
        Integer now = tv(ImageValues.VID_3D);
        if (!HdmiMenu.threeDKnown(now)) {
            log.line("write tv " + ImageValues.VID_3D + "=" + v + " result=refused: the value now is " + now
                    + ", not one of VAVA's 3D choices; " + ImageValues.THREE_D_GLOBAL + " not written either (hdmi menu 3d)");
            return false;
        }
        if (!setTv(ImageValues.VID_3D, v, "hdmi menu 3d")) {
            log.line("write global " + ImageValues.THREE_D_GLOBAL + "=" + g
                    + " result=skipped: the TvConfig write did not read back (hdmi menu 3d)");
            return false;
        }
        return putGlobal(ImageValues.THREE_D_GLOBAL, g, "hdmi menu 3d");
    }

    /**
     * The 3D Sync Invert switch (plan Task 12; VAVA's setVideoInfoValue(8, v), here LiveTV's MTK menu key): TvConfig
     * {@link ImageValues#VID_3D_LR} = 1/0 only, no Global. Refused, nothing written, while 3D is off or not one of VAVA's
     * choices, or when the value now is not 0 or 1 (unread). Undo puts it back.
     */
    public boolean set3dSync(boolean on) {
        int v = on ? 1 : 0;
        Integer now = tv(ImageValues.VID_3D_LR);
        Integer mode = tv(ImageValues.VID_3D);
        if (!HdmiMenu.syncKnown(now) || HdmiMenu.threeDIndex(mode) <= 0) {
            log.line("write tv " + ImageValues.VID_3D_LR + "=" + v + " result=refused: the value now is " + now
                    + " and 3D is " + mode + " (only 0 or 1, with 3D on) (hdmi menu 3d sync)");
            return false;
        }
        return setTv(ImageValues.VID_3D_LR, v, "hdmi menu 3d sync");
    }

    /** The read-only status line. */
    public String status() {
        StringBuilder s = new StringBuilder("image");
        String[] tvKeys = {ImageValues.PICTURE_MODE, ImageValues.BRIGHTNESS, ImageValues.CONTRAST, ImageValues.SATURATION,
            ImageValues.HUE, ImageValues.SHARPNESS, ImageValues.CLR_TEMP, ImageValues.GAIN_R, ImageValues.GAIN_G,
            ImageValues.GAIN_B, ImageValues.LUMA, ImageValues.MJC};
        for (String k : tvKeys) s.append(" tv.").append(k.replace("g_video__", "")).append('=').append(tv(k));
        String[] gKeys = {ImageValues.BRIGHTNESS, ImageValues.CONTRAST, ImageValues.SATURATION, ImageValues.HUE,
            ImageValues.SHARPNESS, ImageValues.GAIN_R, ImageValues.GAIN_G, ImageValues.GAIN_B, ImageValues.NEW_CLR_TEMP,
            ImageValues.DYNAMIC_CONTRAST, ImageValues.GAME_MODE, ImageValues.LIGHT_MODEL};
        for (String k : gKeys) s.append(" g.").append(k.replace("g_video__", "")).append('=').append(b.globalGet(k));
        s.append(" tv.pictrue_format=").append(tv(ImageValues.PICTURE_FORMAT))
                .append(" tv.screen_mode=").append(tv(ImageValues.SCREEN_MODE))
                .append(" g.picture_format=").append(b.globalGet(ImageValues.PICTURE_FORMAT_GLOBAL));
        s.append(" tv.vid_hdr=").append(tv(ImageValues.HDR))
                .append(" g.hdr_enabled=").append(b.globalGet(ImageValues.HDR_ENABLED));
        s.append(" tv.hdmi_edid_version=").append(tv(ImageValues.EDID))
                .append(" g.tv_input_hdmi_edid_version=").append(b.globalGet(ImageValues.EDID_GLOBAL));
        s.append(" tv.vid_3d_mode=").append(tv(ImageValues.VID_3D))
                .append(" tv.vid_3d_lr_switch=").append(tv(ImageValues.VID_3D_LR))
                .append(" g.tv_picture_advance_video_3d_mode=").append(b.globalGet(ImageValues.THREE_D_GLOBAL));
        s.append(" bypass=").append(bypass);
        return s.toString();
    }
}
