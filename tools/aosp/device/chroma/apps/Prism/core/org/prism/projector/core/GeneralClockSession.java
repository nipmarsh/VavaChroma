package org.prism.projector.core;

/**
 * General > Time Settings > 24-hour clock (VAVA TimeFragment): the switch shows DateFormat.is24HourFormat (passed in
 * by the app: it follows the locale when {@code time_12_24} is not set). On: {@code Settings.Global
 * general_time_format = 1} and {@code Settings.System time_12_24 = "24"}; off: 0 and "12". Nothing is written on open
 * or Back. {@link #undo()} puts both keys back exactly as read on open (also "not set").
 */
public final class GeneralClockSession {
    public static final String GLOBAL_KEY = "general_time_format";
    public static final String SYSTEM_KEY = "time_12_24";

    private final GeneralStore store;
    private String openedGlobal, openedSystem;
    private boolean isOpen;

    public GeneralClockSession(GeneralStore store) {
        this.store = store;
    }

    /** Reads both keys (kept for undo); returns {@code is24Now}, the switch state. */
    public boolean open(boolean is24Now) {
        openedGlobal = store.get(GeneralStore.GLOBAL, GLOBAL_KEY);
        openedSystem = store.get(GeneralStore.SYSTEM, SYSTEM_KEY);
        isOpen = true;
        return is24Now;
    }

    /** The time_12_24 read on open. */
    public String openedSystem() {
        return openedSystem;
    }

    public String openedGlobal() {
        return openedGlobal;
    }

    /** VAVA's onOpened / onClosed: general_time_format first, then time_12_24. */
    public boolean set(boolean on) {
        boolean ok = store.put(GeneralStore.GLOBAL, GLOBAL_KEY, on ? "1" : "0");
        return store.put(GeneralStore.SYSTEM, SYSTEM_KEY, on ? "24" : "12") && ok;
    }

    public boolean undo() {
        if (!isOpen) return false;
        boolean ok = store.put(GeneralStore.GLOBAL, GLOBAL_KEY, openedGlobal);
        return store.put(GeneralStore.SYSTEM, SYSTEM_KEY, openedSystem) && ok;
    }
}
