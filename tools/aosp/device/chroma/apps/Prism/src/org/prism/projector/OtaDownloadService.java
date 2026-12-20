package org.prism.projector;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.prism.projector.core.OtaRequest;
import org.prism.projector.core.OtaCheck;
import org.prism.projector.core.OtaDownloadRules;
import org.prism.projector.core.OtaDownloadRules.Fault;
import org.prism.projector.core.OtaDownloadRules.Recheck;
import org.prism.projector.core.OtaDownloadRules.Reply;
import org.prism.projector.core.OtaDownloadRules.Step;
import org.prism.projector.core.OtaManifest;
import org.prism.projector.core.OtaResume;
import org.prism.projector.core.OtaSchedule;
import org.prism.projector.core.OtaSpace;
import org.prism.projector.core.OtaStatus;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

/**
 * Downloads a release into {@code /data/chroma/ota/incoming/} (made by the root helper, owned by Prism, 0700), in the
 * foreground (dataSync) while it runs. Not exported: only Prism starts it (the Software update screen's Download).
 * <ul>
 * <li>{@link #ACTION_START}: the release is the cached signed manifest ({@link OtaStore#cached}), verified again here
 *     with the image's public key and judged NEWER for this build, else the job ends with {@code download_failed}.
 *     Refuses when {@link OtaSpace#missing} is above 0 ({@code error_no_space}, extra {@code missing} in bytes);
 *     the rollback copy is always counted. One job at a time: a second START while one runs is ignored.</li>
 * <li>{@link #ACTION_STOP}: the user's Pause. The job ends ({@code stopped}), every {@code .part} is kept; START goes
 *     on from there. Both actions may be sent with startForegroundService: every start goes foreground first.</li>
 * </ul>
 * Steps ({@link OtaDownloadRules.Step}): the three assets named in the manifest (each to {@code <name>.part} +
 * {@code <name>.part.meta}, resumed by {@link OtaResume} with {@code Range}/{@code If-Range}, a 206 must carry exactly
 * the rest of the file in {@code Content-Range}; a finished {@code .gz} is fsynced, checked against its signed size
 * and sha256 and renamed from {@code .part}; the apply template is saved as {@code ota-apply.bin}), then each
 * {@code .gz} unpacked to {@code system.img} / {@code boot.img} (space counted again first) and deleted, then the raw
 * sizes and sha256 of the three files checked, then {@code READY} written. {@code ota.json} and {@code ota.json.sig}
 * are written first; an {@code incoming/} holding another release's {@code ota.json} (or files without one) is
 * emptied first. A mismatch: that file and its {@code .part} are deleted ({@code error_verify_failed}). A read error
 * never deletes a file ({@code download_failed}); a write error keeps every verified file and ends
 * {@code error_no_space} with the space missing counted again, or {@code download_failed} when none is missing.
 * <p>The manifest is asked again ({@link OtaCheck#run}) when an asset changed on the server (new ETag, Range
 * ignored), is gone (404/410: the release was withdrawn) or failed {@link OtaDownloadRules#MAX_RETRIES} times
 * ({@link OtaDownloadRules#afterRecheck}): the same signed bytes after a change go on from 0; another release this
 * build can take is cached and the download starts again on it (at most {@link #MAX_RELEASES} times); a release that
 * is no longer newer is cached and the job ends {@code manifest_changed}.
 * <p>GitHub's rate limit: no request at all inside the day after a 403/429 (checked when the job starts and before
 * every request, {@link OtaSchedule#requestAllowed}); an asset answered 403/429 records that day in
 * {@link OtaStore} (as the check does), keeps its {@code .part} and ends {@code download_failed} at once, without
 * retry or manifest re-check.
 * <p>It runs only while {@link OtaDownloadRules#mayRun}: Wi-Fi or Ethernet, nothing playing (an app's sound,
 * {@link AudioManager#isMusicActive}, or a TV input being watched, {@link OtaDownloadRules#tvInUse} on the recent
 * tasks), not in standby ({@link PowerManager#isInteractive}); otherwise it pauses (the {@code .part} fsynced and
 * kept) and goes on by itself when allowed again (unpacking and hashing pause the same way, without the network
 * rule).
 * <p>Requests go through {@link OtaHttp} (GitHub hosts only on every redirect hop, fixed User-Agent, no device data).
 * <p>Progress goes to Prism only ({@link #ACTION_PROGRESS} with setPackage; register the receiver not exported):
 * {@code step} (a {@link Step} name), {@code percent} (of the three downloaded files' total bytes), {@code done},
 * {@code total}, {@code paused} (auto pause), {@code watching} (paused because something plays: the screen says so),
 * {@code no_network} (paused for want of Wi-Fi or Ethernet: the screen says so);
 * the last one has {@code end} true and {@code error} (null when READY
 * was written, else one of the end codes of {@link OtaDownloadRules}, which are not texts: the screen maps them) and
 * {@code missing}.
 */
