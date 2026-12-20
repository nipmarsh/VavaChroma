package org.prism.projector;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

import java.util.Locale;

import org.prism.projector.core.HomeChoice;
import org.prism.projector.core.HomeForward;
import org.prism.projector.core.HomeStartGuard;

/**
 * Opens the home screen chosen in Personalization > Interface (moved here from VavaMenu's HomeForwarder, which is no
 * longer in the image). Two callers: Prism's {@link BootHomeActivity} (Android's Home, priority 2) once its boot input
 * jump is done, and VAVA's ProjectorSettings home stub (priority 1, only reached when ours cannot be), which
 * patch-vava-apks.sh points here in place of VAVA's launcher. The decision is {@link HomeForward} (core):
 * Alexa's sign-in kept in front once after the first setup, then the first-setup question (Prism's Interface screen,
 * extra {@code first}), then Prism's Home, Projectivy, or the fallback: Android's TV Settings (it lists every app with
 * an Open button), the place VavaMenu's quick menu used to hold.
 *
 * <p>An old stored {@code chroma_home=vava} (VAVA home, gone) is rewritten to {@code prism} the first time it is read
 * here ({@link HomeChoice#migrate}).
 *
 * <p>Exported with no permission, as VavaMenu's was: it only opens the home screen already chosen. No UI
 * (Theme.NoDisplay); it finishes in onCreate.
 */
public class HomeForwarder extends Activity {
    static final String TAG = "PrismHome";
    static final ComponentName PRISM_HOME = new ComponentName("org.prism.projector", "org.prism.projector.HomeActivity");
    private static final String ALEXA_DEFERRED = "chroma_alexa_deferred";
    private static final String ALEXA_SIGN_IN = "com.zeasn.avstv.ui.login.LoginActivity";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        forward(this);
        finish();
    }

    /**
     * Opens the chosen home screen. Returns false only when nothing at all could be started (the caller then tries
     * another HOME activity or stays, never a loop).
     */
    static boolean forward(Context c) {
        InputCardsReceiver.syncLater(c);        // input cards right whenever a home screen shows (worker thread)
        ContentResolver cr = c.getContentResolver();
        String chosen = migrated(c);
        boolean setupDone = Settings.Secure.getInt(cr, Settings.Secure.USER_SETUP_COMPLETE, 0) == 1;
        boolean deferred = Settings.Global.getInt(cr, ALEXA_DEFERRED, 0) == 1;
        int alexaTask = chosen == null && !deferred ? alexaSignInTask(c) : -1;
        ComponentName projectivy = projectivyHome(c);
        boolean failing = prismFailing(c);
        int askStarts = Settings.Global.getInt(cr, HomeForward.ASK_STARTS, 0);
        HomeForward.Action a = HomeForward.decide(chosen, setupDone, alexaTask >= 0, deferred, projectivy != null,
                failing, askStarts);
        Log.i(TAG, "home -> " + a.name().toLowerCase(Locale.ROOT) + " (chosen=" + chosen + ")"
                + (chosen == null && setupDone && a != HomeForward.Action.ASK ? " question skipped after "
                + askStarts + " starts that never showed" : ""));
        switch (a) {
            case BACK_TO_ALEXA:
                // The setup ends on Alexa's sign-in; Android 13 then starts Home, which covered it 1 s later. Put it back
                // in front, once, so pressing Home on purpose in Alexa still leaves it. The choice comes at the next Home.
                Settings.Global.putInt(cr, ALEXA_DEFERRED, 1);
                try {
                    c.getSystemService(ActivityManager.class).moveTaskToFront(alexaTask, 0);
                    return true;
                } catch (RuntimeException e) {
                    Log.w(TAG, "Alexa sign-in not brought back: " + e);
                    return startFailed(c, failing);
                }
            case ASK:
                // counted until the screen shows (it clears the count), so a screen that crashes is skipped after 2
                Settings.Global.putInt(cr, HomeForward.ASK_STARTS, askStarts + 1);
                if (start(c, new Intent(c, PersonalizationInterfaceActivity.class)
                        .putExtra(PersonalizationInterfaceActivity.EXTRA_FIRST, true)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))) {
                    return true;
                }
                return startFailed(c, failing);   // unset already means Prism
            case PROJECTIVY:
                if (start(c, home(projectivy))) return true;
                return startFailed(c, failing);
            case FALLBACK:
                return fallback(c);
            default:
                if (start(c, prismHome())) return true;
                return HomeForward.whenPrismHomeUnstartable(projectivy != null) == HomeForward.Action.PROJECTIVY
                        ? start(c, home(projectivy)) || fallback(c) : fallback(c);
        }
    }

    /** The stored choice, with an old "vava" rewritten to "prism" (VAVA home is no longer in the image). */
    static String migrated(Context c) {
        ContentResolver cr = c.getContentResolver();
        String stored = Settings.Global.getString(cr, HomeChoice.KEY);
        String to = HomeChoice.migrate(stored);
        if (to == null) return stored;
        try {
            Settings.Global.putString(cr, HomeChoice.KEY, to);
            Log.i(TAG, "home choice " + stored + " -> " + to + " (VAVA home is no longer in the image)");
        } catch (RuntimeException e) {
            Log.w(TAG, "home choice not migrated: " + e);
        }
        return to;
    }

    /** A start failed: Prism's Home, or the fallback when Prism's Home is known to be failing (HomeForward rule). */
    private static boolean startFailed(Context c, boolean failing) {
        if (HomeForward.whenStartFailed(failing) == HomeForward.Action.FALLBACK) return fallback(c);
        return start(c, prismHome()) || fallback(c);
    }

    /** Prism's own Home, by component (as BootHomeActivity always started it). */
    private static Intent prismHome() {
        return new Intent(Intent.ACTION_MAIN).setComponent(PRISM_HOME);
    }

    /** Another app's home screen (Projectivy), as VavaMenu's forwarder started it. */
    private static Intent home(ComponentName cn) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(cn)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    /** Android's TV Settings: every app (Apps, Open), the network and the rest; the last resort when Prism's Home fails. */
    private static boolean fallback(Context c) {
        return start(c, new Intent(Settings.ACTION_SETTINGS));
    }

    private static boolean start(Context c, Intent i) {
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot open " + i + ": " + e);
            return false;
        }
    }

    /** Projectivy's HOME activity when it is installed and not hidden (getPackageInfo(pkg, 0) sees no hidden package). */
    static ComponentName projectivyHome(Context c) {
        if (!HomeScreens.installed(c, HomeScreens.PROJECTIVY_PKG)) return null;
        try {
            ResolveInfo ri = c.getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME).setPackage(HomeScreens.PROJECTIVY_PKG), 0);
            if (ri != null && ri.activityInfo != null) {
                return new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Projectivy's home screen unreadable: " + e);
        }
        return null;
    }

    /** Prism's Home crash guard (HomeStartGuard): two starts without a drawn frame with the installed build. */
    private static boolean prismFailing(Context c) {
        try {
            int version = (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
            return new HomeStartGuard(new SettingsStore(c.getContentResolver())).failing(version);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    /** The task id of Alexa's sign-in when it is on top of a running task, else -1. */
    private static int alexaSignInTask(Context c) {
        try {
            for (ActivityManager.RunningTaskInfo t : c.getSystemService(ActivityManager.class).getRunningTasks(10)) {
                if (t.topActivity != null && ALEXA_SIGN_IN.equals(t.topActivity.getClassName())) {
                    Log.i(TAG, "Alexa sign-in still open: back to it, home screen choice later");
                    return t.taskId;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot read the open tasks: " + e);
        }
        return -1;
    }
}
