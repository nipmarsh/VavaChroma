package org.prism.projector;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import org.prism.projector.core.AudioSyncSession;
import org.prism.projector.core.AudioValueSession;

/**
 * Keeps the Audio-video Sync choice on top of the TV driver's automatic lip-sync ({@link AudioSyncSession}). The driver
 * writes its own delay at each new source, signal or clip and tells nobody, so while the choice is not 0 the delay in
 * use is read every two seconds. At 0 nothing runs. Any writer of the setting (the bar, the reset) is followed.
 */
final class AudioSync {
    private static final long EVERY_MS = 2000;
    private static final String AUTOMATIC = "prism_sync_automatic", WRITTEN = "prism_sync_written";

    private final Context app;
    private final Handler worker = AudioActivity.worker();
    private final AudioSyncSession.Keeper keeper;
    private final Runnable apply = this::apply;

    static void start(Context c) {
        AudioActivity.worker().post(() -> new AudioSync(c.getApplicationContext()));
    }

    private AudioSync(Context app) {
        this.app = app;
        ContentResolver cr = app.getContentResolver();
        keeper = new AudioSyncSession.Keeper(Settings.Global.getInt(cr, AUTOMATIC, AudioValueSession.UNREAD),
                Settings.Global.getInt(cr, WRITTEN, AudioValueSession.UNREAD));
        cr.registerContentObserver(Settings.Global.getUriFor(AudioSyncSession.KEY), false, new ContentObserver(worker) {
            @Override
            public void onChange(boolean self) {
                apply();
            }
        });
        apply();
    }

    private void apply() {
        worker.removeCallbacks(apply);
        ContentResolver cr = app.getContentResolver();
        int choice = AudioSyncSession.progressOf(Settings.Global.getInt(cr, AudioSyncSession.KEY, AudioSyncSession.DEFAULT));
        HardwareGuard guard = HardwareGuard.get(app);
        int actual = guard.audioGetSpeakerDelay();
        if (actual != AudioValueSession.UNREAD) {
            Integer delay = keeper.next(actual, choice);
            if (delay != null) {
                Settings.Global.putInt(cr, AUTOMATIC, keeper.automatic());
                Settings.Global.putInt(cr, WRITTEN, keeper.written());
                Log.i(HardwareGuard.TAG, "audio sync " + choice + ": automatic " + keeper.automatic() + " ms, now " + delay);
                guard.audioSetSpeakerDelay(delay);
            }
        }
        if (choice != 0) worker.postDelayed(apply, EVERY_MS);
    }
}
