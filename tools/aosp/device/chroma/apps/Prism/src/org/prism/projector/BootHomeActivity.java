package org.prism.projector;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

import java.util.Arrays;
import java.util.List;

import org.prism.projector.core.BootInput;
import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.HomeChoice;
import org.prism.projector.core.HomeStartGuard;
import org.prism.projector.core.InputIds;
import org.prism.projector.core.SetupBootDecision;
import org.prism.projector.core.SetupDone;

/**
 * The Home screen's front door, in place of VAVA's ProjectorSettings {@code HomeActivity} (whose HOME filter has
 * priority 1; ours has 2, so ours is picked and nothing of VAVA's is disabled). Once per boot it jumps to the HDMI
 * input the user chose for power-on ({@link BootInput}); every other time, and when the choice is "home", Prism's
 * {@link HomeForwarder} opens the home screen chosen in Interface ({@code chroma_home}, {@link HomeChoice}), as VAVA's
 * patched stub also does. Prism's Home is started only there, when Home is really to be shown, never on the input
 * jump: its crash guard ({@link HomeStartGuard}) counts a start that is covered before it draws as a failed start.
 *
 * <p>Test hook (through the alias {@code .BootInputHook}, WRITE_SECURE_SETTINGS holders only; extras are read only
 * through it): {@code dry_run} (boolean, true): works out and logs the target, and does nothing else: no jump, no
 * Home, and no write (not even the once-per-boot marker). Without {@code dry_run=true} the hook does the real jump
 * and uses up this boot's jump (the marker is written), so a later real Home press only goes home.
 *
 * <p>The work (one HIDL read, a few settings) is off the main thread and under one lock; the activity (translucent,
 * no UI) finishes after the next screen has been started. When the forwarder can start nothing at all, Home goes to the next HOME activity that is not ours (highest priority first, Android's FallbackHome
 * left out: it only waits for the boot and asks for Home again); when there is none, this activity stays (it does not
 * finish), since finishing the only HOME screen makes Android start it again at once, in a loop.
 */
public class BootHomeActivity extends Activity {
    static final String HOOK = "org.prism.projector.BootInputHook";

