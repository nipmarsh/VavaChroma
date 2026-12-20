package org.vavachroma.toolbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Turns the projector off when the HDMI source (streaming box, console…) goes to sleep: the firmware ignores the CEC
 * <Standby> it receives. The work is done by assets/chroma-cec-standby.sh, which needs the shell user (dumpsys, input):
 * at boot this receiver copies it out of the APK and starts it through the projector's own ADB (LocalAdb).
 */
public class CecStandby extends BroadcastReceiver {
    static final String TAG = "ChromaCec";
    private static final String SCRIPT = "chroma-cec-standby.sh";
    private static final String TARGET = "/data/local/tmp/" + SCRIPT;
    /** root/install.sh: the watcher then runs as root from init, this app has nothing to start. */
    private static final String ROOT_INSTALL = "/system/etc/init/chroma.rc";

    /**
     * Only on VAVA's Android 9, where the projector ignores the source's CEC standby. The Chroma Android 13
     * build turns off with the source by itself and sets the power-on settings at start: the watcher would
     * do it a second time.
     */
    static boolean needed() {
        return android.os.Build.VERSION.SDK_INT < 29;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action) && !Intent.ACTION_BOOT_COMPLETED.equals(action)) return;
        if (!needed()) return;
        // No goAsync(): the background broadcast queue is serial and already clogged at boot on this firmware;
        // holding it would delay every app after us (and our own LightRestore broadcast).
        Context app = context.getApplicationContext();
        new Thread(() -> {
            // adbd may come up a little after BOOT_COMPLETED: a few tries
            for (int i = 0; i < 6; i++) {
                try {
                    Log.i(TAG, "boot (" + action.substring(action.lastIndexOf('.') + 1) + "): " + start(app).trim());
                    break;
                } catch (Exception e) {
                    Log.w(TAG, "boot: try " + (i + 1) + " failed: " + e);
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) { break; }
                }
            }
        }).start();
    }

    /** Copies the script where the shell user can run it and starts it (it exits at once if already running). */
    static String start(Context context) throws Exception {
        File dir = context.getExternalFilesDir(null); // /sdcard/Android/data/<package>/files: readable by shell
        if (dir == null) throw new IllegalStateException("internal storage unavailable");
        File copy = new File(dir, SCRIPT);
        try (InputStream in = context.getAssets().open(SCRIPT); OutputStream out = new FileOutputStream(copy)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        // A new version of the script (Toolbox updated) replaces the running one. setsid, not nohup: with nohup the
        // adb shell stream stays open until the timeout.
        return LocalAdb.shell("if [ -f " + ROOT_INSTALL + " ]; then echo 'root install: the system runs it'; exit; fi;"
                + " if ! cmp -s '" + copy.getAbsolutePath() + "' " + TARGET + "; then"
                + " [ -f " + TARGET + " ] && sh " + TARGET + " stop; cp '" + copy.getAbsolutePath() + "' " + TARGET + "; fi"
                + " && if sh " + TARGET + " status; then echo 'already running'; else"
                + " setsid sh " + TARGET + " </dev/null >/dev/null 2>&1 & sleep 1; sh " + TARGET + " status && echo 'started'; fi",
                15000);
    }

    /** One line for the menu: running or not. */
    static String status() {
        try {
            return LocalAdb.shell("sh " + TARGET + " status >/dev/null 2>&1 && echo 'running' || echo 'stopped'", 5000)
                    .trim();
        } catch (Exception e) {
            return "unknown (" + e.getMessage() + ")";
        }
    }
}
