package org.prism.speech;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.Settings;

/** Runs from startup (android:persistent): the language is loaded once, in the background, and kept. */
public final class SpeechApp extends Application {
    /** Sent to ourselves after a language was installed. */
    static final String MODELS_CHANGED = "org.prism.speech.action.MODELS_CHANGED";

    @Override
    public void onCreate() {
        super.onCreate();
        HandlerThread t = new HandlerThread("speech-setup");
        t.start();
        Handler h = new Handler(t.getLooper());
        IntentFilter f = new IntentFilter(Intent.ACTION_LOCALE_CHANGED);
        f.addAction(MODELS_CHANGED);
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                refresh();
            }
        }, f, null, h, Context.RECEIVER_NOT_EXPORTED);
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(Models.LANGUAGE), false,
                new ContentObserver(h) {
                    @Override
                    public void onChange(boolean self) {
                        refresh();
                    }
                });
        h.post(this::refresh);
    }

    private void refresh() {
        if (Models.sync(this)) Dictation.preload(this, Models.language(this));
        else Dictation.unload();      // switched off: gives its 200 to 300 MB of memory back
    }
}
