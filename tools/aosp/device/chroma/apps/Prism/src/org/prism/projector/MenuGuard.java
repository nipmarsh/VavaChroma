package org.prism.projector;

import android.content.Context;

/**
 * Keeps HardwareGuard registered for SmcService's events while a menu that opens our screens is started (call
 * {@link #start} in its onStart, {@link #stop} in its onStop), as Focus, Projection and Status do. Read-only: it
 * only adds our event client, so the temperature readings already flow and the heat lock is usually open when the
 * light screen opens. The lock is the one HeatGate inside the HardwareGuard singleton (application context), so it
 * is the same object in the menu and in the light screen; the screen's onStart comes before the menu's onStop, so
 * the registration is never dropped in between.
 *
 * <p>Held by MainActivity (the top menu, main process) and ImageActivity (the Image menu, ":image" process). Each
 * process has its own HardwareGuard and heat lock: the light and keystone screens run in the main process, where
 * MainActivity stays started under them (every screen is translucent, so it is only paused), so the main-process
 * lock stays open from the menu to the light screen. ImageActivity's guard keeps the ":image" lock fed for Image >
 * Reset's light step.
 */
final class MenuGuard implements HardwareGuard.Listener {
    private final HardwareGuard guard;

    MenuGuard(Context context) {
        guard = HardwareGuard.get(context);
    }

    /** Main thread, in the menu's onStart. */
    void start() {
        guard.start(this);
    }

    /** Main thread, in the menu's onStop. */
    void stop() {
        guard.stop(this);
    }
}
