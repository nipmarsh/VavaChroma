package org.prism.projector;

import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Process;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.provider.Settings;
import android.util.Log;

import org.prism.projector.core.AboutDeviceInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.net.NetworkInterface;
import java.util.HashMap;
import java.util.Map;

/**
 * What About > Device Info and Diskinfo show, read from this build (never VAVA's hard-coded sample values: the
 * "VAVA 4K Projector" / serial / MAC strings in VAVA's AboutFragment.initData are not used by its screen either).
 * Read only. Serial number and MAC addresses are shown because VAVA's screen shows them; they are never logged.
 */
final class AboutInfo {
    private AboutInfo() {}

    private static final String TAG = HardwareGuard.TAG;

    /** Settings.Global device_name, "" when not set (VAVA's getSettingValueString). */
    static String deviceName(Context c) {
        String v = Settings.Global.getString(c.getContentResolver(), "device_name");
        return v == null ? "" : v;
    }

    /**
     * "Software Version": the release version {@code ro.chroma.version} (device/chroma/ota-version.txt, the version
     * Software update and GitHub name); the build's incremental version (VAVA's Build.VERSION.INCREMENTAL) only when
     * the property is missing.
     */
    static String softwareVersion() {
        String v = android.os.SystemProperties.get("ro.chroma.version", "");
        return v.isEmpty() ? Build.VERSION.INCREMENTAL : v;
    }

    /**
     * "The Serial Number": VAVA reads the bootloader variable assmserial through MediaTek's factory API and then the
     * assm_sn key of /keybin/unifykey. The factory API is not part of this image (and a class lookup by name is not
     * allowed in this app), so the unify key is read as VAVA does; when it is empty the device's own serial property
     * stands in, so the line is not blank.
     */
    static String serial(Context c) {
        String s = unifyKey("assm_sn");
        if (s != null && !s.isEmpty()) return s;
        s = android.os.SystemProperties.get("ro.serialno", "");
        if (s.isEmpty()) s = android.os.SystemProperties.get("ro.boot.serialno", "");
        return s;
    }

    /** VAVA's readUnifyKey: /keybin/unifykey holds a serialized HashMap<String, String>. Only those classes may load. */
    private static String unifyKey(String key) {
        File f = new File("/keybin/unifykey");
        if (!f.exists()) return "";
        try (InputStream in = new FileInputStream(f);
             ObjectInputStream o = new ObjectInputStream(in) {
                 @Override
                 protected Class<?> resolveClass(ObjectStreamClass d) throws IOException, ClassNotFoundException {
                     String n = d.getName();
                     if (n.equals("java.util.HashMap") || n.equals("java.lang.String")) return super.resolveClass(d);
                     throw new java.io.InvalidClassException("not allowed: " + n);
                 }
             }) {
            Object m = o.readObject();
            if (!(m instanceof HashMap)) return "";
            Object v = ((Map<?, ?>) m).get(key);
            return v instanceof String ? (String) v : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** "Ethernet Mac": eth0's hardware address as lowercase pairs, "" when not readable (VAVA ignores the failure). */
    static String ethernetMac() {
        try {
            NetworkInterface i = NetworkInterface.getByName("eth0");
            byte[] a = i == null ? null : i.getHardwareAddress();
            if (a != null) return AboutDeviceInfo.macText(a);
        } catch (Throwable t) {
            // fall through to the sysfs file
        }
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/sys/class/net/eth0/address"))) {
            String l = r.readLine();
            return l == null ? "" : l.trim().toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable t) {
            return "";
        }
    }

    /** "MAC Address": the Wi-Fi MAC, "Unavailable" or "MAC is randomized" as VAVA's getMacAddress decides. */
    @SuppressWarnings("deprecation")
    static String wifiMac(Context c) {
        String mac = null;
        try {
            WifiManager w = c.getSystemService(WifiManager.class);
            WifiInfo info = w == null ? null : w.getConnectionInfo();
            mac = info == null ? null : info.getMacAddress();
        } catch (Throwable t) {
            Log.w(TAG, "about: wifi MAC not readable: " + t);
        }
        int mode = Settings.Global.getInt(c.getContentResolver(), "wifi_connected_mac_randomization_enabled", 0);
        return AboutDeviceInfo.wifiMacText(mac, mode, c.getString(R.string.about_unavailable),
                c.getString(R.string.about_mac_randomized));
    }

    /** The sizes of the Diskinfo graphic (bytes); -1 while not measured. */
    static final class Disk {
        long total = -1, avail = -1, used = -1, system = -1;
    }

    /**
     * VAVA's StorageMeasurement result for the internal storage: the volume's total and free space, the current
     * user's data as "used", and the rest as "system". Blocking (reads the storage stats): call off the UI thread.
     */
    static Disk disk(Context c) {
        Disk d = new Disk();
        try {
            StorageStatsManager s = c.getSystemService(StorageStatsManager.class);
            d.total = s.getTotalBytes(StorageManager.UUID_DEFAULT);
            d.avail = s.getFreeBytes(StorageManager.UUID_DEFAULT);
            try {
                d.used = s.queryStatsForUser(StorageManager.UUID_DEFAULT, Process.myUserHandle()).getDataBytes();
            } catch (Throwable t) {
                // no usage-stats right: the file system's own used space stands in for the user's data
                StatFs fs = new StatFs(android.os.Environment.getDataDirectory().getPath());
                d.used = fs.getTotalBytes() - fs.getAvailableBytes();
            }
        } catch (Throwable t) {
            Log.w(TAG, "about: storage stats not readable: " + t);
            try {
                StatFs fs = new StatFs(android.os.Environment.getDataDirectory().getPath());
                d.total = fs.getTotalBytes();
                d.avail = fs.getAvailableBytes();
                d.used = d.total - d.avail;
            } catch (Throwable u) {
                return d;
            }
        }
        d.system = Math.max(0, d.total - d.used - d.avail);          // VAVA: total - used - available
        return d;
    }
}
