package org.prism.projector;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;

/**
 * Normal (SDR) video in its own colours: the display driver converts BT.709 to the lasers' much wider primaries, which
 * VAVA never switched on. HDR video has its own conversion and is not touched. The driver keeps the switch over source
 * changes and forgets it at a restart, so it is set once each time Prism starts. Settings.Global {@link #KEY} 0: off.
 */
final class TrueColours {
    static final String KEY = "prism_true_colours";

    private static native int set(boolean on);

    static void start(Context c) {
        Handler worker = AudioActivity.worker();
        ContentResolver cr = c.getApplicationContext().getContentResolver();
        cr.registerContentObserver(Settings.Global.getUriFor(KEY), false, new ContentObserver(worker) {
            @Override
            public void onChange(boolean self) {
                apply(cr);
            }
        });
        worker.post(() -> apply(cr));
    }

    private static void apply(ContentResolver cr) {
        boolean on = Settings.Global.getInt(cr, KEY, 1) != 0;
        try {   // here and never while the class loads: a missing library must not stop Prism, the home screen (2.0.8)
            System.loadLibrary("prismcolours");
            Log.i(HardwareGuard.TAG, "true colours " + (on ? "on" : "off") + ": " + set(on));
        } catch (LinkageError e) {
            Log.w(HardwareGuard.TAG, "true colours not available: " + e);
        }
    }
}
