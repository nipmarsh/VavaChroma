package org.chroma.compat;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * VAVA's Alexa (AVS.apk, com.zeasn.avsself) keeps running, as on VAVA's system, so the mic key is answered at once.
 * What goes when Alexa is idle is its card page: the WebView of WebViewWindow (file:///android_asset/gui/index.html,
 * the Smart Screen GUI that shows Alexa's cards) and with it the WebView renderer process (about 45 MB PSS).
 *
 * After IDLE minutes (Settings.Global chroma_alexa_idle_minutes, default 10; 0 = never) with no mic key press, no
 * request in progress (action state other than IDLE / FINISHED), no Alexa screen open, the card window hidden and no
 * sound from Alexa, the WebView is taken out of the window and destroyed. A new one is put in the same place, set up
 * as WebViewWindow.initView does, and the page loaded again (WebViewWindow.loadUrl, as AvsObserver.startAvs does) at:
 *  - a mic key press (0.3 s later: VAVA's key receiver and listening window come first and are as fast as before;
 *    the page loads while the user speaks),
 *  - any request (action state leaving IDLE / FINISHED),
 *  - an Alexa screen opening.
 * Alexa's alarm window (AlertWindow) and listening window (PttWindow) are native views and stay.
 * Calls are added by compat/hook-avs.py: VoiceKeyReceiver.onReceive (onVoiceKey), AvsSelfApp.onCreate (onAppCreate),
 * AvsObserver.startAvs (onAvsStarted), the action-state observer (onActionState). Logs under "ChromaAlexa".
 */
public final class AvsWebViewRelease {
    static final String TAG = "ChromaAlexa";
    static final String PKG = "com.zeasn.avsself";
    static final String WINDOW = "com.zeasn.tvappalexa.core.window.WebViewWindow";
    static final String BASE_WINDOW = "com.zeasn.tvappalexa.base.window.BaseWindow";
    static final String WEBVIEW = "com.zeasn.tvappalexa.core.window.CustomWebView";
    static final String MANAGER = "com.zeasn.tvappalexa.AvsManager";
    static final String IDLE_KEY = "chroma_alexa_idle_minutes";
    static final int IDLE_DEFAULT_MIN = 10;
    static final long CHECK_MS = 30_000;
    static final long RESTORE_DELAY_MS = 300;

    private static Context app;
    private static Handler main;
    private static long lastUse;
    private static int startedActivities;
    private static boolean busy;                 // a request in progress
    private static volatile boolean avsStarted;  // AvsObserver.startAvs ran: the page was loaded once
    private static boolean checking;
    private static boolean restoring;            // a restore is on its way

    // the released WebView's place in the window
    private static boolean released;
    private static ViewGroup parent;
    private static int index;
    private static ViewGroup.LayoutParams params;
    private static int viewId;
    private static int visibility;

    private AvsWebViewRelease() {}

    /** AvsSelfApp.onCreate, after VAVA's own start-up. */
    public static void onAppCreate(Application application) {
        try {
            if (!PKG.equals(Application.getProcessName())) return;   // not the :dexopt helper process
            app = application;
            main = new Handler(Looper.getMainLooper());
            lastUse = SystemClock.uptimeMillis();
            application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) { use("screen"); }
                @Override public void onActivityStarted(Activity a) { startedActivities++; use(null); }
                @Override public void onActivityResumed(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {
                    if (startedActivities > 0) startedActivities--;
                    use(null);
                }
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });
            if (!checking) {
                checking = true;
                main.postDelayed(CHECK, CHECK_MS);
            }
        } catch (Throwable t) {
            Log.w(TAG, "onAppCreate", t);
        }
    }

    /** End of AvsObserver.startAvs (a worker thread): the card page has been asked to load. */
    public static void onAvsStarted() {
        avsStarted = true;
    }

    /** Start of VoiceKeyReceiver.onReceive (main thread). The page comes back once VAVA's receiver is done. */
    public static void onVoiceKey(Intent intent) {
        use("mic key");
    }

    /** Alexa's action-state observer (IDLE, LISTENING, THINKING, SPEAKING, EXPECTING, FINISHED). */
    public static void onActionState(Object state) {
        String s = String.valueOf(state);
        busy = !("IDLE".equals(s) || "FINISHED".equals(s));
        use(busy ? "request (" + s + ")" : null);
    }

    /**
     * Something used Alexa: the idle time starts again; with a reason, a released page comes back. Setting the page
     * up takes the main thread for about 0.25 s, so it waits RESTORE_DELAY_MS: the listening window and sound come
     * first, the page loads while the user is still speaking (it takes about 1.5 s, an answer comes later).
     */
    private static void use(final String why) {
        lastUse = SystemClock.uptimeMillis();
        if (why == null || !released || main == null || restoring) return;
        restoring = true;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                restoring = false;
                restore(why);
            }
        }, RESTORE_DELAY_MS);
    }

    // --- idle check -----------------------------------------------------------------------------------

    private static final Runnable CHECK = new Runnable() {
        @Override public void run() { check(); }
    };

    private static void check() {
        try {
            long idleMs = idleMinutes() * 60_000L;
            if (idleMs > 0 && avsStarted && !released && !busy && startedActivities == 0
                    && SystemClock.uptimeMillis() - lastUse >= idleMs) {
                if (windowShown() || playing()) {
                    lastUse = SystemClock.uptimeMillis();
                } else {
                    release("idle for " + idleMinutes() + " min");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "idle check", t);
        }
        main.postDelayed(CHECK, CHECK_MS);
    }

    // --- release and restore (main thread) ----------------------------------------------------------

    private static Object window() throws Exception {
        Field f = Class.forName(WINDOW).getDeclaredField("instance");
        f.setAccessible(true);
        return f.get(null);
    }

    private static Field webViewField() throws Exception {
        Field f = Class.forName(WINDOW).getDeclaredField("webView");
        f.setAccessible(true);
        return f;
    }

    private static boolean windowShown() {
        try {
            Object w = window();
            if (w == null) return false;
            Class<?> c = Class.forName(WINDOW);
            return Boolean.TRUE.equals(c.getMethod("isShown").invoke(w))
                    || Boolean.TRUE.equals(c.getMethod("isGuiMusicPlaying").invoke(w));
        } catch (Throwable t) {
            Log.w(TAG, "window state", t);
            return true;
        }
    }

    private static void release(String why) {
        try {
            Object w = window();
            if (w == null) return;
            View v = (View) webViewField().get(w);
            if (v == null || !(v.getParent() instanceof ViewGroup)) return;
            parent = (ViewGroup) v.getParent();
            index = parent.indexOfChild(v);
            params = v.getLayoutParams();
            viewId = v.getId();
            visibility = v.getVisibility();
            parent.removeView(v);
            v.getClass().getMethod("destroy").invoke(v);
            // the destroyed view stays in the field: VAVA's calls on it are ignored by the WebView, never a crash
            released = true;
            Log.i(TAG, why + ": card page released (WebView and its renderer); Alexa keeps running");
        } catch (Throwable t) {
            Log.w(TAG, "release", t);
        }
    }

    private static void restore(String why) {
        if (!released) return;
        released = false;
        final long t0 = SystemClock.uptimeMillis() - RESTORE_DELAY_MS;   // times count from the press / request
        try {
            Object w = window();
            Class<?> wc = Class.forName(WINDOW);
            Field cf = Class.forName(BASE_WINDOW).getDeclaredField("context");
            cf.setAccessible(true);
            Context ctx = (Context) cf.get(w);
            Class<?> vc = Class.forName(WEBVIEW);
            final View v = (View) vc.getConstructor(Context.class).newInstance(ctx);
            v.setId(viewId);
            v.setVisibility(visibility);
            parent.addView(v, Math.min(index, parent.getChildCount()), params);
            webViewField().set(w, v);
            // as WebViewWindow.initView after its inflate
            Object mgr = Class.forName(MANAGER).getMethod("getInstance").invoke(null);
            Object client = mgr.getClass().getMethod("getWebViewClient").invoke(mgr);
            for (Method m : vc.getMethods()) {
                if (m.getName().equals("setWebViewClient") && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0].isInstance(client)) {
                    m.invoke(v, client);
                    break;
                }
            }
            v.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            v.setBackgroundColor(0);
            v.setBackgroundResource(android.R.color.transparent);
            Method ws = wc.getDeclaredMethod("initWebSetting");
            ws.setAccessible(true);
            ws.invoke(w);
            vc.getMethod("addJavascriptInterface", Object.class, String.class).invoke(v, w, "android");
            wc.getMethod("loadUrl").invoke(w);
            Log.i(TAG, why + ": card page loading again (set up " + (SystemClock.uptimeMillis() - t0 - RESTORE_DELAY_MS)
                    + " ms, after waiting " + RESTORE_DELAY_MS + " ms)");
            final Method progress = vc.getMethod("getProgress");
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        long ms = SystemClock.uptimeMillis() - t0;
                        int p = (Integer) progress.invoke(v);
                        if (p >= 100) {
                            Log.i(TAG, "card page loaded " + ms + " ms after " + why);
                        } else if (ms < 15_000) {
                            main.postDelayed(this, 20);
                        } else {
                            Log.w(TAG, "card page still loading after " + ms + " ms (" + p + "%)");
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "page progress", t);
                    }
                }
            }, 20);
        } catch (Throwable t) {
            Log.w(TAG, "restore", t);
        }
    }

    // --- helpers ----------------------------------------------------------------------------------------

    /** Sound from this process (Alexa's answers, music, alarm tones) is playing. On error: assume yes. */
    static boolean playing() {
        try {
            AudioManager am = app.getSystemService(AudioManager.class);
            int pid = Process.myPid();
            for (AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations()) {
                if (c.getClientPid() == pid && c.getPlayerState() == AudioPlaybackConfiguration.PLAYER_STATE_STARTED) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "playback state", t);
            return true;
        }
    }

    static int idleMinutes() {
        try {
            return Math.max(0, Settings.Global.getInt(app.getContentResolver(), IDLE_KEY, IDLE_DEFAULT_MIN));
        } catch (Throwable t) {
            return IDLE_DEFAULT_MIN;
        }
    }
}
