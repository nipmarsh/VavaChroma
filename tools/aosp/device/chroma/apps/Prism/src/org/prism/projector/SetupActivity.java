package org.prism.projector;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;

import org.prism.projector.core.BootInput;
import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.HomeForward;
import org.prism.projector.core.RemotePairSession;
import org.prism.projector.core.SetupDone;
import org.prism.projector.core.SetupDryStore;
import org.prism.projector.core.SetupFinish;
import org.prism.projector.core.SetupFlow;
import org.prism.projector.core.SetupFlow.Step;
import org.prism.projector.core.SetupGate;
import org.prism.projector.core.SetupStartGuard;

import java.util.List;
import java.util.TimeZone;

/**
 * Prism's first setup (replaces VAVA's GFBootWizard): Language, Remote, Network, Home screen and apps, Screen adjustment,
 * Time, Alexa, Done.
 * A HOME activity (priority 3) that is enabled only while setup is not done; it disables itself at the end. The current
 * step is kept in Global {@code prism_setup_step} (a restart resumes there), a start that never drew a frame twice in a
 * row ends the setup with the plain defaults ({@link SetupGate}).
 *
 * <p>Test hook {@code .SetupHook} (WRITE_SECURE_SETTINGS holders only), boolean extra {@code dry_run}: the wizard shows
 * and the language may change, but Complete only logs {@code setup dry ...}; {@code prism_setup_done},
 * {@code device_provisioned} and {@code user_setup_complete} are never written and nothing is disabled.
 *
 * <p>The steps are {@link SetupStep}s; {@link #next()} / {@link #previous()} move between them, {@link #complete} ends.
 */
