package org.prism.projector.core;

/**
 * VAVA's Key Tone switch (Personalization, CustomFragment$1): Settings.System {@code sound_effects_enabled}, 1 = on
 * (an unset key counts as on, VAVA reads it with default 1; any non-zero value is on). The value is read when the
 * screen opens; nothing is written on open or Back. OK flips the switch and writes 1 or 0 (VAVA writes every time the
 * switch ends its animation, so a write is not skipped when the value looks equal). {@link #undo} puts back the value
 * read on open.
 */
public final class PersonalizationKeyToneSession {
    /** The settings key behind the value, for logs. */
    public static final String KEY = "sound_effects_enabled";

    public interface Store {
        /** The stored value, or 1 (VAVA's default) when the key does not exist. */
        int read();

        /** Writes 0 or 1; true when it was stored. */
        boolean write(int value);
    }

    private final Store store;
    private boolean opened;
    private boolean openValue;
    private boolean current;

    public PersonalizationKeyToneSession(Store store) {
        this.store = store;
    }

    /** Reads the value; writes nothing. */
    public boolean open() {
        openValue = current = store.read() != 0;
        opened = true;
        return current;
    }

    /** Reads the stored value again for the display; the value that undo goes back to stays as read on open. */
    public boolean refresh() {
        current = store.read() != 0;
        return current;
    }

    public boolean isOn() {
        return current;
    }

    public boolean isOpen() {
        return opened;
    }

    /** The value read on open (what undo goes back to). */
    public boolean openValue() {
        return openValue;
    }

    /** Writes {@code on}; the current value follows only when the write was stored. */
    public boolean set(boolean on) {
        if (!opened) return false;
        boolean ok = store.write(on ? 1 : 0);
        if (ok) current = on;
        return ok;
    }

    /** OK on the row: the other value. */
    public boolean toggle() {
        return set(!current);
    }

    /**
     * Back to the value read on open. Reads the stored value first and writes only when it differs (or when
     * {@code force}); returns true when nothing was needed or the write was stored.
     */
    public boolean undo(boolean force) {
        if (!opened) return true;
        boolean stored = store.read() != 0;
        current = stored;
        if (stored == openValue && !force) return true;
        return set(openValue);
    }
}
