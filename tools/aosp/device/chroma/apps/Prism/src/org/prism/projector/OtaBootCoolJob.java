package org.prism.projector;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

import org.prism.projector.core.BootCool;
import org.prism.projector.core.OtaStatus;
import org.prism.projector.core.TemperatureReply;

/**
 * The first start after MBOOT wrote an update (or a rollback): MonitorService's fans held at full speed until the
 * projector is cool ({@link BootCool} has the rules). Scheduled at every boot to run at once, as early as Prism
 * can: {@link BootCoolEarlyReceiver} (LOCKED_BOOT_COMPLETED; the job itself runs once the user is unlocked, at once on
 * this projector: no lock screen, no file encryption), {@link BootHomeActivity} (Prism's front door, about 1 s before
 * BOOT_COMPLETED reached anyone at v18's first start) and {@link TimerBootReceiver} (BOOT_COMPLETED, which at v18's
 * first start reached Prism only after the restart). The first ask wins: a later one leaves a waiting or running job
 * alone, and a finished one (hold or nothing due) skips for the rest of the start; reads the root helper's status, and when due registers for SmcService's readings (HardwareGuard.start) and,
 * after each hot reading, asks the cool-down's own fan hold ({@link HardwareGuard#holdFansAsync}: fans 2 and 4 at
 * CoolDown.FAN_PERCENT, never lowered, nothing before VAVA's curve is known). Cool or {@link BootCool#MAX_MS}:
 * {@link HardwareGuard#releaseFansAsync} (VAVA's curve value, only on a fan the hold wrote). No light call, no other
 * hardware call. While the fans are held, {@link BootCoolCard} says why.
 *
 * <p>Once per start: the start's number (Settings.Global boot_count) and the hold's start (elapsedRealtime) are kept
 * before the first fan write. If Prism's process dies meanwhile, JobScheduler runs the job again (a job whose process
 * died is rescheduled), and it goes on with the kept start time; a finished hold is not begun again. Log lines:
 * {@code bootcool <what>}.
 */
public class OtaBootCoolJob extends JobService implements HardwareGuard.Listener {
    static final int JOB_ID = 0x0742_0003;
    private static final long TICK_MS = 5000;
    private static final String PREFS = "ota_bootcool", KEY_BOOT = "boot", KEY_START = "start", KEY_DONE = "done",
            KEY_COOLED = "cooled";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;
    private JobParameters params;
    private BootCool cool;
    private HardwareGuard guard;
    private boolean fansAsked;
    private BootCoolCard card;
    private int[] last;

    private static final AtomicBoolean ASKED = new AtomicBoolean();

