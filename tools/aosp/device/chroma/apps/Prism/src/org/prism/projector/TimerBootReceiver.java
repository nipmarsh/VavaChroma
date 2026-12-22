package org.prism.projector;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import org.prism.projector.core.ShutdownTimerBoot;

/**
 * BOOT_COMPLETED: closes a shutdown timer left from before this start (power cut, restart), so it can never resume
 * and turn the projector off by surprise ({@link ShutdownTimerBoot}). Only the stored timer values are written; no
 * power call. Replaces the boot step of VAVA's GFSettings BootReceiver (which only reset PowerMenu's timer when it was
 * already off). Log lines: {@code boot timer stale=true|false}, {@code boot timer stale-clear-failed} (a write refused).
 * Also makes sure the daily update check job is scheduled (or cancelled when its switch is off): {@link OtaCheckJob},
 * and looks for an update's result to show once ({@link OtaResultNoticeJob}). And gives back the user's light when a
 * restart or a crash came while the cool-down had it dimmed ({@link HardwareGuard#restorePendingLight}; nothing when
 * no dim is pending). And, first of all, holds the fans at full speed at the start after MBOOT wrote an update or a
 * rollback, until the projector is cool ({@link OtaBootCoolJob}; nothing at other starts).
 */
public class TimerBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null || !Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        long now = System.currentTimeMillis();
        int r = ShutdownTimerBoot.clearStale(new SettingsStore(c.getContentResolver()),
                now - SystemClock.elapsedRealtime(), now);
        if (r == ShutdownTimerBoot.FAILED) {
            Log.w(HardwareGuard.TAG, "boot timer stale-clear-failed");
        } else {
            Log.i(HardwareGuard.TAG, "boot timer stale=" + (r == ShutdownTimerBoot.CLEARED));
        }
        try {
            // first: the fans after MBOOT's write (the hottest moment of an update), as early as Prism can
            OtaBootCoolJob.schedule(c);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "bootcool at boot: " + e);
        }
        try {
            OtaCheckJob.apply(c);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota job at boot: " + e);
        }
        try {
            HardwareGuard.get(c).restorePendingLight();
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "light restore at boot: " + e);
        }
        try {
            c.startService(new android.content.Intent(c, SetupTvService.class).setAction(SetupTvService.ACTION_DOLBY_ON));
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "dolby sound at boot: " + e);
        }
        try {
            OtaResultNoticeJob.schedule(c, 0);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota notice at boot: " + e);
        }
    }
}
