package org.prism.projector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.GeneralTimerSession;
import org.prism.projector.core.ShutdownTimer;

/**
 * Prism's own shutdown timer (VAVA PowerMenu {@code TimerService}): the int extra {@code timer-service} 0 = INIT,
 * 1 = CHANGE (a timer was just started), 2 = CLOSE, 3 = UPDATE, on the action {@link #ACTION}; the counting is
 * {@link ShutdownTimer}. A tick every 5 s only advances the dial and checks the time. When the timer runs out it
 * shows {@link ShutdownCountdownOverlay} (the 10 s warning window over everything). CHANGE and CLOSE remove an open
 * warning. If the warning is not confirmed visible within 15 s of the timer running out, the timer is closed (row 0)
 * and nothing is switched off.
 *
 * <p>It runs as a foreground service while a timer counts (low-importance notification channel, nothing shown on
 * the TV), so the system does not stop it silently in the hours between the menu and the end of the timer; if it is
 * killed anyway the system restarts it (START_STICKY, no intent = INIT) and the timer resumes from the stored start
 * time, or closes by VAVA's rules when that time is past. Why not an exact alarm: it would need the exact-alarm
 * permission and a receiver, and the one 5 s tick has to run anyway for the dial.
 *
 * <p>Log lines: {@code countdown not shown, timer closed}, {@code timer cmd=N pos=P passed=MS timer=MS}, {@code timer tick pos=P angle=A remaining=MS}.
 */
public class ShutdownTimerService extends Service implements ShutdownTimer.Host {
    static final String ACTION = "org.prism.projector.action.TIMER";
    static final String EXTRA = "timer-service";
    private static final String CHANNEL = "prism_timer";
    private static final int NOTIFICATION = 7301;
    private static final String TAG = HardwareGuard.TAG;
    private static final long SHOWN_WITHIN_MS = 15000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            scheduled = false;
            if (timer != null) timer.tick();
        }
    };
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (overlay == null || shown) return;
            Log.w(TAG, "countdown not shown, timer closed");
            closeWarning();
        }
    };
    private final ShutdownCountdownOverlay.Owner owner = new ShutdownCountdownOverlay.Owner() {
        @Override
        public void shown() {
            ShutdownTimerService.this.shown = true;
            main.removeCallbacks(watchdog);
        }

        @Override
        public void closeTimer() {
            main.post(ShutdownTimerService.this::closeWarning);
        }

        @Override
        public void ended() {
            main.post(() -> {
                overlay = null;
                dueShown = false;
                main.removeCallbacks(watchdog);
                if (!scheduled) stopNow();
            });
        }
    };
    private ShutdownTimer timer;
    private ShutdownCountdownOverlay overlay;
    private boolean scheduled, dueShown, closedNow, shown;

    /** Starts the service with one command; false when the system refused to start it. */
    static boolean send(Context c, int what) {
        try {
            boolean ok = c.startService(new Intent(c, ShutdownTimerService.class).setAction(ACTION)
                    .putExtra(EXTRA, what)) != null;
            Log.i(TAG, "timer-service=" + what + " result=" + (ok ? "ok" : "no service"));
            return ok;
        } catch (RuntimeException e) {
            Log.w(TAG, "timer-service=" + what + " result=failed: " + e);
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        timer = new ShutdownTimer(new SettingsStore(getContentResolver()), System::currentTimeMillis, this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int what = intent == null ? ShutdownTimer.INIT : intent.getIntExtra(EXTRA, ShutdownTimer.INIT);
        if (what == ShutdownTimer.CHANGE || what == ShutdownTimer.CLOSE) {
            dueShown = false;
            dropWarning(); // an open warning belongs to the old timer
        }
        closedNow = false;
        timer.command(what);
        Log.i(TAG, "timer cmd=" + what + " pos=" + timer.position() + " passed=" + timer.passedMs() + " timer="
                + GeneralTimerSession.TIMEOUT_MS[timer.position()]);
        if (closedNow || (!scheduled && !dueShown)) {
            stopNow();
        } else {
            enterForeground();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(tick);
        dropWarning();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void enterForeground() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.app_name),
                    NotificationManager.IMPORTANCE_LOW));
            Notification n = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(getString(R.string.app_name)).setOngoing(true).build();
            startForeground(NOTIFICATION, n);
        } catch (RuntimeException e) {
            Log.w(TAG, "timer foreground refused: " + e); // keeps running as a plain service
        }
    }

    /** Removes an open warning window, silently. */
    private void dropWarning() {
        main.removeCallbacks(watchdog);
        ShutdownCountdownOverlay o = overlay;
        overlay = null;
        shown = false;
        if (o != null) o.dismiss();
    }

    /** The warning ended (cancelled, never shown, or done): the timer is closed (row 0, VAVA's "-1" value). */
    private void closeWarning() {
        dropWarning();
        dueShown = false;
        new SettingsStore(getContentResolver()).put(GeneralStore.GLOBAL,
                GeneralTimerSession.KEY, "0");
        timer.command(ShutdownTimer.CLOSE);
    }

    private void stopNow() {
        main.removeCallbacks(tick);
        scheduled = false;
        stopForeground(true);
        stopSelf();
    }

    // ShutdownTimer.Host
    @Override
    public void schedule(long delayMs) {
        main.removeCallbacks(tick);
        scheduled = true;
        main.postDelayed(tick, delayMs);
    }

    @Override
    public void unschedule() {
        main.removeCallbacks(tick);
        scheduled = false;
    }

    @Override
    public void progress(int position, int angle, long remainingMs) {
        Log.i(TAG, "timer tick pos=" + position + " angle=" + angle + " remaining=" + remainingMs);
    }

    @Override
    public void due() {
        dueShown = true;
        shown = false;
        dropWarning();
        overlay = new ShutdownCountdownOverlay(getApplicationContext(), owner);
        main.postDelayed(watchdog, SHOWN_WITHIN_MS);
        // A refused window cancels itself (row 0, timer closed) through the owner; nothing is switched off.
        overlay.show();
    }

    @Override
    public void closed() {
        closedNow = true;
        stopNow();
    }
}
