package org.chroma.vavamenu;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

/**
 * Where VAVA's home stub (ProjectorSettings' HomeActivity) sends Home. The stub keeps its own job,
 * jumping to an HDMI input at power-on when the user chose one, and otherwise opened VAVA's launcher,
 * whose name it had built in. Our build points it here instead, and this opens the home screen chosen
 * in Settings > Interface (see Home). Once the first setup is done, the first Home asks which one.
 */
public class HomeForwarder extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Home.chosen(this) == null && alexaSignInOpen()) {
            finish();
            return;
        }
        if (Home.chosen(this) == null && Settings.Secure.getInt(getContentResolver(),
                Settings.Secure.USER_SETUP_COMPLETE, 0) == 1) {
            Log.i(Home.TAG, "no home screen chosen yet: asking");
            int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;
            try {
                // the question lives in Prism now (glass panel); its choices come back to InterfaceActivity as apply/pick
                startActivity(new Intent().setClassName("org.prism.projector",
                        "org.prism.projector.PersonalizationInterfaceActivity")
                        .putExtra(InterfaceActivity.EXTRA_FIRST, true).addFlags(flags));
            } catch (RuntimeException e) {
                Log.w(Home.TAG, "Prism's Interface screen cannot start, using our own", e);
                startActivity(new Intent(this, InterfaceActivity.class)
                        .putExtra(InterfaceActivity.EXTRA_FIRST, true).addFlags(flags));
            }
            finish();
            return;
        }
        ComponentName target = Home.target(this);
        Log.i(Home.TAG, "Home -> " + target.flattenToShortString());
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setComponent(target)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (RuntimeException e) {
            Log.w(Home.TAG, "cannot open " + target + ", opening the menu", e);
            try {
                startActivity(new Intent(Intent.ACTION_MAIN).setComponent(Home.MENU)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException e2) {
                Log.w(Home.TAG, "cannot open the menu either, leaving it to the system", e2);
            }
        }
        finish();
    }

    /**
     * The setup wizard ends by opening Alexa's sign-in, then closes itself; Android 13 then starts Home,
     * which covered Alexa 1 s later. While that sign-in is open and no home screen is chosen yet, it is put
     * back in front: the choice comes at the next Home, once the user leaves Alexa. Only once, so that
     * pressing Home on purpose in Alexa still leaves it.
     */
    private boolean alexaSignInOpen() {
        if (Settings.Global.getInt(getContentResolver(), ALEXA_DEFERRED, 0) == 1) return false;
        try {
            ActivityManager am = getSystemService(ActivityManager.class);
            for (ActivityManager.RunningTaskInfo t : am.getRunningTasks(10)) {
                if (t.topActivity != null && ALEXA_SIGN_IN.equals(t.topActivity.getClassName())) {
                    Log.i(Home.TAG, "Alexa sign-in still open: back to it, home screen choice later");
                    Settings.Global.putInt(getContentResolver(), ALEXA_DEFERRED, 1);
                    am.moveTaskToFront(t.taskId, 0);
                    return true;
                }
            }
        } catch (RuntimeException e) {
            Log.w(Home.TAG, "cannot read the open tasks", e);
        }
        return false;
    }

    private static final String ALEXA_DEFERRED = "chroma_alexa_deferred";
    private static final String ALEXA_SIGN_IN = "com.zeasn.avstv.ui.login.LoginActivity";
}
