package org.chroma.vavamenu;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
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

/**
 * The home screen choice: Prism Home or Projectivy Launcher. Only the chosen one is reachable;
 * Projectivy is hidden unless chosen and comes back only through Settings > Interface (InterfaceActivity).
 *
 * VAVA's home stub (ProjectorSettings' HomeActivity) stays Android's home app, so its own job (start
 * on an HDMI input when the user chose one) keeps working; it sends Home to HomeForwarder, which opens
 * the chosen home screen.
 *
 * Projectivy is closed source and not ours to redistribute: it is never in the image. When the user
 * picks it, it is downloaded from its developer's own GitHub releases and installed only if it is
 * signed with the developer's certificate.
 */
final class Home {
    static final String TAG = "VavaHome";
    /** Settings.Global key: "prism", "vava" or "projectivy"; unset means prism. */
    static final String KEY = "chroma_home";
    static final String PRISM = "prism";
    /** An old stored value; it behaves as {@link #PRISM} now that VAVA's launcher is no longer in the image. */
    static final String VAVA = "vava";
    static final String PROJECTIVY = "projectivy";

    /** Last resort home: VavaMenu's quick menu (inputs, apps, settings). Always present, never a loop. */
    static final ComponentName MENU = new ComponentName("org.chroma.vavamenu", "org.chroma.vavamenu.MenuActivity");
    static final String PROJECTIVY_PKG = "com.spocky.projengmenu";
    static final ComponentName PRISM_HOME = new ComponentName("org.prism.projector", "org.prism.projector.HomeActivity");
    static final String PRISM_PKG = "org.prism.projector";
    // Prism's crash guard keys (Settings.Global), read here only
    private static final String PRISM_STARTS = "prism_home_starts";
    private static final String PRISM_VERSION = "prism_home_version";

    // The developer's update file names the current release; the fixed release is the fallback.
    private static final String CONFIG_URL =
            "https://raw.githubusercontent.com/spocky/miproja1/master/generic.v3.json";
    private static final String FALLBACK_URL =
            "https://github.com/spocky/miproja1/releases/download/4.74/ProjectivyLauncher-4.74-c101-xda-release.apk";
    /** SHA-256 of Projectivy's signing certificate (release 4.74 from the developer's GitHub). */
    private static final String PROJECTIVY_CERT =
            "F6697BF4082EE97511E4DE07863193884A015B7AB5860430321BDA1042B0AADD";

    /** Aptoide TV app store: optional, never in the image; downloaded from Aptoide's own servers when asked. */
    static final String APTOIDE_PKG = "cm.aptoidetv.pt";
    // Aptoide's public store API names the current file; the 5.1.3 file is the fallback.
    private static final String APTOIDE_META_URL =
            "https://ws75.aptoide.com/api/7/app/getMeta?package_name=" + APTOIDE_PKG;
    private static final String APTOIDE_FALLBACK_URL =
            "https://pool.apk.aptoide.com/carolyne-silva/cm-aptoidetv-pt-542-72049303-6212d8ef0991eaf05b32f8f0141dadb8.apk";
    private static final String APTOIDE_POOL = "https://pool.apk.aptoide.com/";
    /** SHA-256 of Aptoide TV's signing certificate (official 5.1.3, owner ST=Portugal). */
    private static final String APTOIDE_CERT =
            "73534D45C1345A4783C7EFF2CF6038551AB5FDF09673F32C68C3B0864BAA80E4";

    private Home() {}

    static String chosen(Context c) {
        return Settings.Global.getString(c.getContentResolver(), KEY);
    }