    /** One at a time, process wide: decide() reads then writes the boot marker, and the jump follows it. */
    private static final Object LOCK = new Object();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        overridePendingTransition(0, 0);
        final Context app = getApplicationContext();
        final boolean dry = viaHook(getIntent()) && getIntent().getBooleanExtra("dry_run", false);
        // No finish() here: like VAVA's stub, the next screen starts first, then this one closes (finishing the only
        // HOME activity first lets Android start Home again, which would cover the jump).
        new Thread(() -> {
            // the fan hold after an update, as early as Prism's process lives (OtaBootCoolJob; once per process)
            if (!dry) OtaBootCoolJob.scheduleOnce(app);
            try {
                run(app, dry);
            } finally {
                runOnUiThread(() -> {
                    if (stranded) {
                        Log.w(HardwareGuard.TAG, "boot input: no Home screen could be started; staying (no HOME loop)");
                        return;
                    }
                    finish();
                    overridePendingTransition(0, 0);
                });
            }
        }, "Prism-boot-input").start();
    }

    /**
     * Set by the last {@link #run} when Home was to be passed on and no Home screen could be started (cleared at its
     * start, under LOCK). Read once run has ended; a second Home press racing in between can only make this screen stay
     * (no loop) or finish as before.
     */
    private static volatile boolean stranded;

    private static void run(Context app, boolean dry) {
        try {
            synchronized (LOCK) {
                stranded = false;
                SettingsStore store = new SettingsStore(app.getContentResolver());
                int bootCount = Settings.Global.getInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
                if (setupFirst(app, store, dry, bootCount)) return;         // first setup shown instead of the jump
                // the jump is already done this boot (or the boot count is unknown): no need to read the wake register
                boolean done = BootInput.peek(store, -1, bootCount) == BootInput.DONE;
                int wake = done ? -1 : HardwareGuard.get(app).bootWakeReason();
                int target = dry ? BootInput.peek(store, wake, bootCount)
                        : done ? BootInput.DONE : BootInput.decide(store, wake, bootCount);
                Log.i(HardwareGuard.TAG, "boot input wake=" + (done ? "none" : wake < 0 ? "-1" : "0x" + Integer.toHexString(wake))
                        + " channel=" + store.get(org.prism.projector.core.GeneralStore.GLOBAL, BootInput.KEY_BOOT_CHANNEL)
                        + " last=" + store.get(org.prism.projector.core.GeneralStore.GLOBAL, BootInput.KEY_LAST_CHANNEL)
                        + " target=" + name(target) + " dry_run=" + dry);
                if (dry) return;
                if (target == BootInput.DONE) {
                    // this boot already jumped (or the boot count is unknown): a plain Home press, which VAVA records
                    BootInput.recordHome(store);
                    forwardHome(app);
                } else if (InputIds.valid(target)) {
                    try {
                        app.startActivity(new Intent("com.android.tv.action.VIEW_INPUTS")
                                .putExtra("showSourceId", target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException e) {
                        Log.w(HardwareGuard.TAG, "boot input: jump to " + target + " failed (" + e + "), going Home");
                        forwardHome(app);
                    }
                } else {
                    BootInput.recordHome(store);
                    forwardHome(app);
                }
            }
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "boot input failed: " + e);
            if (!dry) forwardHome(app);       // the dry run never starts anything
        }
    }

    /**
     * The first setup, decided before any input jump ({@link SetupBootDecision}). An existing owner (set up before Prism's
     * wizard existed) is marked done and boot goes on as today. A device whose setup is not done is sent to the wizard:
     * {@code .SetupActivity} (shipped disabled, enabled by the boot probe only after HOME has already resolved to this
     * screen) is enabled here (an app may change its own components) and started as the real Home activity (MAIN + CATEGORY_HOME,
     * our package) once the enable is confirmed, else by explicit component; the jump is skipped and this boot's jump marker
     * is consumed after a successful start.
     * Returns true when the wizard was started. A dry run only logs.
     */
    private static boolean setupFirst(Context app, SettingsStore store, boolean dry, int bootCount) {
        SetupBootDecision.Action a = SetupBootDecision.decide(store);
        if (a == SetupBootDecision.Action.NONE) return false;
        if (dry) {
            Log.i(HardwareGuard.TAG, "boot setup " + a + " (dry run: nothing done)");
            return false;
        }
        if (a == SetupBootDecision.Action.MARK_DONE) {
            SetupDone.markDone(store);
            Log.i(HardwareGuard.TAG, "boot setup: existing owner -> markDone");
            return false;
        }
        final ComponentName setup = new ComponentName(app, SetupActivity.class);
        boolean enabled = false;
        try {
            app.getPackageManager().setComponentEnabledSetting(setup, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            enabled = app.getPackageManager().getComponentEnabledSetting(setup)
                    == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "boot setup: SetupActivity not enabled: " + e);
        }
        try {
            // As the real Home activity (MAIN + CATEGORY_HOME, our package: resolves to SetupActivity, priority 3, once it is
            // enabled), so a later Home press reuses this instance instead of making a second one. Only when it really is
            // enabled; otherwise the home intent would resolve to this screen again.
            Intent go = enabled
                    ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(app.getPackageName())
                    : new Intent(Intent.ACTION_MAIN).setComponent(setup);
            app.startActivity(go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            // Only after a successful start (a failed one falls through to the normal jump): this boot's input jump counts as
            // done, so the first Home press after setup does not jump to an HDMI input.
            BootInput.decide(store, -1, bootCount);
            Log.i(HardwareGuard.TAG, "boot setup: not done -> SetupActivity started (home intent=" + enabled
                    + "), input jump skipped");
            return true;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "boot setup: SetupActivity not started (" + e + "), going on as usual");
            return false;
        }
    }

    private static String name(int target) {
        if (target == BootInput.DONE) return "done";
        if (target == BootInput.HOME) return "home";
        return Integer.toString(target);
    }

    /**
     * Home as chosen: {@link HomeForwarder#forward} (the {@link org.prism.projector.core.HomeForward} rule: the
     * first-setup question, Alexa's sign-in kept once, then Prism's Home, Projectivy or the fallback). If it could start
     * nothing at all, to {@link #otherHome}; if none, {@link #stranded}.
     */
    private static void forwardHome(Context app) {
        try {
            if (HomeForwarder.forward(app)) return;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "home choice failed (" + e + ")");
        }
        ComponentName other = otherHome(app);
        if (other != null) {
            try {
                app.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setComponent(other).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Log.i(HardwareGuard.TAG, "boot input: Home passed to " + other.flattenToShortString());
                return;
            } catch (RuntimeException e) {
                Log.w(HardwareGuard.TAG, "boot input: Home " + other.flattenToShortString() + " not started: " + e);
            }
        }
        stranded = true;
    }

    /**
     * HOME activities never passed Home to: VAVA ProjectorSettings' HomeActivity stub (it only bounces Home on, so passing
     * to it could loop back here) and the TV provisioning stub (finishes at once). With ours and FallbackHome skipped too,
     * no Home loop is possible: with nothing else left the screen is "stranded".
     */
    static final String[] NOT_A_HOME = {"com.smc.android.projectorsettings", "com.android.tv.provision"};

    /** The enabled HOME activity with the highest filter priority that is not ours, a FallbackHome nor in NOT_A_HOME. */
    private static ComponentName otherHome(Context app) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> homes = app.getPackageManager().queryIntentActivities(home,
                    PackageManager.MATCH_DEFAULT_ONLY);
            ResolveInfo best = null;
            for (ResolveInfo r : homes) {
                if (r.activityInfo == null || app.getPackageName().equals(r.activityInfo.packageName)) continue;
                if (r.activityInfo.name != null && r.activityInfo.name.endsWith("FallbackHome")) continue;
                if (Arrays.asList(NOT_A_HOME).contains(r.activityInfo.packageName)) continue;
                if (best == null || r.priority > best.priority) best = r;
            }
            return best == null ? null : new ComponentName(best.activityInfo.packageName, best.activityInfo.name);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "boot input: HOME list unreadable: " + e);
            return null;
        }
    }

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null && HOOK.equals(i.getComponent().getClassName());
    }
}
