package org.prism.projector;

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.prism.projector.core.GeneralStore;

/**
 * The HDMI source on screen went to sleep (its HDMI-CEC Standby message): a 60 s warning, then the projector turns
 * off. The system starts it (HdmiCecLocalDeviceTv, frameworks-base.diff), only for the source on screen; before, that
 * message switched the projector off at once (user 2026-12-20). Any key, the power menu, another input or screen
 * instead of this one, or the source waking up ({@link #ACTION_AWAKE}) keeps the projector on, and so does every doubt:
 * a window that cannot be shown, a screen that cannot be read. The window is {@link ShutdownCountdownOverlay}.
 *
 * <p>Log lines: {@code source standby: warning}, {@code source standby: kept on (WHY)} and the overlay's own.
 */
public class SourceStandbyService extends Service {
    /** The system's broadcast: a source woke up, or (extra "key") any key was pressed during the warning: the system
     *  takes the keys itself, since volume, mute, settings and source never reach a window. */
    static final String ACTION_AWAKE = "org.prism.projector.action.SOURCE_AWAKE";
    static final int SECONDS = 60;
    private static final String TV_APP = "com.mediatek.wwtv.tvcenter", INPUT = "general_last_channel";
    private static final String CHANNEL = "prism_timer";
    private static final int NOTIFICATION = 7302;
    private static final long SHOWN_WITHIN_MS = 15000, CHECK_MS = 1000;
    private static final String TAG = HardwareGuard.TAG;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ShutdownCountdownOverlay overlay;
    private String input;
    private boolean shown;

    private final Runnable watchdog = () -> {
        if (!shown) keepOn("warning not shown");
    };
    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            if (overlay == null) return;
            if (onScreen()) main.postDelayed(this, CHECK_MS); else keepOn("no longer on screen");
        }
    };
    private final BroadcastReceiver awake = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            keepOn(i.hasExtra("key") ? "a key" : "a source woke up");
        }
    };
    private final ShutdownCountdownOverlay.Owner owner = new ShutdownCountdownOverlay.Owner() {
        @Override
        public void shown() {
            shown = true;
        }

        @Override
        public void closeTimer() {
            main.post(SourceStandbyService.this::stopSelf);
        }

        @Override
        public void ended() {
            main.post(SourceStandbyService.this::stopSelf);
        }
    };

    /** The power menu was opened: the user is there. */
    static void dismiss(Context c) {
        c.stopService(new Intent(c, SourceStandbyService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        registerReceiver(awake, new IntentFilter(ACTION_AWAKE), android.Manifest.permission.DEVICE_POWER, main,
                Context.RECEIVER_EXPORTED);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        enterForeground();
        if (overlay != null) return START_NOT_STICKY;   // the source repeats its message: the warning is up already
        input = input();
        if (!onScreen()) {
            keepOn("not on screen");
            return START_NOT_STICKY;
        }
        Log.i(TAG, "source standby: warning");
        shown = false;
        overlay = new ShutdownCountdownOverlay(getApplicationContext(), owner, SECONDS, R.string.source_standby_tip,
                R.string.source_standby_stay_on, this::onScreen);
        main.postDelayed(watchdog, SHOWN_WITHIN_MS);
        main.postDelayed(check, CHECK_MS);
        overlay.show();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(awake);
        if (overlay != null) overlay.dismiss();
        overlay = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void keepOn(String why) {
        Log.i(TAG, "source standby: kept on (" + why + ")");
        stopSelf();
    }

    private String input() {
        return new SettingsStore(getContentResolver()).get(GeneralStore.GLOBAL, INPUT);
    }

    /** The TV app is visible, still on the input of the start; false when it cannot be read. */
    private boolean onScreen() {
        try {
            if (input == null || !input.equals(input())) return false;
            for (ActivityManager.RunningTaskInfo t : ActivityTaskManager.getInstance().getTasks(5)) {
                if (t.isVisible && t.baseActivity != null && TV_APP.equals(t.baseActivity.getPackageName())) return true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "source standby: cannot read the screen: " + e);
        }
        return false;
    }

    private void enterForeground() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.app_name),
                    NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTIFICATION, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(getString(R.string.app_name)).setOngoing(true).build());
        } catch (RuntimeException e) {
            Log.w(TAG, "source standby: foreground refused: " + e);
        }
    }
}
