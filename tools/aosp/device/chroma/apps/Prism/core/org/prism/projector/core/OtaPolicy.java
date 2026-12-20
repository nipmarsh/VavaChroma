package org.prism.projector.core;

import java.util.regex.Pattern;

/**
 * Whether a verified manifest may be offered as an update to this projector. The image checks come first (a
 * release that does not fit the partitions, or whose serial is outside 1 ... {@link #SERIAL_MAX}, is never offered), then anti-rollback (only a higher serial is newer),
 * then the oldest serial the release can update from.
 */
public final class OtaPolicy {
    private OtaPolicy() {}

    /** The system partition, exactly. */
    public static final long SYSTEM_SIZE = 1_887_436_800L;
    /** The boot partition: 32 MiB at most. */
    public static final long BOOT_MAX = 33_554_432L;
    /** gzip never grows data by more than ~0.03% (5 bytes per 16 KiB stored block + header): generous caps. */
    public static final long SYSTEM_GZ_MAX = SYSTEM_SIZE + 1_048_576L;
    public static final long BOOT_GZ_MAX = BOOT_MAX + 65_536L;
    /** ota-apply-*.bin (a small MStar script, about 20 KiB): 1 MiB at most. */
    public static final long APPLY_MAX = 1_048_576L;

    /**
     * Highest serial a release may carry: the root helper refuses a staged release outside 1 ... 999999999
     * ({@code check_staged} in tools/ota/chroma-ota.c; its status lines carry 9 digits). The manifest's layout allows
     * any int; the stricter range wins here, so such a release is never offered (final review M9).
     */
    public static final int SERIAL_MAX = 999_999_999;

    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");

    public enum Verdict { NEWER, NOT_NEWER, TOO_OLD_TO_UPDATE, BAD_IMAGE }

    public static Verdict judge(OtaManifest m, int currentSerial) {
        if (m == null || !imageOk(m)) return Verdict.BAD_IMAGE;
        if (m.serial < 1 || m.serial > SERIAL_MAX) return Verdict.BAD_IMAGE;
        if (m.serial <= currentSerial) return Verdict.NOT_NEWER;
        // minSerial > serial needs no check of its own: then every current < serial is also < minSerial.
        if (currentSerial < m.minSerial) return Verdict.TOO_OLD_TO_UPDATE;
        return Verdict.NEWER;
    }

    private static boolean imageOk(OtaManifest m) {
        if (m.version == null || !VERSION.matcher(m.version).matches()) return false;
        if (m.system.size != SYSTEM_SIZE) return false;                    // a multiple of 512 itself
        if (m.boot.size <= 0 || m.boot.size > BOOT_MAX || m.boot.size % 512 != 0) return false;
        // safety net (same limits as manifest_sizes_ok in tools/ota/ota-manifest.c): signed by us, but a
        // zero or huge size would otherwise reach the free-space check, the progress and the download limits
        if (m.system.gzSize <= 0 || m.system.gzSize > SYSTEM_GZ_MAX) return false;
        if (m.boot.gzSize <= 0 || m.boot.gzSize > BOOT_GZ_MAX) return false;
        if (m.applySize <= 0 || m.applySize > APPLY_MAX) return false;
        return ("system-" + m.version + ".img.gz").equals(m.system.file)
                && ("boot-" + m.version + ".img.gz").equals(m.boot.file)
                && ("ota-apply-" + m.version + ".bin").equals(m.applyFile);
    }
}