    /** At boot: look at once. A job already waiting or running is left alone (scheduling the same id again would
     *  stop a running hold and give the fans back for a moment). */
    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        if (js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, OtaBootCoolJob.class))
                .setOverrideDeadline(0)
                .build());
    }

    /** The early asks (LOCKED_BOOT_COMPLETED, Prism's front door at every Home press): once per Prism process. A
     *  second process at the same start only reaches a job that skips ({@link BootCool#resume}). */
    static void scheduleOnce(Context c) {
        if (!ASKED.compareAndSet(false, true)) return;
        try {
            schedule(c);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "bootcool early ask: " + e);
        }
    }

    private static int bootCount(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int boot = bootCount(this);
        long now = SystemClock.elapsedRealtime();
        long start;
        switch (BootCool.resume(prefs.getInt(KEY_BOOT, -1), prefs.getLong(KEY_START, 0),
                prefs.getBoolean(KEY_DONE, false), boot, now)) {
            case SKIP:
                return false;
            case RESUME:
                start = prefs.getLong(KEY_START, now);
                Log.i(HardwareGuard.TAG, "bootcool resume after " + (now - start) / 1000 + " s");
                break;
            default: {
                File f = new File(AboutUpdateActivity.STATUS_PATH);
                OtaStatus s = OtaStatus.parse(GeneralFactory.readSmall(f, OtaStatus.LINE_MAX + 2));
                long mtime = f.lastModified();
                if (!BootCool.due(s, mtime, prefs.getString(KEY_COOLED, null))) {
                    // this start is looked at: the later asks (BOOT_COMPLETED, Home) skip; the next start looks again
                    prefs.edit().putInt(KEY_BOOT, boot).putLong(KEY_START, now).putBoolean(KEY_DONE, true).apply();
                    Log.i(HardwareGuard.TAG, "bootcool none (status " + s.state + ")");
                    return false;
                }
                start = now;
                // kept before the first fan write: once per start, a restarted process goes on from here
                prefs.edit().putInt(KEY_BOOT, boot).putLong(KEY_START, start).putBoolean(KEY_DONE, false)
                        .putString(KEY_COOLED, BootCool.key(s, mtime)).commit();
                Log.i(HardwareGuard.TAG, "bootcool start status=" + s.line());
            }
        }
        params = p;
        cool = new BootCool(start);
        card = new BootCoolCard(this);
        guard = HardwareGuard.get(this);
        guard.start(this);
        main.postDelayed(tick, TICK_MS);
        return true;
    }

    @Override
    public void onTemperatures(int[] values) {
        if (cool == null) return;
        last = values;
        BootCool.Step s = cool.onReading(values, SystemClock.elapsedRealtime());
        if (cool.holding()) {
            // again after each reading: MonitorService writes the fans when its level changes
            if (!fansAsked) Log.i(HardwareGuard.TAG, "bootcool hold last=" + TemperatureReply.format(values));
            fansAsked = true;
            guard.holdFansAsync();
            card.show(cool.percent(values, SystemClock.elapsedRealtime()), values);
        }
        if (cool.finished()) finish(s, values);
    }

    private void tick() {
        if (cool == null) return;
        BootCool.Step s = cool.tick(SystemClock.elapsedRealtime());
        if (cool.finished()) {
            finish(s, null);
            return;
        }
        if (cool.holding()) card.show(cool.percent(last, SystemClock.elapsedRealtime()), last);
        main.postDelayed(tick, TICK_MS);
    }

    private void finish(BootCool.Step s, int[] last) {
        main.removeCallbacks(tick);
        Log.i(HardwareGuard.TAG, "bootcool " + s.name().toLowerCase(java.util.Locale.ROOT) + " after "
                + (SystemClock.elapsedRealtime() - startOf()) / 1000 + " s"
                + (last == null ? "" : " last=" + TemperatureReply.format(last))
                + (fansAsked ? ": fans given back" : ""));
        end(true);
        JobParameters p = params;
        params = null;
        if (p != null) jobFinished(p, false);
    }

    private long startOf() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getLong(KEY_START, SystemClock.elapsedRealtime());
    }

    /** Fans given back (when this hold asked them), readings stopped; {@code done}: not begun again at this start,
     *  and the status line as it reads now (the helper's boot step may have written the result meanwhile) is kept
     *  as cooled for, so a later start does not hold again for it. */
    private void end(boolean done) {
        if (cool == null) return;
        card.remove();
        if (fansAsked) guard.releaseFansAsync();
        fansAsked = false;
        guard.stop(this);
        cool = null;
        if (done) {
            File f = new File(AboutUpdateActivity.STATUS_PATH);
            OtaStatus s = OtaStatus.parse(GeneralFactory.readSmall(f, OtaStatus.LINE_MAX + 2));
            SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_DONE, true);
            if (s.state != OtaStatus.State.IDLE) e.putString(KEY_COOLED, BootCool.key(s, f.lastModified()));
            e.apply();
        }
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        // the system stopped the job: fans back now; at its time limit the hold is over, else it runs again later
        // and goes on from the kept start time
        boolean timeout = p.getStopReason() == JobParameters.STOP_REASON_TIMEOUT;
        Log.i(HardwareGuard.TAG, "bootcool stopped by the system reason=" + p.getStopReason());
        main.removeCallbacks(tick);
        end(timeout);
        params = null;
        return !timeout;
    }
}
