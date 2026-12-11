package org.vavachroma.toolbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * Sends the laser currents of a "Custom" light level, the way VAVA's own settings do.
 * At every power-on VAVA's PoweronService (com.smc.android.projectorsettings) forces light_model=1 (Standard),
 * light_brightness=9 and the Standard currents: the Custom choice is lost (light_brightness_customer survives).
 * chroma-cec-standby.sh notices it, puts the settings back (the shell user may write Settings.Global, this app may
 * not) and sends this broadcast; the app sends the AT command through VAVA's SmcProjectorManager (shared library
 * com.smc.android, declared in the manifest), which writes it to the laser engine's UART.
 *   am broadcast -n org.vavachroma.toolbox/.LightRestore --ei level 5
 */
public class LightRestore extends BroadcastReceiver {
    private static final String TAG = "ChromaLight";

    @Override
    public void onReceive(Context context, Intent intent) {
        int level = intent.getIntExtra("level", -1);
        try {
            String cmd = command(level);
            send(cmd);
            Log.i(TAG, "sent " + cmd.trim());
        } catch (Exception e) {
            Log.w(TAG, "level " + level + ": " + e);
        }
    }

    /** VAVA's LIGHT_R_G_B table (ProjectorSettings Contants): level 1..10 -> R 70..340 step 30, G = R-20, B = R+10. */
    static String command(int level) {
        if (level < 1 || level > 10) throw new IllegalArgumentException("level outside 1..10");
        int r = 40 + 30 * level;
        return "AT+SetCurrent=R:" + r + ",G:" + (r - 20) + ",B:" + (r + 10) + ",Y:100\n";
    }

    /** SmcProjectorManager.getInstance().setGeneralStrCmd(cmd); on the main thread (its Handler needs a Looper). */
    static void send(String cmd) throws Exception {
        Class<?> c = Class.forName("com.smc.android.smcapi.SmcProjectorManager");
        Object manager = c.getMethod("getInstance").invoke(null);
        Method m = c.getMethod("setGeneralStrCmd", String.class);
        m.invoke(manager, cmd);
    }
}
