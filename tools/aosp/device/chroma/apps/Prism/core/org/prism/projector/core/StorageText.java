package org.prism.projector.core;

import java.util.Locale;

/** Texts and numbers for the storage rows. */
public final class StorageText {
    private StorageText() {}

    private static final String[] UNITS = {"KB", "MB", "GB", "TB"};

    /**
     * 1024-based size: "0 B", "1023 B", then one decimal with KB, MB, GB, TB ("1.5 GB"), rounded half up. A value
     * that would round to 1024.0 moves to the next unit. Negative gives "0 B"; there is nothing above TB.
     */
    public static String size(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        int u = 0;
        double unit = 1024.0;
        long tenths = Math.round(bytes / unit * 10);
        while (tenths >= 10240 && u < UNITS.length - 1) {
            u++;
            unit *= 1024.0;
            tenths = Math.round(bytes / unit * 10);
        }
        return String.format(Locale.ROOT, "%d.%d %s", tenths / 10, tenths % 10, UNITS[u]);
    }

    /** Used share 0..100, rounded; 0 when total is not positive; free is clamped to 0..total. */
    public static int usedPercent(long free, long total) {
        if (total <= 0) return 0;
        long f = Math.max(0, Math.min(free, total));
        return (int) Math.round((double) (total - f) * 100 / total);
    }

    /** The label, else the uuid; "" when neither has any text. */
    public static String volumeName(String label, String uuid) {
        if (label != null && !label.trim().isEmpty()) return label.trim();
        return uuid != null ? uuid.trim() : "";
    }
}
