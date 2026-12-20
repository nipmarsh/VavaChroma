package org.prism.projector.core;

/**
 * Free space needed on /data before Prism starts an update download. Everything the update will hold at its peak is
 * counted at once: both downloaded {@code .gz} files, both raw images they unpack to, the rollback copy the helper
 * makes of the running {@code system} and {@code boot} partitions, and a margin left free for Android. The rollback
 * copy is always counted: it is never dropped to make room. Not enough: the download refuses and the screen asks the
 * user to free {@link #missing} bytes.
 */
public final class OtaSpace {
    /** 500 MiB always left free for the system. */
    public static final long MARGIN = 524_288_000L;
    /** The largest boot partition copy the helper keeps for rollback (32 MiB). */
    public static final long BOOT_MAX = 33_554_432L;
    /** Exact size of the {@code system} partition and of its rollback copy. */
    public static final long SYSTEM = 1_887_436_800L;

    private OtaSpace() {
    }

    /**
     * Bytes still missing: {@code max(0, gzSizes + system + boot + SYSTEM + BOOT_MAX + MARGIN - already - free)}.
     *
     * @param free            bytes available on the /data file system now
     * @param m               the verified manifest of the release to download
     * @param alreadyIncoming bytes of this release already in {@code incoming/} (they count toward the download part
     *                        only, never more than it)
     * @param alreadyRollback bytes of a rollback copy already on disk (count toward the rollback part only, never
     *                        more than it); 0 when unknown, so the full copy is counted
     */
    public static long missing(long free, OtaManifest m, long alreadyIncoming, long alreadyRollback) {
        long download = m.system.gzSize + m.boot.gzSize + m.system.size + m.boot.size;
        long rollback = SYSTEM + BOOT_MAX;
        long inc = Math.min(Math.max(0, alreadyIncoming), download);
        long rb = Math.min(Math.max(0, alreadyRollback), rollback);
        long need = download + rollback + MARGIN - inc - rb - Math.max(0, free);
        return Math.max(0, need);
    }

    /**
     * Bytes of the rollback copy known to be on disk from the helper's line, for {@link #missing}'s
     * {@code alreadyRollback}: {@code INSTALLED} (until the second good start the helper keeps rollback/, the old
     * system, and frees it before staging a new release, whose copy takes its place): the full copy; else 0.
     */
    public static long rollbackOnDisk(OtaStatus raw) {
        return raw != null && raw.state == OtaStatus.State.INSTALLED ? SYSTEM + BOOT_MAX : 0;
    }

    /**
     * Whether a file in {@code incoming/} counts as already downloaded for {@link #missing}: the finished files
     * ({@code ota.json}, {@code ota.json.sig}, {@code system.img}, {@code boot.img}, {@code ota-apply.bin}, the two
     * {@code .gz} assets) and, when {@code partKept} (its meta matches, so it will be resumed), an asset's
     * {@code .part}. Temp files, metas, {@code .part}s about to be dropped and foreign names do not count.
     */
    public static boolean counts(String name, OtaManifest m, boolean partKept) {
        if (name == null) return false;
        switch (name) {
            case "ota.json": case "ota.json.sig": case "system.img": case "boot.img": case "ota-apply.bin":
                return true;
            default:
                break;
        }
        if (name.equals(m.system.file) || name.equals(m.boot.file)) return true;
        return partKept && (name.equals(m.system.file + ".part") || name.equals(m.boot.file + ".part")
                || name.equals(m.applyFile + ".part"));
    }
}
