package org.prism.projector;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.prism.projector.core.ImageValues;
import org.prism.projector.core.StandardPicture;
import org.prism.projector.core.SurroundSession;

/**
 * Runs in the {@code :image} process, the one that may load MediaTek's TV library. The first setup's Complete starts it
 * (startService, action {@link #ACTION_SYNC_OFF}) and does not wait: the first load of that library can take about 10 s.
 * On its own thread the service does the one write it needs, {@code g_time__dt_sync_with_ts = 0}, through
 * {@link HardwareGuard#tvConfigSet} (which checks the allow-list), logs {@code setup write mtk ok=} here in {@code :image},
 * then stops itself. Writes run one at a time on a single-thread executor, so a later start cannot stop the service
 * ({@code stopSelf(startId)}, in start order) while an earlier write is still running. The request carries nothing: key and value are fixed here. Not exported, not bindable.
 */
public class SetupTvService extends Service {
    static final String ACTION_SYNC_OFF = "org.prism.projector.action.SETUP_SYNC_OFF";
    /** Every start of the projector ({@link TimerBootReceiver}) and a change in the Audio menu: writes the stored
     *  Surround Sound choice ({@link SurroundSession}) where the TV library has another. */
    private static final String ACTION_SURROUND = "org.prism.projector.action.SURROUND";

    private static final String STANDARD_DONE = "prism_standard_picture";

    private ExecutorService worker;

    @Override
    public void onCreate() {
        super.onCreate();
        worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "setup-tv"));
    }

    @Override
    public void onDestroy() {
        worker.shutdownNow();     // only runs once the last start stopped the service: nothing is queued
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, final int startId) {
        if (intent != null && ACTION_SURROUND.equals(intent.getAction())) {
            worker.execute(() -> {
                surround();
                standardPicture();
                stopSelf(startId);
            });
            return START_NOT_STICKY;
        }
        if (intent == null || !ACTION_SYNC_OFF.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        worker.execute(() -> {
            boolean ok = false;
            try {
                ok = HardwareGuard.get(SetupTvService.this).tvConfigSet(ImageValues.TIME_SYNC, 0, false);
            } catch (Throwable t) {
                Log.w(HardwareGuard.TAG, "setup mtk write failed: " + t);
            }
            Log.i(HardwareGuard.TAG, "setup write mtk ok=" + ok);
            stopSelf(startId);
        });
        return START_NOT_STICKY;
    }

    static void applySurround(Context c) {
        try {
            c.startService(new Intent(c, SetupTvService.class).setAction(ACTION_SURROUND));
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "surround sound not applied: " + e);
        }
    }

    private void surround() {
        int effect = SurroundSession.effect(
                AudioActivity.readInt(getContentResolver(), SurroundSession.KEY, SurroundSession.DEFAULT));
        HardwareGuard g = HardwareGuard.get(this);
        boolean ok = true;
        for (String key : SurroundSession.tvKeys(effect)) {
            int v = SurroundSession.tvValue(key, effect);
            Integer was = g.tvConfigGet(key);
            ok &= was != null && (was == v || g.tvConfigSet(key, v, false));
        }
        Log.i(HardwareGuard.TAG, "surround sound effect=" + effect + " ok=" + ok);
    }

    /** Once per projector: our Standard picture ({@link StandardPicture}) in place of VAVA's. */
    private void standardPicture() {
        android.content.ContentResolver cr = getContentResolver();
        if (android.provider.Settings.Global.getInt(cr, STANDARD_DONE, 0) != 0) return;
        HardwareGuard g = HardwareGuard.get(this);
        boolean ok = StandardPicture.first(new StandardPicture.Tv() {
            @Override
            public Integer get(String key) {
                return g.tvConfigGet(key);
            }

            @Override
            public boolean set(String key, int v) {
                return g.tvConfigSet(key, v, false) && Integer.valueOf(v).equals(g.tvConfigGet(key));
            }
        });
        if (ok) android.provider.Settings.Global.putInt(cr, STANDARD_DONE, 1);
        Log.i(HardwareGuard.TAG, "standard picture ok=" + ok);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
