package org.chroma.compat;

import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * VAVA setup wizard (GFBootWizard): its confirmation window closes on Back. Right after the remote pairs, a
 * stray Back arrives (0.6 s after "Remote Connected Successfully!" opened) and closed it before it could be
 * read. Back is ignored for the first 2 s of each window. Called from ConfirmWindow.show() and onKeyDown(),
 * where patch-vava-apks.sh (compat/hook-bootwizard.py) adds the calls.
 */
public final class WizardHook {
    private static final long GUARD_MS = 2000;
    private static final Map<Object, Long> SHOWN = new WeakHashMap<>();

    private WizardHook() {}

    public static void shown(Object window) {
        SHOWN.put(window, SystemClock.uptimeMillis());
    }

    /** True when the key must be dropped (Back too soon after the window opened). */
    public static boolean ignoreKey(Object window, int keyCode) {
        if (keyCode != KeyEvent.KEYCODE_BACK) return false;
        Long at = SHOWN.get(window);
        if (at == null || SystemClock.uptimeMillis() - at > GUARD_MS) return false;
        Log.i("ChromaCompat", "setup wizard: Back ignored, the window just opened");
        return true;
    }
}
