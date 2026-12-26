package org.prism.projector;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.prism.projector.core.FactoryReset;
import org.prism.projector.core.OtaFinish;
import org.prism.projector.core.OtaResultNotice;
import org.prism.projector.core.OtaStatus;

/**
 * After an update's restart, one notice of its result (2026-12-18: the user saw no word on it): "Updated to version
 * X." or "The update could not be installed. Version Y was kept." ({@link OtaResultNotice}), whatever home screen is
 * in use. Scheduled at every boot by {@link TimerBootReceiver}; runs {@link #DELAY_MS} later, reads the root helper's
 * status ({@code chroma-ota booted} runs at boot_completed, beside this), and while it still says {@code APPLYING}
 * looks again, at most {@link #TRIES} times. Each written result line is shown once (line + file time remembered).
 *
 * <p>Since 2026-12-23 the projector makes the second start after an update itself: at the first one this opens
 * {@link OtaFinishActivity} in place of the "Updated" notice, which is shown at the start after it.
 *
 * <p>The notice is a small glass card at the top centre for {@link #SHOW_MS}, a window over everything
 * (TYPE_APPLICATION_OVERLAY, a system application overlay as {@link ShutdownCountdownOverlay}) that takes no key and
 * no touch: the remote keeps working under it. It is a toast, not a panel: it may show over an open Prism panel for
 * those few seconds, as a system toast would (ruling 2026-12-19). Log lines: {@code ota notice shown=<line>}, {@code ota notice none}.
 *
 * <p>The same card says "Could not erase. Nothing was changed." once after a Restore Factory Settings that the boot
 * image's starter refused ({@code erase-status} ERASE_FAILED, {@link FactoryReset}; log {@code factory notice shown=}).
 */
public class OtaResultNoticeJob extends JobService {
    static final int JOB_ID = 0x0742_0002;
    static final long DELAY_MS = 15_000, SHOW_MS = 10_000;
    static final int TRIES = 6;
    static final String PREFS = "ota_notice", KEY_FINISHED = "finished";
    private static final String KEY_UPDATED = "updated", KEY_SHOWN = "shown", KEY_ERASE_SHOWN = "erase_shown",
            EXTRA_TRY = "try";

    private final Handler main = new Handler(Looper.getMainLooper());
    private View card;

    /** At boot: look for an update's result a little later. */
    static void schedule(Context c, int attempt) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        PersistableBundle extras = new PersistableBundle();
        extras.putInt(EXTRA_TRY, attempt);
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, OtaResultNoticeJob.class))
                .setMinimumLatency(DELAY_MS)
                .setOverrideDeadline(DELAY_MS * 2)
                .setExtras(extras)
                .build();
        js.schedule(job);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        int attempt = params.getExtras().getInt(EXTRA_TRY, 0);
        File f = new File(AboutUpdateActivity.STATUS_PATH);
        OtaStatus s = OtaStatus.parse(read(f));
        long mtime = f.lastModified();
        File ef = new File(GeneralFactory.OTA_DIR, FactoryReset.STATUS_FILE);
        FactoryReset.Line erase = FactoryReset.parse(GeneralFactory.readSmall(ef, FactoryReset.LINE_MAX + 2));
        if (OtaResultNotice.waitForHelper(s) || FactoryReset.waitForHelper(erase)) {
            if (attempt + 1 < TRIES) schedule(this, attempt + 1);
            else Log.i(HardwareGuard.TAG, "ota notice none (helper still " + s.state + ")");
            return false;
        }
        AboutUpdateActivity.stageInBackground(false);     // a download that waited for this start
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String version = AboutInfo.softwareVersion();
        PowerManager pm = getSystemService(PowerManager.class);
        if (OtaFinish.due(s, mtime, p.getString(KEY_FINISHED, null), pm != null && pm.isInteractive())) {
            // the update's first start: the projector restarts once more by itself, the notice comes after that
            p.edit().putString(KEY_UPDATED, version).apply();
            startActivity(new Intent(this, OtaFinishActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return false;
        }
        String updated = OtaFinish.updatedTo(s, p.getString(KEY_UPDATED, null), version);
        if (updated != null) {
            p.edit().remove(KEY_UPDATED).apply();
            if (!show(getString(R.string.ota_status_installed, updated))) return false;
            Log.i(HardwareGuard.TAG, "ota notice shown=updated " + updated);
            main.postDelayed(() -> {
                remove();
                jobFinished(params, false);
            }, SHOW_MS);
            return true;
        }
        if (!OtaResultNotice.due(s, mtime, p.getString(KEY_SHOWN, null))) return eraseNotice(params, p, erase, ef.lastModified());
        OtaResultNotice.Notice n = OtaResultNotice.of(s, version);
        String text = n == null ? null : AboutUpdateActivity.noticeText(this, n);
        // remembered first: a notice that could not be added is not tried again at every start
        p.edit().putString(KEY_SHOWN, OtaResultNotice.shownKey(s, mtime)).apply();
        if (text == null || !show(text)) return false;
        Log.i(HardwareGuard.TAG, "ota notice shown=" + s.line());
        main.postDelayed(() -> {
            remove();
            jobFinished(params, false);
        }, SHOW_MS);
        return true;
    }

    /** "Could not erase. Nothing was changed." once per ERASE_FAILED line. */
    private boolean eraseNotice(JobParameters params, SharedPreferences p, FactoryReset.Line l, long mtime) {
        if (!FactoryReset.failedNoticeDue(l, mtime, p.getString(KEY_ERASE_SHOWN, null))) return false;
        p.edit().putString(KEY_ERASE_SHOWN, FactoryReset.shownKey(l, mtime)).apply();
        if (!show(getString(R.string.general_factory_failed))) return false;
        Log.i(HardwareGuard.TAG, "factory notice shown=" + l.line());
        main.postDelayed(() -> {
            remove();
            jobFinished(params, false);
        }, SHOW_MS);
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        main.removeCallbacksAndMessages(null);
        remove();
        return false;
    }

    private boolean show(String text) {
        try {
            if (!Settings.canDrawOverlays(this)) throw new IllegalStateException("overlay permission refused");
            FrameLayout c = new FrameLayout(this);
            Ui.glass(c, 36);
            int pad = Ui.px(this, 32);
            c.setPadding(pad, Ui.px(this, 24), pad, Ui.px(this, 24));
            TextView t = new TextView(this);
            t.setTextColor(Ui.INK_ON);
            Ui.text(t, 30, 500);
            t.setGravity(Gravity.CENTER);
            t.setMaxWidth(Ui.px(this, 1100));
            t.setText(text);
            c.addView(t, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Ui.px(this, Ui.EDGE_GAP);
            lp.setSystemApplicationOverlay(true);
            getSystemService(WindowManager.class).addView(c, lp);
            card = c;
            BootCoolCard.aside("notice", true);
            return true;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota notice not added: " + e);
            return false;
        }
    }

    private void remove() {
        View c = card;
        card = null;
        if (c == null) return;
        BootCoolCard.aside("notice", false);
        try {
            getSystemService(WindowManager.class).removeViewImmediate(c);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota notice remove: " + e);
        }
    }

    private static String read(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[OtaStatus.LINE_MAX + 2];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
