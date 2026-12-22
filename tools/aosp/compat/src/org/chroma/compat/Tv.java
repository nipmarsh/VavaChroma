package org.chroma.compat;

import android.hardware.hdmi.HdmiDeviceInfo;
import android.media.tv.TvInputInfo;

/** TV input calls whose answer changed after Android 9 (rules-tv.txt). */
public final class Tv {
    private Tv() {}

    /** The device behind an HDMI input, null for the bare port: Android 16 describes the port itself there. */
    public static HdmiDeviceInfo getHdmiDeviceInfo(TvInputInfo i) {
        HdmiDeviceInfo d = i.getHdmiDeviceInfo();
        return d == null || d.isCecDevice() || d.isMhlDevice() ? d : null;
    }
}
