package org.prism.projector;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

import org.prism.projector.core.OtaCheck;
import org.prism.projector.core.OtaHosts;

/**
 * What the update check keeps between runs:
 * <ul>
 * <li>Settings.Global {@code prism_ota_auto_check}: "0" = the daily check is off; absent or anything else = on.</li>
 * <li>Settings.Global {@code prism_ota_last_check}: wall-clock ms of the last check that ran (any result).</li>
 * <li>Settings.Global {@code prism_ota_etag}: the ETag of the cached manifest (sent as If-None-Match).</li>
 * <li>Settings.Global {@code prism_ota_rate_limited_at}: ms of GitHub's last 403/429; no request for a day after it
 *     ({@link org.prism.projector.core.OtaSchedule#requestAllowed}).</li>
 * <li>Settings.Global {@code prism_ota_last_manual}: ms of the last "Check now" by hand (60 s cool-down).</li>
 * <li>Settings.Global {@code prism_ota_none_published}: "1" while the last answer was "no update file" (404/410).</li>
 * <li>The last verified {@code ota.json} + {@code ota.json.sig}, as files in Prism's no-backup dir ({@code ota/}).
 *     They are re-verified each time they are read ({@link OtaCheck#fromCache}).</li>
 * </ul>
 * And the build's fixed inputs: the public key {@code /system/etc/chroma/ota-pub.bin} (32 bytes), the running serial
 * {@code ro.chroma.ota.serial}, and the release base (on a debuggable build {@code persist.chroma.ota.base} may
 * replace it; a user build always uses {@link OtaCheck#BASE}).
 */
final class OtaStore {
    static final String KEY_AUTO = "prism_ota_auto_check";
    static final String KEY_LAST = "prism_ota_last_check";
    static final String KEY_ETAG = "prism_ota_etag";
    static final String KEY_RATE_LIMITED = "prism_ota_rate_limited_at";
    static final String KEY_LAST_MANUAL = "prism_ota_last_manual";
    /** "1" after a check found no update file in the channel (404/410): shown as up to date until a manifest comes. */
    static final String KEY_NONE = "prism_ota_none_published";
    static final String PUB_PATH = "/system/etc/chroma/ota-pub.bin";
    static final String SERIAL_PROP = "ro.chroma.ota.serial";
    static final String BASE_PROP = "persist.chroma.ota.base";

    private final Context context;
    private final ContentResolver cr;

    OtaStore(Context c) {
        context = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        cr = context.getContentResolver();
    }

    // --- build inputs ---

    static boolean debuggable() {
        return "1".equals(SystemProperties.get("ro.debuggable", ""));
    }

    /** The test base on a debuggable build, else null. */
    static String overrideBase() {
        if (!debuggable()) return null;
        String b = SystemProperties.get(BASE_PROP, "");
        return b.isEmpty() ? null : b;
    }

    /** Where ota.json is fetched from (always ends with '/'). */
    static String base() {
        String o = overrideBase();
        if (o != null && OtaHosts.allowed(o, true, o)) return o.endsWith("/") ? o : o + "/";
        return OtaCheck.BASE;
    }

