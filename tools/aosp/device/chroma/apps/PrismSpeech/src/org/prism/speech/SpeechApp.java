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

/**
 * Runs from startup (android:persistent). The language is in memory only around its use: loaded in the background when
 * the on-screen keyboard opens (or a language was chosen), unloaded by {@link Dictation} after some idle minutes.
 */
public final class SpeechApp extends Application {
    /** Sent to ourselves after a language was installed. */
    static final String MODELS_CHANGED = "org.prism.speech.action.MODELS_CHANGED";
    /** AOSP's LeanbackIME sends it to all when it comes up. */
    private static final String KEYBOARD_OPEN = "com.android.inputmethod.leanback.action.IME_OPEN";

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
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                Dictation.preload(c, Models.language(c));      // nothing when there is none
            }
        }, new IntentFilter(KEYBOARD_OPEN), null, h, Context.RECEIVER_EXPORTED);
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(Models.LANGUAGE), false,
                new ContentObserver(h) {
                    @Override
                    public void onChange(boolean self) {
                        refresh();
                    }
                });
        h.post(() -> Models.sync(this));
    }

    private void refresh() {
        if (Models.sync(this)) Dictation.preload(this, Models.language(this));
        else Dictation.unload();      // switched off
    }
}
