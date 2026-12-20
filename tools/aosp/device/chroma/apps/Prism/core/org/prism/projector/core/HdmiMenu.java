package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The pure decisions of Prism's HDMI menu (LiveTV's MENU panel, VAVA's QuickSetting): the rows per source, the
 * group separators, the value tables, the MENU key, the title and whether a row can be chosen. Plain Java;
 * HdmiMenuTest covers it. Spec: docs/superpowers/specs/2026-12-17-prism-hdmi-menu-design.md ("Reference facts").
 *
 * <p>A row can be chosen exactly when its key is on {@link ImageValues}' write allow-list, so a group-B task
 * enables its row by adding its key there and nothing here changes.
 */
public final class HdmiMenu {
    private HdmiMenu() {}

    /** VAVA's rows (array_main_menu), in VAVA's order. */
    public enum Row { IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, THREE_D, THREE_D_SYNC, HDMI20, CEC, HDR, KEYSTONE, FOCUS, ASPECT }

    /** VAVA's 3D choices (array_3d_menu_value): Off, Left and Right, Up and Down, Frame packing, Frame sequential. */
    public static final int[] THREE_D_VAVA = {0, 4, 5, 11, 3};
    /**
     * The same choices as TvConfig g_video__vid_3d_mode values (MediaTek APP_CFG_3D_MODE_OFF, _SBS, _TAB,
     * _FRAME_PACKING, _FRAME_SEQ). Task 1 found them equal to VAVA's.
     */
    public static final int[] THREE_D_TV = {0, 4, 5, 11, 3};

    /** The aspect ratio key Prism writes (VAVA's intended target; screen mode is the Task 9 fallback). */
    public static final String ASPECT_KEY = ImageValues.PICTURE_FORMAT;
    /** 16:9, 4:3, Zoom 1, Zoom 2, 14:9, Auto (VAVA's array_scale_value). */
    public static final int[] ASPECT_TV = {10, 8, 3, 1, 9, 7};

    /** TvConfig g_fusion_picture__hdmi_edid_version: MediaTek ACFG_PIC_HDMI_EDID_2_0 = 1 (switch on), _1_4 = 0 (off);
     *  2 (_AUTO) is not one of VAVA's switch states (Task 1). */
    public static final int EDID_ON = 1;
    public static final int EDID_OFF = 0;

    /** The EDID value of the HDMI 2.0 switch state. */
    public static int edidValue(boolean on) {
        return on ? EDID_ON : EDID_OFF;
    }

    /** True when the TvConfig EDID value is one of the switch's two states (unread or auto: not offered, not written). */
    public static boolean edidKnown(Integer tv) {
        return tv != null && (tv == EDID_ON || tv == EDID_OFF);
    }

    /** True when the TvConfig 3D value is one of VAVA's five choices (unread or another MTK mode, such as auto 1 or
     *  2D to 3D 2: the row is not offered and nothing is written). */
    public static boolean threeDKnown(Integer tv) {
        return threeDIndex(tv) >= 0;
    }

    /** True when the TvConfig 3D Sync Invert value is one of LiveTV's MTK list values (0 off, 1 on; Task 1). */
    public static boolean syncKnown(Integer tv) {
        return tv != null && (tv == 0 || tv == 1);
    }

    /** LiveTV's general_last_channel: unset and 0 mean HDMI 1 (LiveTV's default); anything else as it is. */
    public static int source(Integer lastChannel) {
        return lastChannel == null || lastChannel == 0 ? InputIds.HDMI1 : lastChannel;
    }

    /** All 11 rows; on AV, HDMI 2.0 and CEC Function are hidden (user decision 2026-12-17). */
    public static List<Row> rows(int source) {
        List<Row> out = new ArrayList<>();
        for (Row r : Row.values()) {
            if (source == InputIds.AV && (r == Row.HDMI20 || r == Row.CEC)) continue;
            out.add(r);
        }
        return Collections.unmodifiableList(out);
    }

    private static int group(Row r) {
        switch (r) {
            case IMAGE_MODE: case LIGHT_MODE: case AUDIO_MODE: return 0;
            case THREE_D: case THREE_D_SYNC: return 1;
            case HDMI20: case CEC: case HDR: return 2;
            default: return 3;
        }
    }

