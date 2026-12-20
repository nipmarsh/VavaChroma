package org.prism.projector;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.prism.projector.core.HomeChoice;

/**
 * The writes of Personalization > Interface (moved here from VavaMenu's Home, which is no longer in the image): store
 * the home screen choice and hide the one not chosen ({@link #apply}), and the two optional downloads, each from its
 * developer and installed only when the APK's signer matches the developer's (signer pins {@code *_SIGNER}: SHA-256 of
 * the APK signing certificate, not TLS pinning; HTTPS uses the system CAs, redirects must stay on HTTPS):
 * <ul>
 * <li>Projectivy Launcher (closed source, not ours to redistribute: never in the image), from its developer's GitHub
 *     releases;</li>
 * <li>Aptoide TV app store, from Aptoide's own servers (checked against its MD5 and signing certificate); it gets its
 *     storage permission once installed.</li>
 * </ul>
 * One download at a time, process-wide ({@link #start}): it runs on its own thread and survives the Interface screen
 * (Home pressed meanwhile); a new screen attaches to it ({@link #listen}). Other blocking calls: off the main thread. Prism holds INSTALL_PACKAGES, MANAGE_USERS (hide) and
 * GRANT_RUNTIME_PERMISSIONS (privapp-permissions-prism.xml; the last by the platform certificate).
 */
final class HomeDownloads {
    static final String PROJECTIVY_PKG = HomeScreens.PROJECTIVY_PKG;
    static final String APTOIDE_PKG = HomeScreens.APTOIDE_PKG;
    /** The Aptoide TV download's name in {@link #start} (not a home screen choice). */
    static final String APTOIDE = "aptoide";

    // The developer's update file names the current release; the fixed release is the fallback.
    private static final String CONFIG_URL =
            "https://raw.githubusercontent.com/spocky/miproja1/master/generic.v3.json";
    private static final String FALLBACK_URL =
            "https://github.com/spocky/miproja1/releases/download/4.74/ProjectivyLauncher-4.74-c101-xda-release.apk";
    /** Signer pin: SHA-256 of Projectivy's APK signing certificate (release 4.74 from the developer's GitHub). */
    static final String PROJECTIVY_SIGNER =
            "F6697BF4082EE97511E4DE07863193884A015B7AB5860430321BDA1042B0AADD";

    // Aptoide's public store API names the current file; the 5.1.3 file is the fallback.
    private static final String APTOIDE_META_URL =
            "https://ws75.aptoide.com/api/7/app/getMeta?package_name=" + APTOIDE_PKG;
    private static final String APTOIDE_FALLBACK_URL =
            "https://pool.apk.aptoide.com/carolyne-silva/cm-aptoidetv-pt-542-72049303-6212d8ef0991eaf05b32f8f0141dadb8.apk";
    private static final String APTOIDE_POOL = "https://pool.apk.aptoide.com/";
    /** Signer pin: SHA-256 of Aptoide TV's APK signing certificate (official 5.1.3, owner ST=Portugal). */
    static final String APTOIDE_SIGNER =
            "73534D45C1345A4783C7EFF2CF6038551AB5FDF09673F32C68C3B0864BAA80E4";

    private HomeDownloads() {}

