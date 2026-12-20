package org.chroma.compat;

import android.app.usage.StorageStats;
import android.content.res.Resources;
import android.net.LinkProperties;

import java.net.Inet4Address;

/** Other Android 9 calls of VAVA's apps that Android 13 removed or renamed. */
public final class Misc {
    private Misc() {}

    /** StorageStats.getCodeBytes(): Android 9 name of getAppBytes(). */
    public static long getCodeBytes(StorageStats s) { return s.getAppBytes(); }

    /** LinkProperties.getServerAddress() (MediaTek's network monitor): the DHCP server. */
    public static String getServerAddress(LinkProperties p) {
        Inet4Address a = p.getDhcpServerAddress();
        return a == null ? null : a.getHostAddress();
    }

    /**
     * The settings code bundled in VAVA's apps reads the internal bool enable_pbap_pce_profile by
     * its Android 9 id; Android 13 dropped it (its value was false).
     */
    public static boolean getBoolean(Resources r, int id) {
        if (id == 0x011200e8) return false;
        return r.getBoolean(id);
    }
}
