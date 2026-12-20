package org.prism.projector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.prism.projector.core.CopyCheck;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Files' copy and move, in the foreground (dataSync) while it runs, so leaving Files does not stop it. Not exported:
 * only Prism starts it.
 * <ul>
 * <li>{@link #ACTION_COPY}: extras {@code src} (String[]), {@code target} (folder), {@code move} (boolean) and
 * {@code replace} and {@code skip} (String[], the destination paths the user answered Replace or Skip for) and
 * {@code replaceAll} (Always with Replace: every other existing destination too). Any other existing name is
 * skipped; a file meeting a folder is skipped and the job ends with WRITE. Only answered paths travel, so a huge
 * merge stays far below the Binder limit.
 * One job at a time: a second COPY while one runs is ignored.</li>
 * <li>{@link #ACTION_STOP}: Stop copy. Only the temporary file being written is deleted; finished files and the
 * file it would have replaced stay. Leftover temporary files of a killed job are removed from the next job's
 * target folder.</li>
 * </ul>
 * Every path is checked again here: canonical, sources {@link CopyCheck#deletable} (content of a /storage volume), the
 * target inside a /storage volume, {@link CopyCheck#check} not SAME_PATH or INSIDE_SOURCE, and the space
 * ({@link CopyCheck#fits}; not for a move on one volume).
 * <p>Progress goes to Prism only ({@link #ACTION_PROGRESS} with setPackage; the receiver is registered not exported):
 * {@code name} (current file name), {@code file} and {@code total} (percent), and for the card {@code path},
 * {@code fileDone}, {@code fileSize}, {@code done}, {@code bytes}, {@code index}, {@code count}, {@code target},
 * {@code move}; the last one has {@code end} true and {@code error} (a {@link FileOps.Error} name).
 */
public class FileCopyService extends Service {
    static final String ACTION_COPY = "org.prism.projector.files.COPY";
    static final String ACTION_STOP = "org.prism.projector.files.STOP";
    static final String ACTION_PROGRESS = "org.prism.projector.files.PROGRESS";
    private static final String TAG = PlayerEngine.TAG;
    private static final String CHANNEL = "files_copy";
    private static final int NOTIFICATION = 7120;
    private static final long TICK_MS = 150;

    /** True while a job runs (same process as FilesActivity: the card comes back after leaving Files). */
    static volatile boolean running;
    /** Whether the running job is a cut (the copy card's title), valid while {@link #running}. */
    static volatile boolean runningMove;
    private volatile boolean stop;
    /** The newest start id; the end of a job stops the service with it, so a later start keeps it alive. */
    private int lastStartId;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent i) {
        return null;
    }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        lastStartId = id;
        String action = in == null ? null : in.getAction();
        if (ACTION_STOP.equals(action)) {
            if (running) {
                stop = true;
                Log.i(TAG, "media files copy: stop asked");
            } else {
                stopSelf(id);
            }
            return START_NOT_STICKY;
        }
        // Started with startForegroundService: always go foreground first, even for a job that is then ignored.
        goForeground();
        if (running) {
            Log.w(TAG, "media files copy: busy, ignored");
            return START_NOT_STICKY;
        }
        String[] src = null, rep = null, sk = null;
        String target = null;
        boolean move = false, all = false;
        if (ACTION_COPY.equals(action)) {
            src = in.getStringArrayExtra("src");
            target = in.getStringExtra("target");
            move = in.getBooleanExtra("move", false);
            rep = in.getStringArrayExtra("replace");
            sk = in.getStringArrayExtra("skip");
            all = in.getBooleanExtra("replaceAll", false);
        }
        if (src == null || src.length == 0 || target == null) {
            Log.w(TAG, "media files copy: nothing to do, ignored");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(id);
            return START_NOT_STICKY;
        }
        final Set<String> replace = lower(rep), skip = lower(sk);
        final boolean replaceAll = all;
        final String[] sources = src;
        final String into = target;
        final boolean moving = move;
        runningMove = moving;
        running = true;
        stop = false;
        new Thread(() -> {
            FileOps.Error err = FileOps.Error.WRITE; // anything that does not return normally is a failure
            List<String> changed = new ArrayList<>();
            try {
                err = run(sources, into, moving, replace, skip, replaceAll, changed);
            } catch (Throwable e) {
                Log.w(TAG, "media files copy crashed: " + e);
                err = FileOps.Error.WRITE;
            }
            final FileOps.Error result = err;
            // The end goes out first, on the main thread (serial with onStartCommand); the scan is then waited for
            // at most SCAN_END_MS, off the card.
            main.post(() -> {
                stopForeground(STOP_FOREGROUND_REMOVE);
                running = false;
                Intent end = new Intent(ACTION_PROGRESS).setPackage(getPackageName());
                end.putExtra("end", true).putExtra("error", result.name()).putExtra("move", moving)
                        .putExtra("target", into);
                sendBroadcast(end);
                stopSelf(lastStartId);
            });
            try {
                FileOps.scan(this, changed, SCAN_END_MS);
            } catch (Throwable e) {
                Log.w(TAG, "media files scan: " + e);
            }
        }, "prism-copy").start();
        return START_NOT_STICKY;
    }

    private static final long SCAN_END_MS = 3000;

    private static Set<String> lower(String[] paths) {
        Set<String> out = new HashSet<>();
        if (paths != null) for (String r : paths) if (r != null) out.add(r.toLowerCase(Locale.ROOT));
        return out;
    }

    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.media_copy),
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(getString(R.string.media_copy))
                .setOngoing(true)
                .build();
        try {
            startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            Log.w(TAG, "media files copy foreground: " + e);
        }
    }

    private FileOps.Error run(String[] srcPaths, String targetPath, boolean move, Set<String> replace,
                              Set<String> skip, boolean replaceAll, List<String> changed) {
        long jobStart = System.currentTimeMillis();
        File target;
        List<File> sources = new ArrayList<>();
        try {
            target = new File(targetPath).getCanonicalFile();
            for (String s : srcPaths) sources.add(new File(s).getCanonicalFile());
        } catch (IOException e) {
            Log.w(TAG, "media files copy: canonical " + e);
            return FileOps.Error.READ;
        }
        String t = target.getPath();
        if (!CopyCheck.sameVolume(t, t) || !target.isDirectory() || FileOps.isLink(target)) {
            Log.w(TAG, "media files copy refused: target " + t);
            return FileOps.Error.WRITE;
        }
        FileOps.cleanParts(target, jobStart);
        Set<String> names = new HashSet<>();
        FileOps.names(target, names);
        long bytes = 0;
        int files = 0;
        boolean sameVolumeMove = true;
        for (File s : sources) {
            String p = s.getPath();
            if (!CopyCheck.deletable(p) || !s.exists()) {
                Log.w(TAG, "media files copy refused: source " + p);
                return FileOps.Error.READ;
            }
            CopyCheck.Result r = CopyCheck.check(p, s.isDirectory(), t, names);
            if (r == CopyCheck.Result.SAME_PATH) {
                Log.w(TAG, "media files copy refused: " + r + " " + p + " -> " + t);
                return FileOps.Error.SAME;
            }
            if (r == CopyCheck.Result.INSIDE_SOURCE) {
                Log.w(TAG, "media files copy refused: " + r + " " + p + " -> " + t);
                return FileOps.Error.WRITE;
            }
            long[] m = FileOps.measure(s);
            bytes += m[0];
            files += (int) Math.min(Integer.MAX_VALUE - files, m[1]);
            if (!(move && CopyCheck.sameVolume(p, t))) sameVolumeMove = false;
        }
        long usable = target.getUsableSpace();
        if (!sameVolumeMove && !CopyCheck.fits(bytes, files, usable)) {
            Log.w(TAG, "media files copy: full, need " + bytes + " in " + files + " file(s), free " + usable);
            return FileOps.Error.FULL;
        }
        Log.i(TAG, "media files copy start " + (move ? "move " : "copy ") + Arrays.toString(srcPaths) + " -> " + t
                + " bytes=" + bytes + " files=" + files + " replace=" + replace.size() + " skip=" + skip.size()
                + (replaceAll ? " replaceAll" : ""));
        Prog p = new Prog(bytes, files, t, move);
        FileOps.Job job = new FileOps.Job(move, replace, skip, replaceAll, p, changed);
        try {
            for (File s : sources) FileOps.transfer(s, target, job);
        } catch (FileOps.Failure f) {
            Log.w(TAG, "media files copy " + f.error + ": " + f.getMessage());
            return f.error;
        }
        p.send(true);
        Log.i(TAG, "media files copy done " + changed.size() + " changed path(s), " + job.conflicts + " conflict(s)");
        return job.conflicts > 0 ? FileOps.Error.WRITE : FileOps.Error.NONE;
    }

    /** Progress, sent at most every TICK_MS. */
    private final class Prog implements FileOps.Progress {
        final long total;
        final int count;
        final String target;
        final boolean move;
        String path = "";
        long fileSize, fileDone, done;
        int index;
        long last;

        Prog(long total, int count, String target, boolean move) {
            this.total = total;
            this.count = count;
            this.target = target;
            this.move = move;
        }

        @Override public boolean stopped() {
            return stop;
        }

        @Override public void file(String source, long size) {
            path = source;
            fileSize = size;
            fileDone = 0;
            index = Math.min(count, index + 1);
            send(true);
        }

        @Override public void bytes(long n) {
            fileDone += n;
            done += n;
            send(false);
        }

        void send(boolean now) {
            long t = SystemClock.uptimeMillis();
            if (!now && t - last < TICK_MS) return;
            last = t;
            Intent i = new Intent(ACTION_PROGRESS).setPackage(getPackageName());
            i.putExtra("name", new File(path).getName())
                    .putExtra("file", pct(fileDone, fileSize))
                    .putExtra("total", pct(done, total))
                    .putExtra("path", path)
                    .putExtra("fileDone", fileDone)
                    .putExtra("fileSize", fileSize)
                    .putExtra("done", done)
                    .putExtra("bytes", total)
                    .putExtra("index", Math.max(1, index))
                    .putExtra("count", Math.max(1, count))
                    .putExtra("target", target)
                    .putExtra("move", move);
            sendBroadcast(i);
        }
    }

    private static int pct(long a, long b) {
        if (b <= 0) return 100;
        return (int) Math.max(0, Math.min(100, a * 100 / b));
    }
}
