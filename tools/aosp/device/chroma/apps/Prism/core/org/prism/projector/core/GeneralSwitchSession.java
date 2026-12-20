package org.prism.projector.core;

/**
 * One on/off row of VAVA's General menu stored as 0/1 in Settings.Global: Auto-switch Signal Source
 * ({@code general_auto_change_signal}, off when not set), Eye protection switch ({@code general_eye_protection}, on
 * when not set) and, under Booting/Shutdown Settings, Shutdown light effect ({@code general_standby_effects}, on when
 * not set). VAVA reads {@code getInt(key, default) != 0} when the list is built, writes 1 / 0 when its switch
 * animation ends, and writes nothing on open or Back. The value read on open is kept for {@link #undo()}.
 */
public final class GeneralSwitchSession {
    public static final String AUTO_SWITCH = "general_auto_change_signal";
    public static final String EYE_PROTECTION = "general_eye_protection";
    public static final String LIGHT_EFFECT = "general_standby_effects";

    private final GeneralStore store;
    private final String key;
    private final int def;
    private String opened;
    private boolean isOpen;

    public GeneralSwitchSession(GeneralStore store, String key, int def) {
        this.store = store;
        this.key = key;
        this.def = def;
    }

    /** VAVA's default for each key (GeneralFragment / MachineFragment). */
    public static int defaultOf(String key) {
        return AUTO_SWITCH.equals(key) ? 0 : 1;
    }

    public String key() {
        return key;
    }

    /** Reads the value (kept for undo); returns the switch state. Writes nothing. */
    public boolean open() {
        opened = store.get(GeneralStore.GLOBAL, key);
        isOpen = true;
        return isOn();
    }

    public boolean isOn() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, key), def) != 0;
    }

    /** The raw value read on open (null = not set). */
    public String opened() {
        return opened;
    }

    /** Writes 1 or 0, as VAVA's onOpened / onClosed. */
    public boolean set(boolean on) {
        return store.put(GeneralStore.GLOBAL, key, on ? "1" : "0");
    }

    /** Only 0 and 1 are switch values (the clamp of the test hook: anything else is refused). */
    public static boolean valid(int v) {
        return v == 0 || v == 1;
    }

    /** True when the stored value differs from the one read on open. */
    public boolean changed() {
        String now = store.get(GeneralStore.GLOBAL, key);
        return opened == null ? now != null : !opened.equals(now);
    }

    /** Puts back the exact value read on open (also "not set"). False when never opened or the write failed. */
    public boolean undo() {
        return isOpen && store.put(GeneralStore.GLOBAL, key, opened);
    }
}
