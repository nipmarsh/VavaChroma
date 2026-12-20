package org.prism.projector;

import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.SetupDone;
import org.prism.projector.core.SetupFinish;

import java.util.concurrent.Callable;

/**
 * The writes of the setup's Complete ({@link SetupFinish.Writes}). Real: each one isolated and logged
 * ({@code setup write NAME ok=}); the MtkTv key is only requested: {@link SetupTvService} in the {@code :image} process is
 * started (startService) and does the write on its own thread, logging {@code setup write mtk ok=} there; Complete logs
 * {@code setup write mtk requested} and never waits. A startService failure is logged as {@code setup mtk skipped: why}. Dry run: every write is only logged as
 * {@code setup dry ...} and nothing is written; the only exception is the property {@code debug.prism.setup.mtkfail}=1,
 * read in a dry run only, which makes the MtkTv write take its failure path ({@code setup mtk skipped}).
 */
final class SetupWrites implements SetupFinish.Writes {
    private static final String TAG = HardwareGuard.TAG;
    static final String MTK_FAIL_PROP = "debug.prism.setup.mtkfail";

    private final Context app;
    private final GeneralStore store;
    private final boolean dry;
    private final SetupFinish.Writes dryWrites = SetupFinish.dry(l -> Log.i(TAG, l));

    SetupWrites(Context context, GeneralStore store, boolean dry) {
        this.app = context.getApplicationContext();
        this.store = store;
        this.dry = dry;
    }

    private boolean guarded(String name, Callable<Boolean> w) {
        try {
            boolean ok = w.call();
            Log.i(TAG, "setup write " + name + " ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "setup write " + name + " failed: " + t);
            return false;
        }
    }

    @Override public boolean zone(String id) {
        if (dry) return dryWrites.zone(id);
        return guarded("zone", () -> {
            app.getSystemService(AlarmManager.class).setTimeZone(id);
            return true;
        });
    }

    @Override public boolean mtk() {
        if (dry) {
            if ("1".equals(android.os.SystemProperties.get(MTK_FAIL_PROP, ""))) {
                Log.w(TAG, "setup mtk skipped: simulated failure (" + MTK_FAIL_PROP + ")");
                return false;
            }
            return dryWrites.mtk();
        }
        String why = mtkWrite();
        if (why == null) {
            Log.i(TAG, "setup write mtk requested");
            return true;
        }
        Log.w(TAG, "setup mtk skipped: " + why);
        return false;
    }

    @Override public boolean provisioned() {
        if (dry) return dryWrites.provisioned();
        return guarded("device_provisioned", () -> store.put(GeneralStore.GLOBAL, "device_provisioned", "1"));
    }

    @Override public boolean setup() {
        if (dry) return dryWrites.setup();
        return guarded("user_setup_complete", () -> store.put(GeneralStore.SECURE, "user_setup_complete", "1"));
    }

    @Override public boolean tvSetup() {
        if (dry) return dryWrites.tvSetup();
        return guarded("tv_user_setup_complete", () -> store.put(GeneralStore.SECURE, "tv_user_setup_complete", "1"));
    }

    @Override public boolean lastChannel() {
        if (dry) return dryWrites.lastChannel();
        return guarded("general_last_channel", () -> store.put(GeneralStore.GLOBAL, "general_last_channel", "0"));
    }

    @Override public boolean done() {
        if (dry) return dryWrites.done();
        return guarded("prism_setup_done", () -> {
            SetupDone.markDone(store);
            return true;
        });
    }

    /**
     * Asks the :image process to write g_time__dt_sync_with_ts=0, without waiting (its first TV library load takes about 10 s).
     * Null when the request was sent, else why not (never throws). The service logs the result itself.
     */
    private String mtkWrite() {
        try {
            Intent i = new Intent(app, SetupTvService.class).setAction(SetupTvService.ACTION_SYNC_OFF);
            if (app.startService(i) == null) return "the TV service did not start";
            return null;
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }
}