    /** Installed, hidden or not (a hidden Projectivy is kept with its settings until chosen again). */
    static boolean isInstalled(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Saves the choice ("prism" or "projectivy", {@link HomeChoice#storable}) and hides the home screen not chosen:
     * Projectivy is hidden unless chosen (kept with its settings, gone from every app list). Projectivy must be
     * installed already. Returns false for a value that may not be stored.
     */
    static boolean apply(Context c, String choice) {
        if (!HomeChoice.storable(choice)) {
            Log.w(HomeForwarder.TAG, "home choice " + choice + " refused");
            return false;
        }
        boolean projectivy = HomeChoice.PROJECTIVY.equals(choice);
        if (isInstalled(c, PROJECTIVY_PKG)) {
            try {
                c.getPackageManager().setApplicationHiddenSettingAsUser(PROJECTIVY_PKG, !projectivy,
                        Process.myUserHandle());
            } catch (RuntimeException e) {
                Log.w(HomeForwarder.TAG, "Projectivy not " + (projectivy ? "shown" : "hidden") + ": " + e);
            }
        }
        Settings.Global.putString(c.getContentResolver(), HomeChoice.KEY, choice);
        Log.i(HomeForwarder.TAG, "home screen: " + choice);
        return true;
    }

    interface Progress {
        void update(int percent);
    }

    /** The Interface screen's view of the running download; called on the main thread. */
    interface Listener {
        void progress(String what, int percent);

        void done(String what, String err);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static String running;      // HomeChoice.PROJECTIVY or APTOIDE while a download runs, else null
    private static String queued;       // the setup's second download (Aptoide TV after Projectivy), started when one ends
    private static int percent;
    private static Listener listener;

    /** What is downloading now (HomeChoice.PROJECTIVY or APTOIDE), or null. */
    static synchronized String running() {
        return running;
    }

    static synchronized int percent() {
        return percent;
    }

    /** Attaches the screen that shows the running download. */
    static synchronized void listen(Listener l) {
        listener = l;
    }

    /** Detaches {@code l} when it is still the attached one (a closing screen). */
    static synchronized void detach(Listener l) {
        if (listener == l) listener = null;
    }

    private static synchronized Listener listener() {
        return listener;
    }

    /**
     * The setup's downloads: {@code what} starts now, or when the running one ends (one waiting at most; the setup asks
     * for two at most). Returns false for an unknown name or when one is waiting already.
     */
    static boolean queue(Context c, String what) {
        if (!HomeChoice.PROJECTIVY.equals(what) && !APTOIDE.equals(what)) return false;
        synchronized (HomeDownloads.class) {
            if (running != null) {
                if (queued != null || what.equals(running)) return false;
                queued = what;
                Log.i(HomeForwarder.TAG, what + " download queued after " + running);
                return true;
            }
        }
        return start(c, what, listener());
    }

    /**
     * Starts the Projectivy or Aptoide TV download and install. Returns false when one is already running (one at a
     * time). The result does not need the screen: a Projectivy install stores the choice itself (and a failure with
     * no choice yet stores Prism), so Home during the download loses nothing.
     */
    static boolean start(Context c, String what, Listener l) {
        if (!HomeChoice.PROJECTIVY.equals(what) && !APTOIDE.equals(what)) return false;
        synchronized (HomeDownloads.class) {
            if (running != null) return false;
            running = what;
            percent = 0;
            listener = l;
        }
        Context app = c.getApplicationContext();
        new Thread(() -> {
            String err = "stopped";
            try {
                try {
                    err = HomeChoice.PROJECTIVY.equals(what) ? installProjectivy(app, HomeDownloads::progress)
                            : installAptoide(app, HomeDownloads::progress);
                } catch (RuntimeException e) {
                    err = String.valueOf(e.getMessage());
                }
                Log.i(HomeForwarder.TAG, what + " download: " + (err == null ? "done" : err));
                if (HomeChoice.PROJECTIVY.equals(what)) {
                    try {
                        if (err == null) apply(app, HomeChoice.PROJECTIVY);
                        else if (HomeScreens.chosen(app) == null) apply(app, HomeChoice.PRISM);
                    } catch (RuntimeException e) {
                        Log.w(HomeForwarder.TAG, "home choice not stored: " + e);
                    }
                }
            } finally {
                final String next;
                synchronized (HomeDownloads.class) {
                    running = null;              // always: a later download is never refused by a dead one
                    next = queued;
                    queued = null;
                }
                final String e = err;
                MAIN.post(() -> {
                    Listener now = listener();
                    if (now != null) now.done(what, e);
                    if (next != null) start(app, next, listener());    // after done(): a screen sees one end, then the next start
                });
            }
        }, "prism-home-download").start();
        return true;
    }

    private static void progress(int pct) {
        synchronized (HomeDownloads.class) {
            if (pct == percent) return;
            percent = pct;
        }
        MAIN.post(() -> {
            Listener now = listener();
            String what = running();
            if (now != null && what != null) now.progress(what, pct);
        });
    }

    /** Downloads and installs Projectivy. Returns null when done, else the reason it failed. */
    static String installProjectivy(Context c, Progress p) {
        if (isInstalled(c, PROJECTIVY_PKG)) {
            c.getPackageManager().setApplicationHiddenSettingAsUser(PROJECTIVY_PKG, false,
                    Process.myUserHandle());
            return null;
        }
        File apk = new File(c.getCacheDir(), "projectivy.apk");
        try {
            String url = FALLBACK_URL;
            try {
                JSONObject cfg = new JSONObject(new String(fetch(CONFIG_URL, null, null), "UTF-8"));
                String u = cfg.optString("toolsUrl", "");
                if (u.startsWith("https://github.com/spocky/")) url = u;
            } catch (Exception e) {
                Log.w(HomeForwarder.TAG, "release list unavailable, using " + FALLBACK_URL, e);
            }
            Log.i(HomeForwarder.TAG, "downloading " + url);
            fetch(url, apk, p);
            String why = checkSigner(c, apk, PROJECTIVY_PKG, PROJECTIVY_SIGNER);
            if (why != null) return why;
            return install(c, apk, PROJECTIVY_PKG);
        } catch (Exception e) {
            Log.w(HomeForwarder.TAG, "Projectivy download failed", e);
            return "download: " + e.getMessage();
        } finally {
            apk.delete();
        }
    }

    /**
     * Aptoide TV asks for storage (WRITE_EXTERNAL_STORAGE, to keep its downloads) as it starts. Android 9 did not
     * show that dialog for the projector's apps; the ones in the image get it from
     * /system/etc/default-permissions, which Android only applies to system apps, so it is granted here.
     */
    private static void grantAptoideStorage(Context c) {
        try {
            c.getPackageManager().grantRuntimePermission(APTOIDE_PKG,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE, Process.myUserHandle());
        } catch (Exception e) {
            Log.w(HomeForwarder.TAG, "Aptoide storage permission not granted", e);
        }
    }

    /** Downloads and installs Aptoide TV. Returns null when done, else the reason it failed. */
    static String installAptoide(Context c, Progress p) {
        if (isInstalled(c, APTOIDE_PKG)) return null;
        File apk = new File(c.getCacheDir(), "aptoide.apk");
        try {
            String url = APTOIDE_FALLBACK_URL, md5 = null;
            try {
                JSONObject d = new JSONObject(new String(fetch(APTOIDE_META_URL, null, null), "UTF-8"))
                        .getJSONObject("data");
                JSONObject f = d.getJSONObject("file");
                String u = f.optString("path", "");
                if (APTOIDE_PKG.equals(d.optString("package")) && u.startsWith(APTOIDE_POOL)) {
                    url = u;
                    md5 = f.optString("md5sum", null);
                }
            } catch (Exception e) {
                Log.w(HomeForwarder.TAG, "Aptoide store answer unavailable, using " + APTOIDE_FALLBACK_URL, e);
            }
            Log.i(HomeForwarder.TAG, "downloading " + url);
            fetch(url, apk, p);
            if (md5 != null && !md5.equalsIgnoreCase(digest("MD5", apk))) return "damaged download";
            String why = checkSigner(c, apk, APTOIDE_PKG, APTOIDE_SIGNER);
            if (why != null) return why;
            String err = install(c, apk, APTOIDE_PKG);
            if (err == null) grantAptoideStorage(c);
            return err;
        } catch (Exception e) {
            Log.w(HomeForwarder.TAG, "Aptoide download failed", e);
            return "download: " + e.getMessage();
        } finally {
            apk.delete();
        }
    }

    private static String digest(String algo, File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance(algo);
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private static byte[] fetch(String url, File to, Progress p) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setInstanceFollowRedirects(false);
            int code = h.getResponseCode();
            if (code >= 300 && code < 400) {
                url = h.getHeaderField("Location");
                h.disconnect();
                if (url == null || !url.startsWith("https://")) throw new Exception("bad redirect");
                continue;
            }
            if (code != 200) throw new Exception("HTTP " + code);
            long total = h.getContentLengthLong();
            try (InputStream in = h.getInputStream();
                 OutputStream out = to != null ? new FileOutputStream(to) : new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (p != null && total > 0) p.update((int) (done * 100 / total));
                }
                return to != null ? null : ((java.io.ByteArrayOutputStream) out).toByteArray();
            } finally {
                h.disconnect();
            }
        }
        throw new Exception("too many redirects");
    }

    private static String checkSigner(Context c, File apk, String pkg, String signer) throws Exception {
        PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(apk.getPath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (pi == null || pi.signingInfo == null) return "not a valid app file";
        if (!pkg.equals(pi.packageName)) return "unexpected app " + pi.packageName;
        for (Signature s : pi.signingInfo.getApkContentsSigners()) {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray());
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02X", b));
            if (signer.contentEquals(hex)) return null;
            Log.w(HomeForwarder.TAG, pkg + " signer " + hex + " is not the developer's");
        }
        return "not signed by its developer";
    }

    private static String install(Context c, File apk, String pkg) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(pkg);
        int id = pi.createSession(sp);
        final String action = "org.prism.projector.INSTALLED." + id;
        final int[] status = {PackageInstaller.STATUS_FAILURE};
        final String[] msg = {"no answer"};
        final CountDownLatch done = new CountDownLatch(1);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }
                status[0] = s;
                msg[0] = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                done.countDown();
            }
        };
        c.registerReceiver(r, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        boolean committed = false;
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = s.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            PendingIntent pend = PendingIntent.getBroadcast(c, id,
                    new Intent(action).setPackage(c.getPackageName()),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            s.commit(pend.getIntentSender());
            committed = true;
            if (!done.await(180, TimeUnit.SECONDS)) return "install: no answer";
        } catch (Exception e) {
            if (!committed) abandon(pi, id);     // the write failed: drop the session and its staged file now
            throw e;
        } finally {
            c.unregisterReceiver(r);
        }
        Log.i(HomeForwarder.TAG, pkg + " install: " + status[0] + " " + msg[0]);
        return status[0] == PackageInstaller.STATUS_SUCCESS ? null : "install: " + msg[0];
    }

    private static void abandon(PackageInstaller pi, int id) {
        try {
            pi.abandonSession(id);
        } catch (RuntimeException e) {
            Log.w(HomeForwarder.TAG, "install session " + id + " not abandoned: " + e);
        }
    }
}
