package org.vavachroma.toolbox;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Back up to USB: copies the projector's partitions to the stick and builds the file that restores VAVA's
 * Android 9 (assets/chroma-backup.sh, run as root through the local ADB). The work is shown as four numbered
 * steps, each with its progress, so that the person in front of the projector always knows where it stands, how
 * long is left, and what to do next.
 */
public class BackupActivity extends Activity {
    /** Copied next to each other where the shell user can read them; the script finds the template there. */
    private static final String[] ASSETS = {"chroma-backup.sh", "restore-header.bin", "restore-tail.bin.gz",
            "restore-layout.txt"};
    private static final String[] STEPS = {
            "Check the USB stick",
            "Copy the projector's system to the stick",
            "Read the copy back and compare it with the projector",
            "Finish"};
    private static final int GREEN = Color.rgb(90, 200, 120), RED = Color.rgb(240, 90, 80),
            AMBER = Color.rgb(255, 190, 60), DIM = Color.rgb(150, 150, 160), TEXT = Color.rgb(210, 210, 220);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView[] stepViews = new TextView[STEPS.length];
    private TextView info, bar, warning, result;
    private Button start;
    private File status;
    private String stick;   // /mnt/media_rw/<id>, what root sees
    private boolean watching;
    private long started, firstDone = -1, firstAt;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status = new File(getExternalFilesDir(null), "backup-status.txt");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(18, 18, 24));
        root.setPadding(64, 36, 64, 36);
        root.addView(text("Back up to USB", 28, Color.WHITE));
        info = text("", 16, TEXT);
        info.setPadding(0, 8, 0, 16);
        root.addView(info);
        for (int i = 0; i < STEPS.length; i++) {
            stepViews[i] = text("", 19, DIM);
            stepViews[i].setPadding(0, 6, 0, 6);
            root.addView(stepViews[i]);
        }
        bar = text("", 19, Color.WHITE);
        bar.setTypeface(Typeface.MONOSPACE);
        bar.setPadding(0, 14, 0, 4);
        root.addView(bar);
        warning = text("", 18, AMBER);
        root.addView(warning);
        result = text("", 17, TEXT);
        result.setPadding(0, 12, 0, 0);
        root.addView(result);
        start = new Button(this);
        start.setText("Start the backup");
        start.setTextSize(20);
        start.setOnClickListener(v -> startBackup());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 20;
        root.addView(start, lp);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(root);
        setContentView(scroll);
        start.requestFocus();

        stick = findStick();
        info.setText(stick == null
                ? "No USB stick found. Plug in a USB stick (FAT32, 4 GB free or more), then open this screen again."
                : "Copies this projector's system to the USB stick, in a folder named chroma-backup, and makes "
                + "from it the file that puts VAVA's Android 9 back. About 15 to 30 minutes, depending on the "
                + "stick. Nothing on the projector is changed. Needs USB debugging on (menu items 1 and 2).");
        start.setEnabled(stick != null);
        steps(0, null);
        if (running()) watch();   // a backup may already be running (screen opened again)
        else if (read(status).startsWith("STEP")) {
            result.setTextColor(AMBER);
            result.setText("The last backup was interrupted before the end. Press Start to do it again.");
        }
    }

    @Override
    protected void onDestroy() {
        watching = false;
        super.onDestroy();
    }

    /** The first removable storage, as root sees it (/mnt/media_rw/<id>), or null. */
    private String findStick() {
        for (File d : getExternalFilesDirs(null)) {
            if (d == null) continue;
            String p = d.getAbsolutePath();   // /storage/<id>/Android/data/<package>/files
            if (!p.startsWith("/storage/") || p.startsWith("/storage/emulated")) continue;
            return "/mnt/media_rw/" + p.substring("/storage/".length()).split("/")[0];
        }
        return null;
    }

    private void startBackup() {
        start.setEnabled(false);
        result.setText("");
        steps(1, null);
        bar.setText("Starting…");
        new Thread(() -> {
            String msg;
            try {
                File dir = getExternalFilesDir(null);   // readable by the shell user
                for (String a : ASSETS) {
                    try (InputStream in = getAssets().open(a);
                         FileOutputStream out = new FileOutputStream(new File(dir, a))) {
                        byte[] b = new byte[65536];
                        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                    }
                }
                status.delete();
                // the app's folder as the shell user sees it (/sdcard is the same storage)
                String base = "/sdcard/Android/data/" + getPackageName() + "/files/";
                msg = LocalAdb.shell("su 0 sh " + base + ASSETS[0] + " start " + stick + " " + base
                        + status.getName(), 20000).trim();
            } catch (Exception e) {
                msg = "Could not start: " + e.getMessage() + ".\nIs USB debugging on (menu items 1 and 2)?";
            }
            final String m = msg;
            ui.post(() -> {
                if (m.contains("started")) watch();
                else {
                    steps(1, "fail");
                    bar.setText("");
                    result.setTextColor(RED);
                    result.setText(m);
                    start.setEnabled(true);
                }
            });
        }).start();
    }

    private void watch() {
        if (watching) return;
        watching = true;
        started = System.currentTimeMillis();
        firstDone = -1;
        start.setEnabled(false);
        start.setText("Backup running…");
        ui.post(new Runnable() {
            @Override public void run() {
                if (!watching) return;
                String s = showStatus();
                boolean end = s.startsWith("DONE") || s.startsWith("FAIL");
                if (!end && !running() && started + 20000 < System.currentTimeMillis()) {
                    end = true;
                    warning.setText("");
                    result.setTextColor(RED);
                    result.setText("The backup stopped before the end, without an error message. Nothing on the "
                            + "projector was changed. Press Start to do it again.");
                }
                if (end) {
                    watching = false;
                    start.setEnabled(true);
                    start.setText("Back up again");
                } else {
                    ui.postDelayed(this, 1000);
                }
            }
        });
    }

    /** Marks the steps: before current, done; current, running (or failed); after, to come. */
    private void steps(int current, String state) {
        for (int i = 0; i < STEPS.length; i++) {
            int n = i + 1;
            String mark;
            int color;
            if ("done".equals(state) || n < current) { mark = "✓"; color = GREEN; }
            else if (n == current) {
                if ("fail".equals(state)) { mark = "✗"; color = RED; }
                else { mark = "▶"; color = Color.WHITE; }
            } else { mark = "○"; color = DIM; }
            stepViews[i].setText(mark + "  " + n + ". " + STEPS[i]);
            stepViews[i].setTextColor(color);
            stepViews[i].setTypeface(null, n == current && state == null ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    /** Shows the status file; returns its line. */
    private String showStatus() {
        String s = read(status).trim();
        String[] f = s.split(" ");
        if (s.startsWith("STEP") && f.length >= 7) {
            int step = Integer.parseInt(f[1]);
            long done = Long.parseLong(f[2]), total = Math.max(1, Long.parseLong(f[3]));   // KB
            steps(step, null);
            if (step == 2 || step == 3) {
                int pct = (int) Math.min(100, done * 100 / total);
                StringBuilder b = new StringBuilder("[");
                for (int i = 0; i < 30; i++) b.append(i < pct * 30 / 100 ? '#' : '.');
                b.append(String.format(Locale.ROOT, "] %3d%%  %,d / %,d MB\n", pct, done >> 10, total >> 10));
                b.append(String.format(Locale.ROOT, "Part %s of %s: %s", f[4], f[5], label(f[6])));
                // the whole job is two passes over the same data (copy, then read back)
                long all = (step == 2 ? done : total + done);
                b.append(String.format(Locale.ROOT, "  ·  overall %d%%", all * 100 / (2 * total)));
                String left = timeLeft(all, 2 * total);
                if (left != null) b.append("  ·  about ").append(left).append(" left");
                bar.setText(b);
            } else {
                bar.setText(step == 1 ? "Checking the USB stick…" : "Writing the last files…");
            }
            warning.setText("Don't remove the USB stick and don't turn the projector off until step 4 is done.");
            result.setText("");
        } else if (s.startsWith("DONE")) {
            steps(STEPS.length, "done");
            bar.setText("");
            warning.setText("");
            result.setTextColor(TEXT);
            boolean install = s.contains("install=yes");
            result.setText("✓  BACKUP FINISHED AND CHECKED\n\n"
                    + "Your USB stick now holds this projector's system, in the chroma-backup folder, with the file "
                    + "that puts VAVA's Android 9 back. Keep this stick, and keep it private: it holds the "
                    + "projector's own keys.\n\n"
                    + (install
                    ? "NEXT STEP, install Android 13 (its install file is already on this stick):\n"
                    + "  1. Leave the stick in the projector.\n"
                    + "  2. Turn the projector off, unplug its power cable for 10 seconds, plug it back in.\n"
                    + "  3. Hold the projector's power button down until the install screen appears. Then let it work, about 10 minutes."
                    : "NEXT STEP: put the Android 13 install file on this stick.\n"
                    + "  1. Eject the stick: Settings, Storage, the USB stick, Eject. Then remove it.\n"
                    + "  2. On your computer, copy MstarUpgrade.bin from the Android 13 zip to the root of this "
                    + "stick, next to the chroma-backup folder. Don't erase or format the stick.\n"
                    + "  3. Then follow step 5 of the install guide."));
        } else if (s.startsWith("FAIL") && f.length >= 3) {
            steps(Integer.parseInt(f[1]), "fail");
            bar.setText("");
            warning.setText("");
            result.setTextColor(RED);
            result.setText("✗  THE BACKUP FAILED: " + s.substring(s.indexOf(' ', 5) + 1) + "\n\n"
                    + "Nothing on the projector was changed. Fix what the message says (most often: room on the "
                    + "stick, or a stick that was removed), then press Start again. Don't install Android 13 "
                    + "without a finished backup.");
        }
        return s;
    }

    private static String label(String part) {
        return "data".equals(part) ? "empty user data for the restore" : part;
    }

    /** Time left from the rate since the first progress seen, or null while it is too early to tell. */
    private String timeLeft(long done, long total) {
        long now = System.currentTimeMillis();
        if (firstDone < 0) { firstDone = done; firstAt = now; return null; }
        long d = done - firstDone, t = now - firstAt;
        if (d <= 0 || t < 15000) return null;
        long sec = (total - done) * t / d / 1000;
        return sec < 90 ? "1 minute" : (sec + 30) / 60 + " minutes";
    }

    /** A backup is running: its status says so and was written in the last 15 s (the script rewrites it every second). */
    private boolean running() {
        return read(status).startsWith("STEP") && System.currentTimeMillis() - status.lastModified() < 15000;
    }

    private static String read(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[512];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }
}
