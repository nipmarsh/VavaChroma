package org.prism.projector;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.media.MediaScannerConnection;
import android.util.Log;

import org.prism.projector.core.CopyCheck;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Files' copy, move, delete and scan, on canonical /storage paths through java.io (Android's storage layer, never
 * /mnt/media_rw). No Android UI. Rules:
 * <ul>
 * <li>A symbolic link is never followed: a recursive copy skips it, a recursive delete removes the link itself and
 * never what it points to, and a link at a destination is never written through (it counts as a conflict).</li>
 * <li>Nothing is ever copied or renamed onto itself: a destination that is the source refuses the job as
 * {@link Error#SAME}.</li>
 * <li>A copy writes a hidden sibling ({@code .<name>.<job token>.prism-part}), syncs and closes it, then renames it over the
 * name; Stop copy or an error deletes only that temporary file, so a replaced file survives until the new one is
 * complete.</li>
 * <li>A move on one volume is {@link File#renameTo}; across volumes it is a copy, then the source file is deleted as
 * soon as its copy is complete and the target folder is synced.</li>
 * <li>An existing destination is overwritten (a file) or merged into (the top folder) only when its path is in the
 * job's replace set; folders below a merged folder merge on their own. A file meeting a folder (or a link) is
 * skipped and counted as a conflict; the rest of the job goes on.</li>
 * <li>Every created, replaced or removed file path is collected for {@link #scan}.</li>
 * </ul>
 */
final class FileOps {
    private FileOps() {}

    private static final String TAG = PlayerEngine.TAG;
    private static final int BUFFER = 512 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** A new job token: 16 lower-case hex digits, in every temporary name the job writes. */
    static String newToken() {
        return String.format(Locale.ROOT, "%016x", RANDOM.nextLong());
    }

    enum Error { NONE, FULL, READ, WRITE, STOPPED, SAME }

    /** Where the copy is, for the progress card; also asked whether Stop copy was pressed. */
    interface Progress {
        boolean stopped();

        /** A new file starts: its source path and size. */
        void file(String source, long size);

        /** {@code n} more bytes of the current file are written. */
        void bytes(long n);
    }

    static final class Failure extends Exception {
        final Error error;

        Failure(Error e, String why) {
            super(why);
            error = e;
        }
    }

    static boolean isLink(File f) {
        try {
            return Files.isSymbolicLink(f.toPath());
        } catch (RuntimeException e) {
            return true; // unknown: treated as a link, so never followed
        }
    }

    /** Totals of a source tree (regular files only, links skipped): {bytes, files}. */
    static long[] measure(File f) {
        long[] t = new long[2];
        measure(f, t);
        return t;
    }

    private static void measure(File f, long[] t) {
        if (isLink(f)) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) measure(k, t);
        } else if (f.isFile()) {
            t[0] += f.length();
            t[1]++;
        }
    }

    /** One job's state: what may be overwritten, its temporary-name token, and the skipped conflicts. */
    static final class Job {
        final boolean move;
        /** Destination paths (lower case) the user answered Replace (or, for a top folder, merge) for. */
        final Set<String> replace;
        /** Destination paths (lower case) the user answered Skip for before ticking Always with Replace. */
        final Set<String> skip;
        /** "Always" with Replace: every other existing destination may be replaced or merged into. */
        final boolean replaceAll;
        final String token = newToken();
        final Progress p;
        final List<String> changed;
        int conflicts;

        Job(boolean move, Set<String> replace, Set<String> skip, boolean replaceAll, Progress p,
            List<String> changed) {
            this.move = move;
            this.replace = replace;
            this.skip = skip;
            this.replaceAll = replaceAll;
            this.p = p;
            this.changed = changed;
        }

        boolean allowed(File dst) {
            String d = dst.getPath().toLowerCase(Locale.ROOT);
            return replace.contains(d) || (replaceAll && !skip.contains(d));
        }
    }

    /** Copies (or moves) {@code src} (canonical) into {@code targetDir} (canonical) under the same name. */
    static void transfer(File src, File targetDir, Job job) throws Failure {
        if (CopyCheck.sameDestination(src.getPath(), targetDir.getPath(), src.getName())) {
            throw new Failure(Error.SAME, "same path " + src + " -> " + targetDir);
        }
        boolean sameVolume = job.move && CopyCheck.sameVolume(src.getPath(), targetDir.getPath());
        node(src, new File(targetDir, src.getName()), true, sameVolume, job);
    }

    private static void node(File src, File dst, boolean top, boolean sameVolume, Job job) throws Failure {
        if (job.p.stopped()) throw new Failure(Error.STOPPED, "stopped");
        if (isLink(src)) {
            Log.w(TAG, "media files copy: link skipped " + src);
            return;
        }
        if (isLink(dst)) {
            job.conflicts++;
            Log.w(TAG, "media files copy: link at the destination, skipped " + dst);
            return;
        }
        boolean dir = src.isDirectory();
        if (!dir && !src.isFile()) return;
        if (!dst.exists()) {
            if (sameVolume) {
                renameNew(src, dst, job);
            } else if (dir) {
                if (!dst.mkdir()) throw new Failure(Error.WRITE, "mkdir " + dst);
                kids(src, dst, sameVolume, job);
            } else {
                copyFile(src, dst, job.p, job.token);
                job.changed.add(dst.getPath());
                if (job.move) deleteSource(src, dst, job);
            }
            return;
        }
        if (dir != dst.isDirectory()) {
            job.conflicts++;
            Log.w(TAG, "media files copy: " + (dir ? "folder meets a file" : "file meets a folder") + ", skipped "
                    + dst);
            return;
        }
        if ((top || !dir) && !job.allowed(dst)) {
            Log.i(TAG, "media files copy: exists, skipped " + dst);
            return;
        }
        if (dir) {
            kids(src, dst, sameVolume, job);
            return;
        }
        if (sameVolume) {
            renameOver(src, dst, job);
        } else {
            copyFile(src, dst, job.p, job.token);
            job.changed.add(dst.getPath());
            if (job.move) deleteSource(src, dst, job);
        }
    }

    private static void kids(File src, File dst, boolean sameVolume, Job job) throws Failure {
        File[] kids = src.listFiles();
        if (kids == null) throw new Failure(Error.READ, "list " + src);
        for (File k : kids) node(k, new File(dst, k.getName()), false, sameVolume, job);
        if (job.move && !src.delete()) Log.w(TAG, "media files move: folder kept " + src);
    }

    /** Cut across volumes: the copy is in place (synced, renamed); its folder entry is synced, then the source goes. */
    private static void deleteSource(File src, File dst, Job job) {
        syncDir(dst.getParentFile());
        if (src.delete()) job.changed.add(src.getPath());
        else Log.w(TAG, "media files move: source kept " + src);
    }

    /** Same volume, a free name: one rename of the file or of the whole folder. */
    private static void renameNew(File src, File dst, Job job) throws Failure {
        notSame(src, dst);
        List<String> before = new ArrayList<>();
        listFiles(src, before);
        long[] t = measure(src);
        job.p.file(src.getPath(), t[0]);
        if (!src.renameTo(dst)) throw new Failure(Error.WRITE, "rename " + src + " -> " + dst);
        job.p.bytes(t[0]);
        String sp = src.getPath(), dp = dst.getPath();
        for (String b : before) {
            job.changed.add(b);
            job.changed.add(dp + b.substring(sp.length()));
        }
        if (before.isEmpty()) job.changed.add(dp);
    }

    /** Same volume, Replace of a file: rename(2) puts the source over the old file in one step. */
    private static void renameOver(File src, File dst, Job job) throws Failure {
        notSame(src, dst);
        long n = src.length();
        job.p.file(src.getPath(), n);
        if (!src.renameTo(dst)) throw new Failure(Error.WRITE, "rename over " + src + " -> " + dst);
        job.p.bytes(n);
        job.changed.add(src.getPath());
        job.changed.add(dst.getPath());
    }

    /** The last guard before writing: dst must not be src itself (canonical, ignoring case). */
    private static void notSame(File src, File dst) throws Failure {
        String s, d;
        try {
            s = src.getCanonicalPath();
            File parent = dst.getParentFile();
            d = parent == null ? null : parent.getCanonicalPath();
        } catch (IOException e) {
            throw new Failure(Error.WRITE, "canonical " + dst + ": " + e);
        }
        if (d == null || CopyCheck.sameDestination(s, d, dst.getName())) {
            throw new Failure(Error.SAME, "same path " + src + " -> " + dst);
        }
    }

    /** Flushes a folder's entries (the rename into it): read-only open plus fsync. FUSE may refuse; logged only. */
    static void syncDir(File dir) {
        if (dir == null) return;
        FileDescriptor fd = null;
        try {
            fd = Os.open(dir.getPath(), OsConstants.O_RDONLY, 0);
            Os.fsync(fd);
        } catch (ErrnoException e) {
            Log.i(TAG, "media files folder sync " + dir + ": " + e.getMessage() + " (file already synced)");
        } finally {
            if (fd != null) {
                try {
                    Os.close(fd);
                } catch (ErrnoException ignored) {
                    // read-only descriptor
                }
            }
        }
    }

    /** The hidden temporary sibling the job {@code token} writes a copy of {@code dst} to. */
    static File partOf(File dst, String token) {
        return new File(dst.getParentFile(), CopyCheck.partName(dst.getName(), token));
    }

    /**
     * Leftover temporary files of an earlier, killed job in {@code dir} only (not below it): names that
     * {@link CopyCheck#isJobPart} accepts, regular files (never links), last changed before {@code before}. A user's
     * own {@code .<name>.prism-part} has no token and is never touched.
     */
    static void cleanParts(File dir, long before) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (CopyCheck.isJobPart(k.getName()) && !isLink(k) && k.isFile() && k.lastModified() < before) {
                Log.i(TAG, "media files leftover " + k + " deleted=" + k.delete());
            }
        }
    }

    /**
     * One file, through {@link #partOf}: on Stop copy or any failure only the temporary file is deleted, and an
     * existing {@code dst} stays as it was. Refuses a destination that is the source or a link.
     */
    static void copyFile(File src, File dst, Progress p, String token) throws Failure {
        notSame(src, dst);
        if (isLink(dst)) throw new Failure(Error.WRITE, "link at " + dst);
        File part = partOf(dst, token);
        // The token is new for this job: a file already there is not ours, so it is never overwritten or deleted.
        if (isLink(part) || part.exists()) throw new Failure(Error.WRITE, "name taken " + part);
        p.file(src.getPath(), src.length());
        boolean done = false;
        FileInputStream in;
        try {
            in = new FileInputStream(src);
        } catch (IOException | SecurityException e) {
            throw new Failure(Error.READ, "open " + src + ": " + e);
        }
        try {
            FileOutputStream out;
            try {
                out = new FileOutputStream(part);
            } catch (IOException | SecurityException e) {
                throw new Failure(Error.WRITE, "create " + part + ": " + e);
            }
            boolean written = false;
            try {
                byte[] buf = new byte[BUFFER];
                while (true) {
                    if (p.stopped()) throw new Failure(Error.STOPPED, "stopped");
                    int n;
                    try {
                        n = in.read(buf);
                    } catch (IOException e) {
                        throw new Failure(Error.READ, "read " + src + ": " + e);
                    }
                    if (n < 0) break;
                    try {
                        out.write(buf, 0, n);
                    } catch (IOException e) {
                        throw new Failure(full(e) ? Error.FULL : Error.WRITE, "write " + part + ": " + e);
                    }
                    p.bytes(n);
                }
                try {
                    out.getFD().sync();
                } catch (IOException e) {
                    throw new Failure(full(e) ? Error.FULL : Error.WRITE, "sync " + part + ": " + e);
                }
                written = true;
            } finally {
                try {
                    out.close();
                } catch (IOException e) {
                    if (written) {
                        written = false;
                        Log.w(TAG, "media files close " + part + ": " + e);
                    }
                }
                if (written) {
                    done = part.renameTo(dst);
                    if (!done) Log.w(TAG, "media files rename " + part + " -> " + dst + " failed");
                }
                if (!done) {
                    boolean gone = part.delete();
                    Log.i(TAG, "media files partial " + part + " deleted=" + gone + " (" + dst + " untouched)");
                }
            }
            if (!done) throw new Failure(Error.WRITE, "close or rename " + dst);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
                // read side only
            }
        }
    }

    private static boolean full(IOException e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("ENOSPC") || m.contains("No space");
    }

    /**
     * Deletes a file or a folder with everything in it; a link is removed itself, never followed. The caller checks
     * {@link CopyCheck#deletable} on the canonical path first. True when nothing is left.
     */
    static boolean delete(File f, List<String> changed) {
        if (!isLink(f) && f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) delete(k, changed);
        }
        boolean dir = !isLink(f) && f.isDirectory();
        boolean ok = f.delete();
        if (ok && !dir) changed.add(f.getPath());
        if (!ok) Log.w(TAG, "media files delete failed " + f);
        return ok || !f.exists();
    }

    /** Every regular file path under f (links skipped); for the scan of a renamed or deleted folder. */
    static void listFiles(File f, List<String> out) {
        if (isLink(f)) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) listFiles(k, out);
        } else if (f.isFile()) {
            out.add(f.getPath());
        }
    }

    /** Names in a folder, for {@link CopyCheck#check}. */
    static void names(File dir, Set<String> out) {
        String[] n = dir.list();
        if (n != null) for (String s : n) out.add(s);
    }

    /**
     * MediaStore follows every changed path (a gone path is removed from it). Waits up to SCAN_WAIT_MS for the
     * scanner, so the counts read after it are right; worker threads only.
     */
    static void scan(Context c, List<String> paths) {
        scan(c, paths, SCAN_WAIT_MS);
    }

    /** As {@link #scan(Context, List)}, waiting at most {@code waitMs}; the scan itself goes on after that. */
    static void scan(Context c, List<String> paths, long waitMs) {
        if (paths.isEmpty()) return;
        final CountDownLatch left = new CountDownLatch(paths.size());
        MediaScannerConnection.scanFile(c.getApplicationContext(), paths.toArray(new String[0]), null,
                (path, uri) -> left.countDown());
        boolean all = false;
        try {
            all = left.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Log.i(TAG, "media files scan " + paths.size() + " path(s)" + (all ? "" : " (still running)"));
    }

    private static final long SCAN_WAIT_MS = 20000;
}