    /** The 32-byte public key of the image, or null (missing or wrong size: no check is made). */
    static byte[] publicKey() {
        try {
            File f = new File(PUB_PATH);
            if (f.length() != 32) return null;
            byte[] b = Files.readAllBytes(f.toPath());
            return b.length == 32 ? b : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The running build's serial; 0 when the property is missing (then every release is too new to take). */
    static int currentSerial() {
        return SystemProperties.getInt(SERIAL_PROP, 0);
    }

    // --- settings ---

    boolean autoCheck() {
        return !"0".equals(Settings.Global.getString(cr, KEY_AUTO));
    }

    /** The Settings switch: stores it and schedules or cancels the daily job. */
    void setAutoCheck(boolean on) {
        put(KEY_AUTO, on ? "1" : "0");
        OtaCheckJob.apply(context);
    }

    long lastCheck() {
        return getLong(KEY_LAST);
    }

    /** When GitHub last answered 403/429 (0 = never). */
    long rateLimitedAt() {
        return getLong(KEY_RATE_LIMITED);
    }

    /**
     * A 403/429 outside a check (a release asset, the release notes): records the day without requests only; the last
     * check's time ({@link #lastCheck}) moves only with a real check ({@link #save}).
     */
    void setRateLimited(long now) {
        put(KEY_RATE_LIMITED, Long.toString(now));
    }

    long lastManual() {
        return getLong(KEY_LAST_MANUAL);
    }

    void setLastManual(long now) {
        put(KEY_LAST_MANUAL, Long.toString(now));
    }

    private long getLong(String key) {
        try {
            String s = Settings.Global.getString(cr, key);
            return s == null ? 0 : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The saved ETag, only while the manifest it belongs to is cached. */
    String etag() {
        String e = Settings.Global.getString(cr, KEY_ETAG);
        if (e == null || e.isEmpty() || !jsonFile().isFile() || !sigFile().isFile()) return null;
        return e;
    }

    // --- results ---

    /**
     * Records a check: the time always; the time of a 403/429 (RATE_LIMITED); a verified manifest, its signature and its
     * ETag when there is one; "no update file published" (NONE) drops the cache and is remembered until a manifest comes.
     */
    void save(OtaCheck.Result r, long now) {
        put(KEY_LAST, Long.toString(now));
        if (r.kind == OtaCheck.Kind.RATE_LIMITED) put(KEY_RATE_LIMITED, Long.toString(now));
        if (r.kind == OtaCheck.Kind.NONE) {
            forget();                              // withdrawn: the cached release is no longer offered
            put(KEY_NONE, "1");
            return;
        }
        if (r.manifest == null || r.json == null || r.sig == null) return;
        put(KEY_NONE, null);
        put(KEY_ETAG, null);                       // never an ETag next to files it does not describe
        if (write(jsonFile(), r.json) && write(sigFile(), r.sig)) {
            put(KEY_ETAG, r.etag);
        } else {
            forget();
        }
    }

    /**
     * The verdict of the cached manifest for this build (NONE after a "no update file" answer; FAILED when there is
     * none or it is no longer valid).
     */
    OtaCheck.Result cached(byte[] pub, int serial) {
        if ("1".equals(Settings.Global.getString(cr, KEY_NONE)) && !jsonFile().isFile()) {
            return OtaCheck.Result.of(OtaCheck.Kind.NONE);
        }
        return OtaCheck.fromCache(readOrNull(jsonFile()), readOrNull(sigFile()), pub, serial);
    }

    /** Drops the cache and the ETag, so the next check fetches the manifest again. */
    void forget() {
        put(KEY_ETAG, null);
        jsonFile().delete();
        sigFile().delete();
    }

    private File dir() {
        return new File(context.getNoBackupFilesDir(), "ota");
    }

    private File jsonFile() {
        return new File(dir(), OtaCheck.JSON_NAME);
    }

    private File sigFile() {
        return new File(dir(), OtaCheck.SIG_NAME);
    }

    private static byte[] readOrNull(File f) {
        try {
            if (!f.isFile() || f.length() > OtaCheck.BODY_MAX) return null;
            return Files.readAllBytes(f.toPath());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Write to a temp file, sync, rename over the old one. */
    private boolean write(File f, byte[] b) {
        File d = f.getParentFile();
        if (!d.isDirectory() && !d.mkdirs()) return false;
        File tmp = new File(d, f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(b);
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            return false;
        }
        if (tmp.renameTo(f)) return true;
        tmp.delete();
        return false;
    }

    private void put(String key, String value) {
        try {
            Settings.Global.putString(cr, key, value);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota store " + key + ": " + e);
        }
    }
}