public class OtaDownloadService extends Service {
    static final String ACTION_START = "org.prism.projector.ota.DOWNLOAD";
    static final String ACTION_STOP = "org.prism.projector.ota.STOP";
    static final String ACTION_PROGRESS = "org.prism.projector.ota.PROGRESS";

    static final File INCOMING = new File("/data/chroma/ota/incoming");
    static final String SYSTEM_IMG = "system.img", BOOT_IMG = "boot.img", APPLY_BIN = "ota-apply.bin";
    static final String READY = "READY";

    private static final String TAG = HardwareGuard.TAG;
    private static final String CHANNEL = "ota_download";
    private static final int NOTIFICATION = 7130;
    private static final long TICK_MS = 500, RULES_MS = 1_000, PAUSE_POLL_MS = 2_000;
    /** Waits between failed requests (bytes received reset the count); then the manifest is asked again. */
    private static final long[] RETRY_MS = {5_000, 15_000, 30_000, 60_000, 120_000};
    /** A download's .part is fsynced at least every this many bytes (a power cut loses at most this much). */
    private static final long SYNC_BYTES = 32L << 20;
    /** New releases taken during one job (a release replaced again and again ends the job). */
    private static final int MAX_RELEASES = 3;
    private static final int BUF = 64 * 1024;

    /** The TV app (HDMI and other inputs' picture) and Prism's home screens, for {@link OtaDownloadRules#tvInUse}. */
    private static final String TV_PKG = "com.mediatek.wwtv.tvcenter";
    private static final Set<String> HOME_CLASSES = new HashSet<>(Arrays.asList(
            "org.prism.projector.HomeActivity", "org.prism.projector.BootHomeActivity",
            "org.prism.projector.HomeAllAppsActivity", "org.prism.projector.TileAppsActivity"));
    private static final int TASKS = 6;

    /** True while a job runs (same process as the screen). */
    static volatile boolean running;
    /** True while the running job waits for {@link OtaDownloadRules#mayRun}. */
    static volatile boolean paused;
    /** True while {@link #paused} because something plays (a TV input watched, or an app's sound). */
    static volatile boolean watching;
    /** True while {@link #paused} because there is no Wi-Fi or Ethernet network (the screen says so). */
    static volatile boolean noNetwork;
    /** Percent of the download, valid while {@link #running}. */
    static volatile int percent;
    /**
     * The last job's end code (null: none, or READY: {@code incoming/READY} tells that) and its missing bytes, kept for
     * the Software update screen opened after the job ended; cleared by the next START and by {@link #forgetEnd}.
     */
    static volatile String lastEnd;
    static volatile long lastMissing;

    private volatile boolean stop;
    /** What the last {@link #mayRun} saw: something plays. */
    private volatile boolean playingSeen;
    /** What the last {@link #mayRun} saw: a network step without Wi-Fi or Ethernet. */
    private volatile boolean noNetworkSeen;
    /** Guards {@link #running}, {@link #lastStartId} and the job's end (foreground removal + stopSelf). */
    private final Object lock = new Object();
    private int lastStartId;

    /** One job's state (only its thread touches it). */
    private final class Job {
        final OtaManifest m;
        final byte[] json, sig, pub;
        final int serial;
        final OtaHttp http = OtaHttp.forDevice();
        /** Where ota.json is asked again; the images come from the version's own release ({@link OtaCheck#assetBase}). */
        final String base = OtaStore.base();
        final String assetBase;
        final long total;
        Step step = Step.DOWNLOAD_SYSTEM;
        long lastTick;
        long missing;

        Job(OtaCheck.Result r, byte[] pub, int serial) {
            m = r.manifest;
            json = r.json;
            sig = r.sig;
            this.pub = pub;
            this.serial = serial;
            assetBase = OtaCheck.assetBase(base, m.version);
            total = m.system.gzSize + m.boot.gzSize + m.applySize;
        }
    }

    private enum Outcome { DONE, VERIFY, FAILED, CHANGED, NEW_RELEASE, NO_SPACE, STOPPED }

    /** A write to {@code incoming/} failed (disk full or I/O error), as opposed to a read or network error. */
    private static final class WriteError extends IOException {
        private static final long serialVersionUID = 1L;

        WriteError(IOException cause) {
            super(cause);
        }
    }

