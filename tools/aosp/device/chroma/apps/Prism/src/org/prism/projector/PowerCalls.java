package org.prism.projector;

import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;

/**
 * The one place Prism asks for a power operation: a broadcast to the framework, {@code
 * org.prism.projector.action.POWER} with the string extra {@code op} ({@code off} = Turn Off, {@code screen_off} = Turn
 * Off Screen). The framework side (a receiver in system_server, added with the framework patch, enforcing
 * {@link #PERMISSION} so only Prism can send it) decides what happens: for {@code off} it only starts VAVA's own
 * ShutDownService, which runs VAVA's shutdown steps. Prism never calls a power, light, GPIO or factory API itself; until
 * that framework receiver exists the broadcast reaches nobody and does nothing.
 *
 * <p>The sender holds {@link #PERMISSION} (signature, declared by Prism) and the broadcast is sent with it as the
 * receiver permission, so a receiver app that is not signed with the platform key never gets it. The int extra
 * {@code uid} (our own uid) is only for the framework's log line: Android 13 gives a registered receiver no sender uid.
 */
final class PowerCalls {
    static final String ACTION = "org.prism.projector.action.POWER";
    static final String PERMISSION = "org.prism.projector.permission.POWER_OP";
    static final String OP_OFF = "off", OP_SCREEN_OFF = "screen_off";

    private PowerCalls() {
    }

    static boolean turnOff(Context c) {
        return send(c, OP_OFF);
    }

    static boolean screenOff(Context c) {
        return send(c, OP_SCREEN_OFF);
    }

    private static boolean send(Context c, String op) {
        boolean ok;
        try {
            c.sendBroadcastAsUser(new Intent(ACTION).setPackage("android").putExtra("op", op)
                    .putExtra("uid", Process.myUid()), UserHandle.SYSTEM,
                    PERMISSION);
            ok = true;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "power op=" + op + " error: " + e);
            ok = false;
        }
        Log.i(HardwareGuard.TAG, "power op=" + op + " result=" + (ok ? "ok" : "failed"));
        return ok;
    }
}
