package org.prism.projector.core;

/**
 * VAVA's input numbers, the TIF ids behind them and VAVA's names (plain Java). Numbers are VAVA's hardware ids:
 * HW7 = "HDMI1", HW6 = "HDMI2", HW5 = "HDMI3" (1 and 3 swapped against the port), HW2 = AV. HW8 ("HDMI4") is never
 * on the bar. Projectivy's input ids come from here too.
 */
public final class InputIds {
    public static final int HDMI1 = 7, HDMI2 = 6, HDMI3 = 5, AV = 2, USB = -2, NONE = -1;
    /** Bar order, left to right (USB is added after these by InputBar). */
    public static final int[] BAR = {7, 6, 5, 2};
    /** The USB tile opens VAVA's file manager; no input switch. */
    public static final String USB_PACKAGE = "com.xming.xmexplorer";
    public static final String USB_ACTIVITY = "com.xming.xmexplorer.MainActivity";

    private static final String HDMI_PREFIX = "com.mediatek.tvinput/.hdmi.HDMIInputService/HW";
    private static final String AV_ID = "com.mediatek.tvinput/.composite.CompositeInputService/HW2";

    private InputIds() {}

    public static boolean valid(int number) {
        for (int n : BAR) if (n == number) return true;
        return false;
    }

    /** The fixed TIF id, or null for anything that is not an input of the bar. */
    public static String tifId(int number) {
        if (number == HDMI1 || number == HDMI2 || number == HDMI3) return HDMI_PREFIX + number;
        if (number == AV) return AV_ID;
        return null;
    }

    /** Exact inverse of tifId; NONE for anything else (HW8, HDMIInputService/HW2, CEC child ids, null). */
    public static int number(String tifId) {
        if (tifId == null) return NONE;
        for (int n : BAR) if (tifId.equals(tifId(n))) return n;
        return NONE;
    }

    /** VAVA's tile text for the input without a CEC device or custom label. */
    public static String vavaName(int number) {
        switch (number) {
            case HDMI1: return "HDMI1";
            case HDMI2: return "HDMI2";
            case HDMI3: return "HDMI3";
            case AV: return "AV";
            case USB: return "USB";
            default: return null;
        }
    }
}