    static boolean isInstalled(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static boolean installedNow(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static int globalInt(Context c, String key, int def) {
        return Settings.Global.getInt(c.getContentResolver(), key, def);
    }

    /** Prism's Home has started twice without a drawn frame, with the installed Prism build. */
    static boolean prismFailing(Context c) {
        try {
            long v = c.getPackageManager().getPackageInfo(PRISM_PKG, 0).getLongVersionCode();
            return globalInt(c, PRISM_STARTS, 0) >= 2 && globalInt(c, PRISM_VERSION, -1) == (int) v;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    /**
     * The home screen Home leads to. The rule is a copy of Prism's {@code HomeChoice.target}; the two must stay the
     * same: Projectivy only when chosen and present; if Prism's Home keeps failing
     * (HomeStartGuard), Projectivy if present, else the menu ({@link #MENU}); otherwise (unset, "prism", a stored
     * "vava", unknown) Prism's Home.
     */
    static ComponentName target(Context c) {
        String chosen = chosen(c);
        ComponentName projectivy = null;
        // same "installed" check as Prism's BootHomeActivity: getPackageInfo(pkg, 0) (a hidden package is not installed)
        if (installedNow(c, PROJECTIVY_PKG)) {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(PROJECTIVY_PKG);
            android.content.pm.ResolveInfo ri = c.getPackageManager().resolveActivity(i, 0);
            if (ri != null && ri.activityInfo != null) {
                projectivy = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
            }
        }
        if (PROJECTIVY.equals(chosen)) {
            if (projectivy != null) return projectivy;
            Log.w(TAG, "Projectivy chosen but not found");
        }
        if (prismFailing(c)) {
            Log.w(TAG, "Prism Home keeps failing: fallback");
            if (projectivy != null) return projectivy;
            return MENU;
        }
        return PRISM_HOME;
    }

    /** Saves the choice and hides the other home screen. Projectivy must be installed already. */
    static void apply(Context c, String choice) {
        PackageManager pm = c.getPackageManager();
        boolean projectivy = PROJECTIVY.equals(choice);   // "prism" (and an old "vava") hide Projectivy
        if (isInstalled(c, PROJECTIVY_PKG)) {
            // hidden = kept with its settings, but gone from every app list until chosen again
            pm.setApplicationHiddenSettingAsUser(PROJECTIVY_PKG, !projectivy, Process.myUserHandle());
        }
        Settings.Global.putString(c.getContentResolver(), KEY, choice);
        Log.i(TAG, "home screen: " + choice);
    }

    interface Progress {
        void update(int percent);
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
                Log.w(TAG, "release list unavailable, using " + FALLBACK_URL, e);
            }
            Log.i(TAG, "downloading " + url);
            fetch(url, apk, p);
            String why = checkSigner(c, apk, PROJECTIVY_PKG, PROJECTIVY_CERT);
            if (why != null) return why;
            return install(c, apk, PROJECTIVY_PKG);
        } catch (Exception e) {
            Log.w(TAG, "Projectivy download failed", e);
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
            Log.w(TAG, "Aptoide storage permission not granted", e);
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
                Log.w(TAG, "Aptoide store answer unavailable, using " + APTOIDE_FALLBACK_URL, e);
            }
            Log.i(TAG, "downloading " + url);
            fetch(url, apk, p);
            if (md5 != null && !md5.equalsIgnoreCase(digest("MD5", apk))) return "damaged download";
            String why = checkSigner(c, apk, APTOIDE_PKG, APTOIDE_CERT);
            if (why != null) return why;
            String err = install(c, apk, APTOIDE_PKG);
            if (err == null) grantAptoideStorage(c);
            return err;
        } catch (Exception e) {
            Log.w(TAG, "Aptoide download failed", e);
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

    private static String checkSigner(Context c, File apk, String pkg, String cert) throws Exception {
        PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(apk.getPath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (pi == null || pi.signingInfo == null) return "not a valid app file";
        if (!pkg.equals(pi.packageName)) return "unexpected app " + pi.packageName;
        for (Signature s : pi.signingInfo.getApkContentsSigners()) {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray());
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02X", b));
            if (cert.contentEquals(hex)) return null;
            Log.w(TAG, pkg + " signer " + hex + " is not the developer's");
        }
        return "not signed by its developer";
    }

    private static String install(Context c, File apk, String pkg) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(pkg);
        int id = pi.createSession(sp);
        final String action = "org.chroma.vavamenu.INSTALLED." + id;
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
            if (!done.await(180, TimeUnit.SECONDS)) return "install: no answer";
        } finally {
            c.unregisterReceiver(r);
        }
        Log.i(TAG, pkg + " install: " + status[0] + " " + msg[0]);
        return status[0] == PackageInstaller.STATUS_SUCCESS ? null : "install: " + msg[0];
    }
}
