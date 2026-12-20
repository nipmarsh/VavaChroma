package org.prism.projector.core;

/**
 * The input bar's switch decision (plain Java). VAVA writes general_last_channel first, then starts LiveTV and
 * finishes; nothing is switched unless the write worked. The activity runs the passthrough VIEW on SWITCH, only closes
 * on CLOSE_ONLY (the playing input was clicked while TV is on top), opens the file manager on OPEN_FILES (no write).
 * Only the first deciding call counts; onNewIntent opens a new session (call open() again or make a new one).
 */
public final class InputSwitchSession {
    public static final String LAST = "general_last_channel";

    public enum Decision { SHOW_BAR, SWITCH, CLOSE_ONLY, OPEN_FILES, REFUSED }

    private final GeneralStore store;
    private String opened;
    private boolean isOpen;
    private boolean decided;
    private boolean wrote;
    private boolean undone;
    private int switched = InputIds.NONE;

    public InputSwitchSession(GeneralStore store) {
        this.store = store;
    }

    /** Starts a fresh session and keeps the stored value for undo. */
    public void open() {
        opened = store.get(GeneralStore.GLOBAL, LAST);
        isOpen = true;
        decided = false;
        wrote = false;
        undone = false;
        switched = InputIds.NONE;
    }

    /** The raw showSourceId extra: missing = -1 (bar); anything that is not an Integer is refused. */
    public Decision fromExtra(Object extra) {
        if (extra == null) return fromIntent(-1);
        if (!(extra instanceof Integer)) return Decision.REFUSED;
        return fromIntent((Integer) extra);
    }

    /** showSourceId: -1 shows the bar; a valid input number is written and switched; anything else is refused. */
    public Decision fromIntent(int showSourceId) {
        if (!isOpen || decided) return Decision.REFUSED;
        if (showSourceId == -1) return Decision.SHOW_BAR;
        if (!InputIds.valid(showSourceId)) return Decision.REFUSED;
        return write(showSourceId);
    }

    /** A click on a tile (first press only; repeats are the caller's to drop). */
    public Decision choose(int number, boolean tvOnTop) {
        if (!isOpen || decided) return Decision.REFUSED;
        if (number == InputIds.USB) {
            decided = true;
            return Decision.OPEN_FILES;
        }
        if (!InputIds.valid(number)) return Decision.REFUSED;
        if (tvOnTop && number == GeneralStore.intOf(store.get(GeneralStore.GLOBAL, LAST), InputIds.NONE)) {
            decided = true;
            return Decision.CLOSE_ONLY;
        }
        return write(number);
    }

    private Decision write(int number) {
        if (!store.put(GeneralStore.GLOBAL, LAST, Integer.toString(number))) return Decision.REFUSED;
        decided = true;
        wrote = true;
        switched = number;
        return Decision.SWITCH;
    }

    /** The TIF id of the switched input, or null. */
    public String target() {
        return switched == InputIds.NONE ? null : InputIds.tifId(switched);
    }

    /** Puts back what open() saw (null = not set). Once, and only after a SWITCH. */
    public boolean undo() {
        if (!wrote || undone) return false;
        if (!store.put(GeneralStore.GLOBAL, LAST, opened)) return false;
        undone = true;
        return true;
    }
}
