package org.prism.projector.core;

import java.util.Locale;
import java.util.Set;

/**
 * Checks before copying, moving or deleting. Callers pass canonical /storage/... paths (for example
 * /storage/emulated/0/x, never the /sdcard symlink and never with "." , ".." or empty segments); trailing slashes
 * are tolerated.
 */
public final class CopyCheck {
    private CopyCheck() {}

    public enum Result { OK, SAME_PATH, INSIDE_SOURCE, CLASH }

    /**
     * Whether copying (or moving) srcPath into targetDir is allowed.
     * <ul>
     * <li>A path that is not canonical (a ".", ".." or empty segment, or a missing/empty path) is refused as
     * INSIDE_SOURCE, the same "not allowed" answer as copying a folder into itself.</li>
     * <li>INSIDE_SOURCE: a folder copied into itself or below itself ("/a" into "/a/b"; "/a" into "/ab" is fine), or
     * anything whose destination (targetDir + "/" + name) is a folder holding the source ("/x/A/A" into "/x": the
     * destination "/x/A" contains it, so a merge would write over the tree being read).</li>
     * <li>SAME_PATH: a file or a folder copied into the folder it is already in (the destination would be the
     * source itself, so a Replace would copy every file onto itself).</li>
     * <li>CLASH: the source name is already in targetNames. Paths and names are compared ignoring case, because the emulated volume and FAT/exFAT USB volumes are case-insensitive (a rare false CLASH on ext4 is the safe side).</li>
     * </ul>
     */
    public static Result check(String srcPath, boolean srcDir, String targetDir, Set<String> targetNames) {
        String src = strip(srcPath), tgt = strip(targetDir);
        if (!canonical(src) || !canonical(tgt)) return Result.INSIDE_SOURCE;
        String ls = src.toLowerCase(Locale.ROOT), lt = tgt.toLowerCase(Locale.ROOT);
        if (srcDir && (lt.equals(ls) || lt.startsWith(ls + "/"))) return Result.INSIDE_SOURCE;
        int i = src.lastIndexOf('/');
        String parent = i <= 0 ? "/" : src.substring(0, i);
        String name = src.substring(i + 1);
        if (strip(parent).toLowerCase(Locale.ROOT).equals(lt)) return Result.SAME_PATH;
        String ld = ((lt.equals("/") ? "" : lt) + "/" + name).toLowerCase(Locale.ROOT);
        if (ls.startsWith(ld + "/")) return Result.INSIDE_SOURCE;
        if (targetNames != null) {
            for (String n : targetNames) if (n != null && n.equalsIgnoreCase(name)) return Result.CLASH;
        }
        return Result.OK;
    }

    /**
     * Whether writing {@code name} into {@code targetDir} would land on {@code srcPath} itself, or on a folder that
     * holds it ("/x/A/A" into "/x" lands on "/x/A") (both canonical, compared ignoring case like {@link #check}).
     * Anything not canonical, null or empty answers true, so a caller that refuses on true stays on the safe side.
     * The last guard before a copy starts and before a file is opened for writing or renamed.
     */
    public static boolean sameDestination(String srcPath, String targetDir, String name) {
        String src = strip(srcPath), tgt = strip(targetDir);
        if (!canonical(src) || !canonical(tgt) || name == null || name.isEmpty() || name.indexOf('/') >= 0
                || name.equals(".") || name.equals("..")) return true;
        String dst = (tgt.equals("/") ? "" : tgt) + "/" + name;
        String ld = dst.toLowerCase(Locale.ROOT), ls = src.toLowerCase(Locale.ROOT);
        return ld.equals(ls) || ls.startsWith(ld + "/");
    }

    /** Suffix of a copy's temporary file. */
    public static final String PART = ".prism-part";

    /**
     * The hidden temporary name a copy of {@code name} writes before renaming it into place:
     * {@code .<name>.<token>.prism-part}, the token being the job's 16 lower-case hex digits. A name too long for
     * a file system (over 200 UTF-8 bytes) is replaced by its hash.
     */
    public static String partName(String name, String token) {
        String n = name;
        if (n.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200) n = Integer.toHexString(n.hashCode());
        return "." + n + "." + token + PART;
    }

