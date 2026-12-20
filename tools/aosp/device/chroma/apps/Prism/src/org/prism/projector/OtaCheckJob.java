package org.prism.projector;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.PowerManager;
import android.util.Log;

import java.util.Locale;

import org.prism.projector.core.OtaCheck;
import org.prism.projector.core.OtaSchedule;

/**
 * The daily update check (on by default; Settings switch {@code prism_ota_auto_check}). JobScheduler, periodic 24 h,
 * unmetered network (Wi-Fi or Ethernet), persisted across restarts. Scheduled at boot ({@link TimerBootReceiver}) and
 * when the switch turns on; cancelled when it turns off. It only stores the result ({@link OtaStore}): no notification,
 * no download.
 *
 * <p>Each run: nothing while the projector is in standby (screen off) or on another transport than Wi-Fi/Ethernet;
 * nothing until a full day has passed since the last check ({@link OtaSchedule#dailyDue}), whatever that check's
 * result (failure and 403/429 included). A run that skipped for standby or "not a day yet" asks to be run again later
 * (linear back-off from 1 h, no request made); a run that made its request never retries before the next day.
 * Log lines: {@code ota job skip=<why>}, {@code ota check result=<kind>}.
 */
public class OtaCheckJob extends JobService {
    static final int JOB_ID = 0x0742_0001;
    static final long BACKOFF_MS = 3_600_000L;
    /** Window at the end of each 24 h period in which the job may run (keeps runs about a day apart). */
    static final long FLEX_MS = 6 * 3_600_000L;
    private static final Object LOCK = new Object();

    /** Schedules the job when the switch is on and it is not scheduled yet; cancels it when the switch is off. */
    static void apply(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        if (!new OtaStore(c).autoCheck()) {
            js.cancel(JOB_ID);
            Log.i(HardwareGuard.TAG, "ota job cancelled (switch off)");
            return;
        }
        if (js.getPendingJob(JOB_ID) != null) return;   // keep its timing: rescheduling would restart the period
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, OtaCheckJob.class))
                .setPeriodic(OtaSchedule.DAY, FLEX_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPersisted(true)
                .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_LINEAR)
                .build();
        int r = js.schedule(job);
        Log.i(HardwareGuard.TAG, "ota job scheduled=" + (r == JobScheduler.RESULT_SUCCESS));
    }

    static OtaCheck.Result checkNow(Context c) {
        return checkNow(c, null);
    }

    /**
     * One check now (the job, or About > Software update by hand): fetch, verify, store. UNCHANGED (304) answers
     * with the cached manifest's verdict. Within a day of a 403/429 it makes no request and answers RATE_LIMITED.
     * At most {@link OtaHttp#CHECK_LIMIT_MS} in all. Runs on the caller's thread (never the UI thread); one at a time.
     * {@code network}: the job's network (null = default).
     */
    static OtaCheck.Result checkNow(Context c, Network network) {
        synchronized (LOCK) {
            OtaStore store = new OtaStore(c);
            long now = System.currentTimeMillis();
            if (!OtaSchedule.requestAllowed(now, store.rateLimitedAt())) {
                Log.i(HardwareGuard.TAG, "ota check held (rate limited less than a day ago)");
                return OtaCheck.Result.of(OtaCheck.Kind.RATE_LIMITED);
            }
            byte[] pub = OtaStore.publicKey();
            int serial = OtaStore.currentSerial();
            OtaHttp http = OtaHttp.forDevice(network).withDeadline(OtaHttp.CHECK_LIMIT_MS);
            OtaCheck.Result r = OtaCheck.run(http, OtaStore.base(), pub, serial, store.etag());
            store.save(r, now);
            if (r.kind == OtaCheck.Kind.UNCHANGED) {
                r = store.cached(pub, serial);
                if (r.kind == OtaCheck.Kind.FAILED) store.forget();
            }
            Log.i(HardwareGuard.TAG, "ota check result=" + r.kind.name().toLowerCase(Locale.ROOT));
            return r;
        }
    }

    @Override
    public boolean onStartJob(final JobParameters p) {
        if (!new OtaStore(this).autoCheck()) {
            apply(this);
            return false;
        }
        new Thread(() -> {
            boolean again = false;
            try {
                String skip = skipReason(p);
                if (skip != null) {
                    again = !"network".equals(skip);
                    Log.i(HardwareGuard.TAG, "ota job skip=" + skip);
                } else {
                    checkNow(this, p.getNetwork());
                }
            } catch (Throwable e) {
                Log.w(HardwareGuard.TAG, "ota job: " + e);
            } finally {
                jobFinished(p, again);
            }
        }, "ota-check").start();
        return true;
    }

    /** Null when the check may run now. */
    private String skipReason(JobParameters p) {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) return "standby";
        OtaStore store = new OtaStore(this);
        long now = System.currentTimeMillis();
        if (!OtaSchedule.dailyDue(now, store.lastCheck())) return "not-due";
        if (!OtaSchedule.requestAllowed(now, store.rateLimitedAt())) return "rate-limited";
        if (!wifiOrEthernet(p.getNetwork())) return "network";
        return null;
    }

    private boolean wifiOrEthernet(Network n) {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        NetworkCapabilities nc = cm.getNetworkCapabilities(n != null ? n : cm.getActiveNetwork());
        return nc != null && (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        return false;   // the next run is the next day's
    }
}