public class SetupActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final long QUIET_MS = 700;
    private static final String STATE_ALEXA = "alexa_launched";
    private static final String STATE_COMPLETED = "completed_here";
    static final String AVS_LOGIN = "com.zeasn.avscore.action.AVS_LOGIN";

    private SettingsStore real;
    private GeneralStore store;      // the real settings, or in a dry run the same with prism_setup_* kept in prefs "setup_dry"
    private SetupDryStore dryStore;
    private SetupFlow flow;
    private boolean dry;
    private Step step;
    private SetupStep current;
    private SetupUi.Frame frame;
    private boolean resumed, changing;
    private long quietUntil;                  // after Complete's step change: an OK pressed twice must not reach the next page
    private long pairedNextAt = -1;           // uptime the remote step moved on after Paired: Back and Menu ignored 2 s
    private volatile boolean busy;          // Complete's writes are running on a worker thread: keys and buttons are ignored
    /** The Alexa sign-in was started and has not come back yet (kept over a recreate). */
    boolean alexaLaunched;
    /** This instance ran Complete (done=1 is its own doing): the safety net in onResume must not fire. */
    private boolean completedHere;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        real = new SettingsStore(getApplicationContext().getContentResolver());
        store = real;
        dry = viaHook(getIntent()) && getIntent().getBooleanExtra("dry_run", false);
        if (dry) {
            final android.content.SharedPreferences sp = getSharedPreferences("setup_dry", MODE_PRIVATE);
            dryStore = new SetupDryStore(real, new SetupDryStore.Keep() {
                @Override public String get(String k) { return sp.getString(k, null); }
                @Override public void put(String k, String v) {
                    if (v == null) sp.edit().remove(k).commit(); else sp.edit().putString(k, v).commit();
                }
                @Override public void clear() { sp.edit().clear().commit(); }
            });
            store = dryStore;
            if (b == null && getIntent().getBooleanExtra("dry_reset", false)) dryStore.reset();
            String seed = b == null ? getIntent().getStringExtra("dry_step") : null;     // hook only: start the dry run there
            if (seed != null && !dryStore.seedStep(seed)) Log.w(TAG, "setup dry_step=" + seed + " refused: unknown step");
        }
        int version = versionCode();
        alexaLaunched = b != null && b.getBoolean(STATE_ALEXA, false);
        completedHere = b != null && b.getBoolean(STATE_COMPLETED, false);
        SetupGate.Action act = SetupGate.decide(store, dry, version);
        if (act == SetupGate.Action.OPEN_HOME && (alexaLaunched || completedHere)) act = SetupGate.Action.SHOW;    // back from the sign-in, or Complete ran here: Alexa/Done is next
        Log.i(TAG, "setup start dry=" + dry + " action=" + act);
        if (act == SetupGate.Action.OPEN_HOME) {
            // done but still enabled: through BootHomeActivity (home choice, once-per-boot input jump), not Prism Home directly
            leaveTo(new Intent(this, BootHomeActivity.class), true);
            return;
        }
        flow = new SetupFlow(store, alexaAvailable());
        if (act == SetupGate.Action.SHOW && !dry) {
            // this boot's input jump counts as done (setup is the screen of this boot): no HDMI jump on the first Home press after it
            BootInput.decide(real, -1, Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1));
        }
        if (act == SetupGate.Action.FINISH_AND_HOME) {
            Log.w(TAG, "setup failing: finishing with the current values");
            complete(TimeZone.getDefault().getID());
            return;
        }
        frame = new SetupUi.Frame(this);
        setContentView(frame);
        final SetupStartGuard guard = new SetupStartGuard(store);
        final View root = getWindow().getDecorView();
        root.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
            private boolean done;

            @Override
            public void onDraw() {
                if (done) return;
                done = true;
                final ViewTreeObserver.OnDrawListener self = this;
                main.post(() -> {
                    guard.drawn();
                    if (root.getViewTreeObserver().isAlive()) root.getViewTreeObserver().removeOnDrawListener(self);
                });
            }
        });
        Step first = flow.startAvailable();
        Log.i(TAG, "setup step " + SetupFlow.name(first) + " (resume)");
        go(first, true, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // Safety net: setup is done and this instance did not finish it (a leftover one, resumed on a finished device): it
        // must never show a setup step. Same exit as the gate's OPEN_HOME (through BootHomeActivity).
        if (!dry && !isFinishing() && !completedHere && !alexaLaunched && flow != null && SetupDone.isDone(store)) {
            Log.w(TAG, "setup done: leftover SetupActivity instance, leaving through BootHomeActivity");
            leaveTo(new Intent(this, BootHomeActivity.class), true);
            return;
        }
        if (current != null) current.shown();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (current != null) current.hidden();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(STATE_ALEXA, alexaLaunched);
        out.putBoolean(STATE_COMPLETED, completedHere);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Steps
    // ---------------------------------------------------------------------------------------------------------

    /** True in the test hook's dry run: nothing is finished, nothing is disabled. */
    boolean dryRun() {
        return dry;
    }

    /** The settings the steps read and write (in a dry run prism_setup_* stay in prefs; other keys are the real ones). */
    GeneralStore settings() {
        return store;
    }

    /** Test hook only: the string extra {@code name} of the hook intent, else null. */
    String hookExtra(String name) {
        return viaHook(getIntent()) ? getIntent().getStringExtra(name) : null;
    }

    /** The step after the current one (Alexa skipped when unavailable); saved. */
    void next() {
        if (step == null || changing) return;
        Step n = flow.next(step);
        if (n == step) return;
        go(n, true, true);
    }

    /**
     * {@link #next()} from the remote step's Paired screen: the stray IR Back that follows the Back + Menu hold must not
     * take the next step back to Remote, so Back and Menu are ignored for {@link RemotePairSession#BACK_GUARD_MS} on it
     * (the pairing overlay's window).
     */
    void nextAfterPaired() {
        Step was = step;
        next();
        if (step != was) pairedNextAt = SystemClock.uptimeMillis();
    }

    /** The step before the current one; none on Language. */
    void previous() {
        if (step == null || changing || completedHere) return;     // after Complete (Alexa, Done) Back goes nowhere, as VAVA's wizard
        Step p = flow.previous(step);
        if (p == null) return;
        go(p, false, true);
    }

    private void go(Step to, boolean forward, boolean slide) {
        if (current != null) current.hidden();
        step = to;
        current = makeStep(to);
        Log.i(TAG, "setup show " + SetupFlow.name(to));
        if (dry && to == Step.DONE) dryStore.reset();        // a dry run that reaches Done starts over next time
        frame.show(current.view(), to == Step.DONE ? SetupUi.DOTS : to.ordinal(), forward, slide);
        if (resumed) current.shown();
    }

    /** The page of a step. */
    private SetupStep makeStep(Step s) {
        switch (s) {
            case LANGUAGE: return new SetupLanguageStep(this);
            case REMOTE: return new SetupRemoteStep(this);
            case NETWORK: return new SetupNetworkStep(this);
            case APPS: return new SetupAppsStep(this);
            case PICTURE: return new SetupPictureStep(this);
            case TIME: return new SetupTimeStep(this);
            case ALEXA: return new SetupAlexaStep(this);
            default: return new SetupDoneStep(this);
        }
    }

    /** The Language step's choice: the current tile moves on, another one changes the language (the activity restarts on Remote). */
    void languageChosen(String tag, boolean isCurrent) {
        if (changing) return;
        if (isCurrent) {
            next();
            return;
        }
        changing = true;
        new SetupStartGuard(store).localeChanging();
        flow.next(Step.LANGUAGE);                       // saves "remote" FIRST: the recreated activity resumes there, and a power cut
                                                        // between the two writes must not look like an existing owner (language set, no step)
        boolean ok = store.put(GeneralStore.GLOBAL, "general_language", tag);     // passes through to Settings in a dry run too
        Log.i(TAG, "setup language " + tag + " write=" + ok);
        Locales.apply(tag, "setup");
        main.postDelayed(() -> {                        // no restart came: go on here
            if (isDestroyed() || !changing) return;
            changing = false;
            store.put(GeneralStore.GLOBAL, "prism_setup_locale", "0");      // no restart came: the flag must not linger
            go(Step.REMOTE, true, true);
        }, 2500);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (busy || SystemClock.uptimeMillis() < quietUntil) return true;
        int k = e.getKeyCode();
        if ((k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) && pairedNextAt >= 0
                && RemotePairSession.inBackGuard(SystemClock.uptimeMillis() - pairedNextAt)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) Log.i(TAG, "setup: key " + k + " ignored (just after Paired)");
            return true;
        }
        if (current != null && current.key(e)) return true;
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) previous();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------------------------------------------------------------------------------------------------
    // End
    // ---------------------------------------------------------------------------------------------------------

    /**
     * Complete (the Time step's button): the end writes in order ({@link SetupWrites}; a dry run only logs them), then the
     * next step. {@code zoneId} is the zone chosen.
     */
    void finishSetup(final String zoneId) {
        if (changing || busy) return;
        completedHere = !dry;                            // done=1 is written by this instance
        busy = true;                                     // the writes run off the main thread (the MtkTv one is only requested: fire-and-forget, result logged in :image)
        new Thread(() -> {
            try {
                runWrites(zoneId);
            } finally {
                main.post(() -> {
                    busy = false;
                    quietUntil = SystemClock.uptimeMillis() + QUIET_MS;
                    if (!isDestroyed()) next();
                });
            }
        }, "setup-complete").start();
    }

    private void runWrites(String zoneId) {
        List<String> failed = SetupFinish.run(new SetupWrites(this, store, dry), zoneId);
        Log.i(TAG, "setup complete dry=" + dry + " failed=" + failed);
    }

    /** The crash guard's end: the writes with the zone in force, then Prism Home. */
    void complete(String zoneId) {
        runWrites(zoneId);
        if (dry && dryStore != null) dryStore.reset();
        openHome(!dry);
    }

    /**
     * Continue on Done: the home choice (Prism / Projectivy, plus the Aptoide TV store row) whenever nothing is chosen
     * yet, Projectivy installed or not (the screen downloads it if chosen): the user's 2026-12-14 design,
     * {@link HomeForward#askAfterSetup}. Else Prism Home. Setup disables itself a moment later, not while it is the
     * running HOME task. A dry run never opens the choice (it would write): it logs and opens Home.
     */
    void finishToHome() {
        // The Apps step stored the choice (a Projectivy download still running stores it when it ends): the question
        // below then opens only while that download runs, and shows its progress until Home opens.
        if (changing || busy) return;
        if (dry && dryStore != null) dryStore.reset();
        String chosen = HomeScreens.chosen(this);
        if (dry && chosen == null) Log.i(TAG, "setup dry home choice (not opened)");
        if (HomeForward.askAfterSetup(chosen, dry)) {
            Log.i(TAG, "setup home choice");
            leaveTo(new Intent(this, PersonalizationInterfaceActivity.class)
                    .putExtra(PersonalizationInterfaceActivity.EXTRA_FIRST, true), true);
        } else {
            openHome(!dry);
        }
    }

    private void openHome(boolean disable) {
        leaveTo(new Intent(this, HomeActivity.class), disable);
        if (!disable && dry) Log.i(TAG, "setup dry self-disable");
    }

    private void leaveTo(Intent to, boolean disable) {
        try {
            startActivity(to.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Log.w(TAG, "setup: " + to.getComponent() + " not started: " + e);
        }
        if (disable) {
            final android.content.Context app = getApplicationContext();
            final ComponentName me = new ComponentName(this, SetupActivity.class);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    app.getPackageManager().setComponentEnabledSetting(me,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                    Log.i(TAG, "setup disabled");
                } catch (RuntimeException e) {
                    Log.w(TAG, "setup disable failed: " + e);
                }
            }, 1500);
        }
        finish();
    }

    // ---------------------------------------------------------------------------------------------------------

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.SetupHook".equals(i.getComponent().getClassName());
    }

    private boolean alexaAvailable() {
        try {
            return getPackageManager().resolveActivity(new Intent(AVS_LOGIN), 0) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private int versionCode() {
        try {
            return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return 0;
        }
    }
}