    /**
     * Whether {@code name} is a temporary file of a Prism copy job: {@code .<something>.<16 lower-case hex>.prism-part}.
     * A user's own {@code .<name>.prism-part} (no token) is not.
     */
    public static boolean isJobPart(String name) {
        if (name == null || !name.startsWith(".") || !name.endsWith(PART)) return false;
        String core = name.substring(1, name.length() - PART.length());
        int dot = core.lastIndexOf('.');
        if (dot < 1 || core.length() - dot - 1 != 16) return false;
        for (int i = dot + 1; i < core.length(); i++) {
            char c = core.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    /** Space taken by one file beyond its bytes (one block of the file systems Android mounts). */
    public static final long BLOCK = 4096;

    /**
     * Storage-full check made before a copy starts: {@code bytes} in {@code files} files fit in {@code usable} free
     * bytes when bytes plus one {@link #BLOCK} per file is not more than usable. Negative bytes or files count as 0;
     * a negative usable (unknown) never fits anything but nothing. No overflow: a sum past Long.MAX_VALUE never fits.
     */
    public static boolean fits(long bytes, int files, long usable) {
        long b = Math.max(0, bytes), n = Math.max(0, files);
        if (n > (Long.MAX_VALUE - b) / BLOCK) return false;
        long need = b + n * BLOCK;
        return need == 0 || (usable >= 0 && need <= usable);
    }

    /**
     * Both paths on the same volume: the first segment under /storage, where emulated/N counts as one volume
     * (emulated/0 and emulated/10 differ). Paths outside /storage, "/storage" itself and "/storage/emulated"
     * alone give false.
     */
    public static boolean sameVolume(String a, String b) {
        String va = volume(a), vb = volume(b);
        return va != null && va.equals(vb);
    }

    /**
     * Allow-list: true only for content inside a real volume. That is /storage/emulated/N/&lt;x&gt;[/...] (internal
     * storage) or /storage/&lt;vol&gt;/&lt;x&gt;[/...] where &lt;vol&gt; is neither "emulated" nor "self". The internal
     * Android folder itself (/storage/emulated/N/Android, trailing slash allowed) is refused, matched ignoring
     * case, since the emulated volume and FAT/exFAT volumes are case-insensitive; Android/data below it and the
     * Android folder of a USB volume are allowed. Everything else is false: volume roots, /storage, aliases and
     * system paths (/sdcard, /data, /system, /storage/self/...), non-canonical paths, null and empty.
     */
    public static boolean deletable(String path) {
        String p = strip(path);
        if (!canonical(p)) return false;
        String[] s = p.substring(1).split("/");
        if (s.length < 3 || !s[0].equals("storage")) return false;
        if (s[1].equals("self")) return false;
        if (s[1].equals("emulated")) {
            if (s.length < 4 || !digits(s[2])) return false;
            return !(s.length == 4 && s[3].equalsIgnoreCase("Android"));
        }
        return true;
    }

    private static boolean digits(String x) {
        if (x.isEmpty()) return false;
        for (int i = 0; i < x.length(); i++) if (x.charAt(i) < '0' || x.charAt(i) > '9') return false;
        return true;
    }

    private static String strip(String p) {
        if (p == null) return null;
        int n = p.length();
        while (n > 1 && p.charAt(n - 1) == '/') n--;
        return p.substring(0, n);
    }

    private static boolean canonical(String p) {
        if (p == null || p.length() < 2 || p.charAt(0) != '/') return false;
        for (String s : p.substring(1).split("/", -1)) {
            if (s.isEmpty() || s.equals(".") || s.equals("..")) return false;
        }
        return true;
    }

    private static String volume(String path) {
        String p = strip(path);
        if (!canonical(p)) return null;
        String[] s = p.substring(1).split("/");
        if (s.length < 2 || !s[0].equals("storage")) return null;
        if (s[1].equals("emulated")) return s.length >= 3 ? "emulated/" + s[2] : null;
        return s[1];
    }
}