    @Override public IBinder onBind(Intent i) {
        return null;
    }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        String action = in == null ? null : in.getAction();
        synchronized (lock) {
            lastStartId = id;
            // every start may come from startForegroundService: go foreground first, whatever the action
            goForeground();
            if (ACTION_STOP.equals(action) && running) {
                stop = true;
                Log.i(TAG, "ota download: stop asked");
                return START_NOT_STICKY;
            }
            if (running) {
                Log.w(TAG, "ota download: busy, ignored");
                return START_NOT_STICKY;
            }
            if (!ACTION_START.equals(action)) { // STOP with no job, or nothing to do
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf(id);
                return START_NOT_STICKY;
            }
            running = true;
            paused = false;
            watching = false;
            noNetwork = false;
            percent = 0;
            lastEnd = null;
            lastMissing = 0;
            stop = false;
        }
        new Thread(this::job, "ota-download").start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        stop = true;
        super.onDestroy();
    }

    private void job() {
        String err = OtaDownloadRules.ERR_FAILED;
        long missing = 0;
        try {
            for (int release = 0; ; release++) {
                Job job = prepare();
                if (job == null) break;
                Outcome o = run(job);
                missing = job.missing;
                if (o == Outcome.NEW_RELEASE && release + 1 < MAX_RELEASES) {
                    Log.i(TAG, "ota download: starting again on the new release");
                    continue;
                }
                err = endCode(o);
                break;
            }
        } catch (Throwable e) {
            Log.w(TAG, "ota download crashed: " + e);
            err = OtaDownloadRules.ERR_FAILED;
        }
        Log.i(TAG, "ota download end: " + (err == null ? "READY" : err));
        Intent end = new Intent(ACTION_PROGRESS).setPackage(getPackageName());
        end.putExtra("end", true);
        end.putExtra("error", err);
        end.putExtra("missing", missing);
        end.putExtra("percent", percent);
        synchronized (lock) {
            // all under the lock: a START arriving now waits, then finds running false and starts its own job with a
            // newer start id, which stopSelf(lastStartId) here cannot stop
            running = false;
            paused = false;
            watching = false;
            noNetwork = false;
            lastEnd = err;
            lastMissing = err == null ? 0 : missing;
            sendBroadcast(end);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(lastStartId);
        }
    }

    /** The user moved on from the last end (Check now, Download): the screen no longer shows it. */
    static void forgetEnd() {
        if (running) return;
        lastEnd = null;
        lastMissing = 0;
    }

    private static String endCode(Outcome o) {
        switch (o) {
            case DONE: return null;
            case VERIFY: return OtaDownloadRules.ERR_VERIFY;
            case CHANGED: case NEW_RELEASE: return OtaDownloadRules.ERR_CHANGED;
            case NO_SPACE: return OtaDownloadRules.ERR_NO_SPACE;
            case STOPPED: return OtaDownloadRules.ERR_STOPPED;
            default: return OtaDownloadRules.ERR_FAILED;
        }
    }

    /** No text of its own (no approved string for it): the app name and icon only. */
    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true)
                .build();
        try {
            startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            Log.w(TAG, "ota download foreground: " + e);
        }
    }

    /** The cached manifest, verified again with the image's key and NEWER for this build; null if not. */
    private Job prepare() {
        byte[] pub = OtaStore.publicKey();
        int serial = OtaStore.currentSerial();
        if (pub == null) {
            Log.w(TAG, "ota download: no public key");
            return null;
        }
        OtaCheck.Result r = new OtaStore(this).cached(pub, serial);
        if (r.kind != OtaCheck.Kind.AVAILABLE || r.manifest == null || r.json == null || r.sig == null) {
            Log.w(TAG, "ota download: no newer verified manifest (" + r.kind + ")");
            return null;
        }
        Job j = new Job(r, pub, serial);
        if (j.assetBase == null) {          // OtaPolicy already refuses such a version: never seen
            Log.w(TAG, "ota download: no release for version " + r.manifest.version);
            return null;
        }
        return j;
    }

    private Outcome run(Job j) throws IOException {
        if (!OtaSchedule.requestAllowed(System.currentTimeMillis(), new OtaStore(this).rateLimitedAt())) {
            Log.w(TAG, "ota download: inside the rate-limit day, nothing sent");
            return Outcome.FAILED;
        }
        File dir = INCOMING;
        if (!dir.isDirectory() || !dir.canWrite()) {
            Log.w(TAG, "ota download: no incoming folder");
            return Outcome.FAILED;
        }
        new File(dir, READY).delete();
        byte[] have = readSmall(new File(dir, OtaCheck.JSON_NAME));
        if (have == null || !Arrays.equals(have, j.json)) {
            clear(dir); // another release's files, or files without a manifest
        }
        if (!spaceOk(j)) return Outcome.NO_SPACE;
        try {
            writeFile(new File(dir, OtaCheck.JSON_NAME), j.json);
            writeFile(new File(dir, OtaCheck.SIG_NAME), j.sig);
        } catch (WriteError e) {
            return writeFailed(j, e);
        }
        tick(j, true);
        for (Step s = Step.DOWNLOAD_SYSTEM; ; s = OtaDownloadRules.next(s)) {
            j.step = s;
            Outcome o;
            try {
                o = doStep(j, dir, s);
            } catch (WriteError e) {
                o = writeFailed(j, e);
            }
            if (o != Outcome.DONE) return o;
            if (s == Step.READY) return Outcome.DONE;
        }
    }

    /** Counts the space again ({@link #missingNow}); false (and {@code j.missing} set) when some is missing. */
    private boolean spaceOk(Job j) {
        j.missing = missingNow(j);
        if (j.missing > 0) {
            Log.w(TAG, "ota download: " + j.missing + " bytes missing");
            return false;
        }
        return true;
    }

    /** A write failed: the space counted again decides between NO_SPACE and FAILED; every verified file stays. */
    private Outcome writeFailed(Job j, IOException e) {
        j.missing = missingNow(j);
        Log.w(TAG, "ota download: write failed (" + e.getCause() + "), " + j.missing + " bytes missing");
        return OtaDownloadRules.ERR_NO_SPACE.equals(OtaDownloadRules.afterWriteError(j.missing))
                ? Outcome.NO_SPACE : Outcome.FAILED;
    }

    /**
     * {@link OtaSpace#missing} now: free space of /data, files of this release that stay (finished files, and the
     * .parts that will be resumed) counted as already there; rollback/ is root-only, so the full copy is counted,
     * except under the helper's {@code INSTALLED} (until the second good start rollback/ still holds the old system,
     * freed before the new copy is made: {@link OtaSpace#rollbackOnDisk}).
     */
    private long missingNow(Job j) {
        long already = 0;
        File[] files = INCOMING.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName();
                boolean kept = n.endsWith(".part") && partKept(j, f);
                if (OtaSpace.counts(n, j.m, kept)) already += f.length();
            }
        }
        return OtaSpace.missing(INCOMING.getUsableSpace(), j.m, already, OtaSpace.rollbackOnDisk(helperStatus()));
    }

    /** The root helper's status line (null-safe: IDLE when unreadable). */
    private static OtaStatus helperStatus() {
        try (FileInputStream in = new FileInputStream(AboutUpdateActivity.STATUS_PATH)) {
            byte[] b = new byte[OtaStatus.LINE_MAX + 2];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return OtaStatus.parse(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return OtaStatus.IDLE;
        }
    }

    /** Whether this .part will be resumed (its meta matches the signed file): {@link OtaResume#plan}. */
    private static boolean partKept(Job j, File part) {
        String asset = part.getName().substring(0, part.getName().length() - ".part".length());
        long size;
        String sha;
        if (asset.equals(j.m.system.file)) {
            size = j.m.system.gzSize;
            sha = j.m.system.gzSha256;
        } else if (asset.equals(j.m.boot.file)) {
            size = j.m.boot.gzSize;
            sha = j.m.boot.gzSha256;
        } else if (asset.equals(j.m.applyFile)) {
            size = j.m.applySize;
            sha = j.m.applySha256;
        } else {
            return false;
        }
        OtaResume.Meta saved = readMeta(new File(part.getParentFile(), part.getName() + ".meta"));
        OtaResume.Meta wanted = new OtaResume.Meta(j.assetBase + asset, saved == null ? null : saved.etag, size, sha);
        return !OtaResume.plan(saved, part.length(), wanted).truncate;
    }

    private Outcome doStep(Job j, File dir, Step s) throws IOException {
        OtaManifest m = j.m;
        switch (s) {
            case DOWNLOAD_SYSTEM:
                if (new File(dir, SYSTEM_IMG).isFile()) return Outcome.DONE;
                return fetch(j, dir, m.system.file, m.system.file, m.system.gzSize, m.system.gzSha256);
            case DOWNLOAD_BOOT:
                if (new File(dir, BOOT_IMG).isFile()) return Outcome.DONE;
                return fetch(j, dir, m.boot.file, m.boot.file, m.boot.gzSize, m.boot.gzSha256);
            case DOWNLOAD_APPLY:
                return fetch(j, dir, m.applyFile, APPLY_BIN, m.applySize, m.applySha256);
            case GUNZIP_SYSTEM:
                return gunzip(j, new File(dir, m.system.file), new File(dir, SYSTEM_IMG), m.system.size);
            case GUNZIP_BOOT:
                return gunzip(j, new File(dir, m.boot.file), new File(dir, BOOT_IMG), m.boot.size);
            case CHECK: {
                Outcome worst = Outcome.DONE;
                for (Outcome o : new Outcome[] {
                    check(j, new File(dir, SYSTEM_IMG), m.system.size, m.system.sha256),
                    check(j, new File(dir, BOOT_IMG), m.boot.size, m.boot.sha256),
                    check(j, new File(dir, APPLY_BIN), m.applySize, m.applySha256)}) {
                    if (o == Outcome.STOPPED) return o;
                    if (o == Outcome.VERIFY || (o == Outcome.FAILED && worst == Outcome.DONE)) worst = o;
                }
                return worst;
            }
            case READY: {
                Set<String> keep = new HashSet<>(Arrays.asList(OtaCheck.JSON_NAME, OtaCheck.SIG_NAME,
                        SYSTEM_IMG, BOOT_IMG, APPLY_BIN));
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        // the screen's request file is the helper's, not a download file
                        if (!keep.contains(f.getName()) && !OtaRequest.isRequestFile(f.getName())) f.delete();
                    }
                }
                writeFile(new File(dir, READY), new byte[0]);
                return Outcome.DONE;
            }
            default:
                return Outcome.FAILED;
        }
    }

    /**
     * Downloads {@code assetBase + asset} into {@code <asset>.part}, checks its signed size and sha256 and renames it to
     * {@code target}. Already there under {@code target}: nothing to do (it was checked before the rename).
     */
    private Outcome fetch(Job j, File dir, String asset, String target, long size, String sha) throws IOException {
        File done = new File(dir, target);
        if (done.isFile()) return Outcome.DONE;
        File part = new File(dir, asset + ".part");
        File meta = new File(dir, asset + ".part.meta");
        String url = j.assetBase + asset;
        int failures = 0;
        while (true) {
            if (!waitAllowed(j, true)) return Outcome.STOPPED;
            OtaResume.Meta saved = readMeta(meta);
            OtaResume.Plan p = OtaResume.plan(saved, part.length(),
                    new OtaResume.Meta(url, saved == null ? null : saved.etag, size, sha));
            if (p.truncate) {
                part.delete();
                meta.delete();
            }
            if (p.from == size) break; // complete: verify below (a Range past the end would answer 416)
            long from = p.from;
            HttpURLConnection c = null;
            long got = 0;
            boolean pausedNow = false;
            Reply reply = Reply.RETRY;
            final HttpURLConnection[] sent = {null};
            final String ifRange = from > 0 ? saved.etag : null;
            try {
                OtaStore store = new OtaStore(this);
                // nothing is sent inside the day after a 403/429 (OtaSchedule.requestAllowed)
                reply = OtaDownloadRules.request(System.currentTimeMillis(), store.rateLimitedAt(), from,
                        ifRange, new OtaDownloadRules.Request() {
                            @Override public int send() throws IOException {
                                sent[0] = j.http.open(url, null, from > 0 ? from : -1, ifRange);
                                return sent[0].getResponseCode();
                            }

                            @Override public String etag() {
                                return sent[0] == null ? null : sent[0].getHeaderField("ETag");
                            }
                        });
                c = sent[0];
                if (reply == Reply.RATE_LIMITED) {
                    if (c != null) {
                        // GitHub's rate limit: record the day (same setting as the check), keep the .part, stop
                        store.setRateLimited(System.currentTimeMillis());
                    }
                    Log.w(TAG, "ota download: " + asset + (c != null ? " rate limited" : " held: rate-limit day"));
                    return Outcome.FAILED;
                }
                int code = c.getResponseCode();
                String etag = c.getHeaderField("ETag");
                if (reply == Reply.WRITE && code == 206
                        && !OtaResume.contentRangeOk(c.getHeaderField("Content-Range"), from, size)) {
                    reply = Reply.RESTART;
                }
                if (reply == Reply.RECHECK) {
                    c.disconnect();
                    c = null;
                    boolean gaveUp = code == 404 || code == 410;
                    Outcome o = recheck(j, gaveUp);
                    if (o != Outcome.DONE) return o;
                    part.delete();
                    meta.delete();
                    continue;
                }
                if (reply == Reply.RESTART) {
                    part.delete();
                    meta.delete();
                }
                if (reply != Reply.WRITE) throw new IOException("http " + code);
                writeFile(meta, new OtaResume.Meta(url, etag, size, sha).format().getBytes(StandardCharsets.US_ASCII));
                long length = from;
                FileOutputStream out = openOut(part, code == 206);
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[BUF];
                    long nextRules = SystemClock.uptimeMillis() + RULES_MS;
                    long synced = length;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (length + n > size) {
                            Log.w(TAG, "ota download: " + asset + " longer than signed");
                            closeQuietly(out);
                            part.delete();
                            meta.delete();
                            return Outcome.VERIFY;
                        }
                        write(out, buf, n);
                        length += n;
                        got += n;
                        if (length - synced >= SYNC_BYTES) {
                            sync(out);
                            synced = length;
                        }
                        long t = SystemClock.uptimeMillis();
                        if (t >= nextRules) {
                            nextRules = t + RULES_MS;
                            if (stop) {
                                sync(out);
                                return Outcome.STOPPED;
                            }
                            if (!mayRun(true)) {
                                pausedNow = true;
                                break;
                            }
                            tick(j, false);
                        }
                    }
                    sync(out); // also on pause: the .part on disk is what the resume trusts
                } finally {
                    closeQuietly(out);
                }
                if (pausedNow) continue; // waitAllowed at the loop top, then resume from the .part
                if (length != size) throw new IOException("short body " + length + "/" + size);
                break;
            } catch (WriteError e) {
                throw e;
            } catch (IOException e) {
                if (got > 0) failures = 0;
                failures++;
                if (OtaDownloadRules.afterFailures(failures) == Reply.RECHECK) {
                    Log.w(TAG, "ota download: " + asset + " failed " + failures + " times: " + e);
                    Outcome o = recheck(j, true);
                    return o == Outcome.DONE ? Outcome.FAILED : o;
                }
                Log.i(TAG, "ota download: " + asset + " retry after " + e);
                if (!sleep(RETRY_MS[Math.min(failures - 1, RETRY_MS.length - 1)])) return Outcome.STOPPED;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        byte[] h;
        try {
            h = sha256(j, part);
        } catch (IOException e) {
            Log.w(TAG, "ota download: read " + part.getName() + ": " + e); // kept: it may be fine
            return Outcome.FAILED;
        }
        if (h == null) return Outcome.STOPPED;
        if (part.length() != size || !hex(h).equals(sha)) {
            Log.w(TAG, "ota download: " + asset + " does not match the signed manifest");
            part.delete();
            meta.delete();
            return Outcome.VERIFY;
        }
        if (!part.renameTo(done)) throw new WriteError(new IOException("rename " + part.getName()));
        meta.delete();
        tick(j, true);
        return Outcome.DONE;
    }

    /**
     * Asks the signed manifest again ({@link OtaDownloadRules#afterRecheck}). DONE = go on with the same release
     * (the asset starts again from 0). Another release, or no newer one: cached for the screen, {@code incoming/}
     * emptied, NEW_RELEASE (the job starts again on it) or CHANGED.
     */
    private Outcome recheck(Job j, boolean gaveUp) {
        OtaStore store = new OtaStore(this);
        long now = System.currentTimeMillis();
        if (!OtaSchedule.requestAllowed(now, store.rateLimitedAt())) {
            Log.i(TAG, "ota download: manifest not asked again: GitHub rate limit day");
            return Outcome.FAILED;
        }
        OtaCheck.Result r = OtaCheck.run(j.http.withDeadline(OtaHttp.CHECK_LIMIT_MS), j.base, j.pub, j.serial, null);
        // every result is recorded: a RATE_LIMITED one blocks all requests for a day, a manifest is cached
        store.save(r, System.currentTimeMillis());
        boolean same = Arrays.equals(r.json, j.json) && Arrays.equals(r.sig, j.sig);
        Recheck v = OtaDownloadRules.afterRecheck(r.kind, same, gaveUp);
        Log.i(TAG, "ota download: manifest asked again: " + r.kind + ", same " + same + " -> " + v);
        switch (v) {
            case GO_ON:
                return Outcome.DONE;
            case NEW_RELEASE:
            case GONE:
                clear(INCOMING);
                return v == Recheck.NEW_RELEASE ? Outcome.NEW_RELEASE : Outcome.CHANGED;
            default:
                return Outcome.FAILED;
        }
    }

    /**
     * Unpacks {@code gz} to {@code raw} (through a temp file, at most {@code size} bytes), then deletes {@code gz}.
     * The space is counted again first. Faults ({@link OtaDownloadRules#onUnpackFault}): a corrupt gzip deletes the
     * {@code .gz} (VERIFY); a read error keeps it (FAILED); a write error keeps it ({@link WriteError}).
     */
    private Outcome gunzip(Job j, File gz, File raw, long size) throws IOException {
        if (raw.isFile()) return Outcome.DONE;
        if (!gz.isFile()) return Outcome.FAILED;
        File tmp = new File(raw.getParentFile(), raw.getName() + ".tmp");
        tmp.delete();
        if (!spaceOk(j)) return Outcome.NO_SPACE;
        long n = 0;
        Fault fault = null;
        IOException cause = null;
        FileOutputStream out = null;
        try (InputStream in = new GZIPInputStream(new FileInputStream(gz), BUF)) {
            out = openOut(tmp, false);
            byte[] buf = new byte[BUF];
            long nextRules = SystemClock.uptimeMillis() + RULES_MS;
            while (true) {
                int r = in.read(buf);
                if (r <= 0) break;
                n += r;
                if (n > size) break;
                write(out, buf, r);
                long t = SystemClock.uptimeMillis();
                if (t >= nextRules) {
                    nextRules = t + RULES_MS;
                    if (!waitAllowed(j, false)) {
                        closeQuietly(out);
                        tmp.delete();
                        return Outcome.STOPPED;
                    }
                }
            }
            sync(out);
        } catch (WriteError e) {
            fault = Fault.WRITE;
            cause = e;
        } catch (ZipException | EOFException e) {
            fault = Fault.CORRUPT_INPUT;
            cause = e;
        } catch (IOException e) {
            fault = Fault.READ;
            cause = e;
        } finally {
            if (out != null) closeQuietly(out);
        }
        if (fault == null && n != size) fault = Fault.CORRUPT_INPUT; // signed raw size not met: bad content
        if (fault != null) {
            tmp.delete();
            Log.w(TAG, "ota download: unpack " + gz.getName() + ": " + fault + " " + (cause != null ? cause : n));
            switch (OtaDownloadRules.onUnpackFault(fault)) {
                case DELETE_GZ:
                    gz.delete(); // its sha256 was right, yet it does not unpack to the signed size: fetch it again
                    return Outcome.VERIFY;
                case KEEP_GZ_CHECK_SPACE:
                    return writeFailed(j, cause);
                default:
                    return Outcome.FAILED;
            }
        }
        if (!tmp.renameTo(raw)) {
            tmp.delete();
            throw new WriteError(new IOException("rename " + tmp.getName()));
        }
        gz.delete();
        return Outcome.DONE;
    }

    /**
     * Size and sha256 of a final file: DONE; a mismatch deletes it (VERIFY); a read error keeps it (FAILED);
     * STOPPED when stopped (kept).
     */
    private Outcome check(Job j, File f, long size, String sha) {
        if (stop) return Outcome.STOPPED;
        if (!f.isFile() || f.length() != size) {
            Log.w(TAG, "ota download: " + f.getName() + " size " + f.length() + ", signed " + size);
            f.delete();
            return Outcome.VERIFY;
        }
        byte[] h;
        try {
            h = sha256(j, f);
        } catch (IOException e) {
            Log.w(TAG, "ota download: read " + f.getName() + ": " + e);
            return Outcome.FAILED;
        }
        if (h == null) return Outcome.STOPPED;
        if (!hex(h).equals(sha)) {
            Log.w(TAG, "ota download: " + f.getName() + " sha256 does not match");
            f.delete();
            return Outcome.VERIFY;
        }
        return Outcome.DONE;
    }

    /** sha256 of a file, pausing like the rest (local work: no network rule); null when stopped. */
    private byte[] sha256(Job j, File f) throws IOException {
        MessageDigest d;
        try {
            d = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[BUF];
            long nextRules = SystemClock.uptimeMillis() + RULES_MS;
            int r;
            while ((r = in.read(buf)) > 0) {
                d.update(buf, 0, r);
                long t = SystemClock.uptimeMillis();
                if (t >= nextRules) {
                    nextRules = t + RULES_MS;
                    if (!waitAllowed(j, false)) return null;
                }
            }
        }
        return d.digest();
    }

    /** Waits while the rules say no; false when stopped. Broadcasts the pause and its end. */
    private boolean waitAllowed(Job j, boolean network) {
        while (!stop) {
            if (mayRun(network)) {
                if (paused) {
                    paused = false;
                    watching = false;
                    noNetwork = false;
                    tick(j, true);
                }
                return true;
            }
            if (!paused || watching != playingSeen || noNetwork != noNetworkSeen) {
                paused = true;
                watching = playingSeen;
                noNetwork = noNetworkSeen;
                Log.i(TAG, "ota download: paused" + (watching ? " (something plays)" : "")
                        + (noNetwork ? " (no network)" : ""));
                tick(j, true);
            }
            if (!sleep(PAUSE_POLL_MS)) return false;
        }
        return false;
    }

    /** {@link OtaDownloadRules#mayRun} for this device now; {@code network} false = unpack/hash (no network). */
    private boolean mayRun(boolean network) {
        boolean wired = true;
        if (network) {
            wired = false;
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc != null) {
                wired = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            }
        }
        AudioManager am = getSystemService(AudioManager.class);
        PowerManager pm = getSystemService(PowerManager.class);
        boolean playing = (am != null && am.isMusicActive()) || tvInUse();
        playingSeen = playing;
        noNetworkSeen = !wired;
        boolean interactive = pm != null && pm.isInteractive();
        return OtaDownloadRules.mayRun(wired, playing, interactive);
    }

    /**
     * A TV input being watched: the recent tasks' top activities (read only, ActivityManager.getRunningTasks with
     * REAL_GET_TASKS, as HardwareGuard's heat signal and InputsActivity do) through {@link OtaDownloadRules#tvInUse}.
     * A failed read counts as watched (the download waits rather than risk the picture).
     */
    private boolean tvInUse() {
        List<String> tops = new ArrayList<>();
        try {
            ActivityManager am = getSystemService(ActivityManager.class);
            List<ActivityManager.RunningTaskInfo> tasks = am == null ? null : am.getRunningTasks(TASKS);
            if (tasks == null) return true;
            for (ActivityManager.RunningTaskInfo t : tasks) {
                ComponentName top = t.topActivity;
                tops.add(top == null ? null : top.getPackageName() + "/" + top.getClassName());
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "ota download: task list: " + e);
            return true;
        }
        return OtaDownloadRules.tvInUse(tops, getPackageName(), HOME_CLASSES, TV_PKG);
    }

    /** Progress broadcast, at most every {@link #TICK_MS} unless {@code force}. */
    private void tick(Job j, boolean force) {
        long t = SystemClock.uptimeMillis();
        if (!force && t - j.lastTick < TICK_MS) return;
        j.lastTick = t;
        long done = downloaded(j);
        percent = j.total <= 0 ? 0 : (int) Math.min(100, done * 100 / j.total);
        Intent i = new Intent(ACTION_PROGRESS).setPackage(getPackageName());
        i.putExtra("step", j.step.name());
        i.putExtra("percent", percent);
        i.putExtra("done", done);
        i.putExtra("total", j.total);
        i.putExtra("paused", paused);
        i.putExtra("watching", watching);
        i.putExtra("no_network", noNetwork);
        sendBroadcast(i);
    }

    /** Bytes of the three assets on disk: finished files count in full, parts by their length. */
    private static long downloaded(Job j) {
        File d = INCOMING;
        OtaManifest m = j.m;
        long n = 0;
        n += new File(d, SYSTEM_IMG).isFile() || new File(d, m.system.file).isFile()
                ? m.system.gzSize : new File(d, m.system.file + ".part").length();
        n += new File(d, BOOT_IMG).isFile() || new File(d, m.boot.file).isFile()
                ? m.boot.gzSize : new File(d, m.boot.file + ".part").length();
        n += new File(d, APPLY_BIN).isFile() ? m.applySize : new File(d, m.applyFile + ".part").length();
        return n;
    }

    /** Sleeps in short steps; false when stopped. */
    private boolean sleep(long ms) {
        long end = SystemClock.uptimeMillis() + ms;
        while (!stop) {
            long left = end - SystemClock.uptimeMillis();
            if (left <= 0) return true;
            SystemClock.sleep(Math.min(left, 250));
        }
        return false;
    }

    // --- file helpers: every write failure is a WriteError, so it is told apart from read and network errors ---

    private static FileOutputStream openOut(File f, boolean append) throws WriteError {
        try {
            return new FileOutputStream(f, append);
        } catch (IOException e) {
            throw new WriteError(e);
        }
    }

    private static void write(FileOutputStream out, byte[] b, int n) throws WriteError {
        try {
            out.write(b, 0, n);
        } catch (IOException e) {
            throw new WriteError(e);
        }
    }

    private static void sync(FileOutputStream out) throws WriteError {
        try {
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            throw new WriteError(e);
        }
    }

    private static void closeQuietly(FileOutputStream out) {
        try {
            out.close();
        } catch (IOException ignored) {
            // written data was already synced where it matters
        }
    }

    /** Deletes every file in {@code dir} (the folder itself stays: the helper made it). */
    private static void clear(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) if (f.isFile() && !OtaRequest.isRequestFile(f.getName())) f.delete();
        }
    }

    private static OtaResume.Meta readMeta(File meta) {
        byte[] b = readSmall(meta);
        return b == null ? null : OtaResume.Meta.parse(new String(b, StandardCharsets.US_ASCII));
    }

    private static byte[] readSmall(File f) {
        try {
            if (!f.isFile() || f.length() > OtaManifest.JSON_MAX) return null;
            return Files.readAllBytes(f.toPath());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Write to a temp file, sync, rename over the old one. */
    private static void writeFile(File f, byte[] b) throws WriteError {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = openOut(tmp, false);
        try {
            write(out, b, b.length);
            sync(out);
        } catch (WriteError e) {
            closeQuietly(out);
            tmp.delete();
            throw e;
        }
        closeQuietly(out);
        if (tmp.renameTo(f)) return;
        tmp.delete();
        throw new WriteError(new IOException("rename " + tmp.getName()));
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return s.toString();
    }
}
