package org.prism.projector;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.TypedArray;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.view.View;
import org.prism.projector.core.HookGate;
import org.prism.projector.core.OneOverlay;

/**
 * One Prism panel on screen at a time, in every Prism process ({@link OneOverlay} has the rule and why). Runs once
 * per process: it watches the window focus of every screen of the process and hides the other overlay screens
 * (translucent theme) by drawing them fully transparent; the focus, keys and life of a hidden screen are untouched.
 * Prism's screens live in three processes (main, :image, :media), so each one also tells the others with a
 * broadcast limited to this package.
 */
public final class PrismApp extends Application {
    static final String ACTION_TOP = "org.prism.projector.action.SCREEN_ON_TOP";
    private static final String PID = "pid";
    /** ACTION_TOP extra: a window over everything (the shutdown countdown) is up (true) or gone (false). */
    static final String OVER_ALL = "over_all";

    /** A window over everything came (true) or went (false): every Prism process hides / brings back its panels. */
    static void overAll(Context c, boolean up) {
        c.sendBroadcast(new Intent(ACTION_TOP).setPackage(c.getPackageName()).putExtra(OVER_ALL, up));
    }

    /** ro.debuggable=1: a test (userdebug) build. Release (user) builds refuse the test entry points. */
    static boolean debuggable() {
        return OtaStore.debuggable();
    }

    private final OneOverlay<Activity> one = new OneOverlay<>((a, on) -> {
        View d = a.getWindow().getDecorView();
        d.animate().cancel();
        if (on) {               // back to this screen: fade in, sliding 24 px from the left (its child slides out right)
            d.setTranslationX(-Ui.fx(a, 24));
            d.animate().alpha(1f).translationX(0f).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).start();
        } else {                // a screen opened over it: fade out under the new one
            d.animate().alpha(0f).setDuration(150).start();
        }
        Log.i(HardwareGuard.TAG, "one panel: " + a.getLocalClassName() + (on ? " shown" : " hidden"));
    });

    @Override
    public void onCreate() {
        super.onCreate();
        if (getPackageName().equals(getProcessName())) {    // the main process: the home screen, always there
            AudioSync.start(this);
            TrueColours.start(this);
            VideoWarmUp.start(this);
            HeadphoneRetry.start(this);
            TvHeadphones.start(this);
        }
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (i.hasExtra(OVER_ALL)) {
                    BootCoolCard.aside("countdown", i.getBooleanExtra(OVER_ALL, false));
                    if (i.getBooleanExtra(OVER_ALL, false)) one.hideAll();
                    else one.uncover();
                } else if (i.getIntExtra(PID, -1) != Process.myPid()) {
                    one.elsewhere();
                }
            }
        }, new IntentFilter(ACTION_TOP), Context.RECEIVER_NOT_EXPORTED);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            /**
             * Before onCreate: a release build refuses the test entry points (the *Hook aliases, StatusActivity). The
             * screen gets a plain intent (no alias, no extra), so no hook path can read anything, and closes.
             */
            @Override
            public void onActivityPreCreated(Activity a, Bundle b) {
                Intent i = a.getIntent();
                String name = i != null && i.getComponent() != null ? i.getComponent().getClassName() : null;
                if (!HookGate.refuse(name, debuggable())) return;
                Log.w(HardwareGuard.TAG, "test entry refused on a release build: " + name);
                a.setIntent(new Intent(a, a.getClass()));
                a.finish();
            }

            @Override
            public void onActivityPostCreated(Activity a, Bundle b) {
                // after onCreate: the screen has set its content, so asking for the decor changes nothing
                if (translucent(a)) one.add(a);
                // a selected button that is still cut by something says so in the log (checked on the projector)
                a.getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
                    if (now != null) now.postDelayed(() -> {
                        if (now.isFocused() && now.isAttachedToWindow()) Grow.check(a.getClass().getSimpleName(), now);
                    }, 400);
                });
                a.getWindow().getDecorView().getViewTreeObserver().addOnWindowFocusChangeListener(has -> {
                    if (!has) {
                        one.blur(a);
                        return;
                    }
                    one.focus(a);
                    sendBroadcast(new Intent(ACTION_TOP).setPackage(getPackageName()).putExtra(PID, Process.myPid()));
                });
            }

            @Override
            public void onActivityPaused(Activity a) {
                if (a.isFinishing()) one.remove(a);
            }

            @Override
            public void onActivityDestroyed(Activity a) {
                one.remove(a);
            }

            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityResumed(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        });
    }

    private static boolean translucent(Activity a) {
        TypedArray t = a.getTheme().obtainStyledAttributes(new int[] {android.R.attr.windowIsTranslucent});
        try {
            return t.getBoolean(0, false);
        } finally {
            t.recycle();
        }
    }
}