    /** True when {@code rows.get(i)} starts a new group and is not the first row. */
    public static boolean dividerBefore(List<Row> rows, int i) {
        return i > 0 && i < rows.size() && group(rows.get(i)) != group(rows.get(i - 1));
    }

    /** Rows whose value or write goes through the TvConfig door. */
    public static boolean needsTvConfig(Row r) {
        switch (r) {
            case IMAGE_MODE: case THREE_D: case THREE_D_SYNC: case HDMI20: case HDR: case ASPECT: return true;
            default: return false;
        }
    }

    /** Whether the row's write is on the allow-list; the rows that open another screen always are. */
    public static boolean writable(Row r) {
        switch (r) {
            case CEC: return ImageValues.globalWriteAllowed(ImageValues.CEC_KEYEVENT, 1);
            case THREE_D: return ImageValues.tvWriteAllowed(ImageValues.VID_3D, THREE_D_TV[1], null);
            case THREE_D_SYNC: return ImageValues.tvWriteAllowed(ImageValues.VID_3D_LR, 1, null);
            case HDMI20: return ImageValues.tvWriteAllowed(ImageValues.EDID, 1, null);
            case HDR: return ImageValues.tvWriteAllowed(ImageValues.HDR, 1, null);
            case ASPECT: return ImageValues.tvWriteAllowed(ASPECT_KEY, ASPECT_TV[0], null);
            default: return true;
        }
    }

    /**
     * Whether the row can be chosen now: its write is allowed, the TvConfig door is open when it needs it, and
     * 3D Sync Invert only while 3D is on. (For a row that opens another screen the activity also checks the target.)
     */
    public static boolean choosable(Row r, boolean tvOpen, boolean threeDOn) {
        return writable(r) && (!needsTvConfig(r) || tvOpen) && (r != Row.THREE_D_SYNC || threeDOn);
    }

    /** Index of a TvConfig 3D value in {@link #THREE_D_TV}, or -1 (unread or not one of VAVA's choices). */
    public static int threeDIndex(Integer tv) {
        return tv == null ? -1 : ImageValues.indexOf(THREE_D_TV, tv);
    }

    /** Index of a TvConfig aspect value in {@link #ASPECT_TV}, or -1. */
    public static int aspectIndex(Integer tv) {
        return tv == null ? -1 : ImageValues.indexOf(ASPECT_TV, tv);
    }

    /** A switch's state from its TvConfig value: unread and 0 are off. */
    public static boolean switchOn(Integer tv) {
        return tv != null && tv != 0;
    }

    public enum MenuKey { CLOSE, IGNORE, PASS }

    /**
     * MENU in ImageActivity: passed on when it was not started as the panel; ignored when held (repeat) or while a
     * reset runs; otherwise it closes the whole panel, from any level.
     */
    public static MenuKey onMenu(boolean startedAsPanel, int repeatCount, boolean busy) {
        if (!startedAsPanel) return MenuKey.PASS;
        if (repeatCount > 0 || busy) return MenuKey.IGNORE;
        return MenuKey.CLOSE;
    }

    /**
     * A new start intent while the activity is alive: start 2 rebuilds (clear the stack, push the panel) unless the
     * panel is already the bottom of the stack (a repeated MENU from LiveTV), which keeps everything. Other starts
     * are not decided here (false).
     */
    public static boolean newIntentRebuilds(boolean panelIsBottom, int start) {
        return start == 2 && !panelIsBottom;
    }

    /**
     * {title, sub}: the custom label when there is one (not empty, not "null"), else VAVA's name ("HDMI1");
     * sub = the CEC device name when there is one. {null, null} for a source not on the bar.
     */
    public static String[] title(int source, String customLabel, String cecName) {
        if (!InputIds.valid(source)) return new String[] {null, null};
        String t = customLabel != null && !customLabel.isEmpty() && !"null".equals(customLabel)
                ? customLabel : InputIds.vavaName(source);
        String sub = cecName != null && !cecName.isEmpty() ? cecName : null;
        return new String[] {t, sub};
    }
}
