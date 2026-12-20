package org.prism.projector.core;

/**
 * Booting/Shutdown Settings > Default Boot Channel (VAVA BootChannelFragment): six rows (Last signal source,
 * Homepage, HDMI 1, HDMI 2, HDMI 3, AV); the check mark and the first focus are on
 * {@code Settings.Global general_default_boot_channel} (0 when not set); OK writes the row's position. Nothing is
 * written on open or Back. A stored value outside 0..5 shows no check mark (VAVA: no row matches) and is never
 * written by us: {@link #choose(int)} refuses positions outside the list.
 */
public final class GeneralBootChannelSession {
    public static final String KEY = "general_default_boot_channel";
    public static final int COUNT = 6;

    private final GeneralStore store;
    private String opened;
    private boolean isOpen;

    public GeneralBootChannelSession(GeneralStore store) {
        this.store = store;
    }

    /** Reads the value (kept for undo); returns the checked row, -1 when none. */
    public int open() {
        opened = store.get(GeneralStore.GLOBAL, KEY);
        isOpen = true;
        return checked();
    }

    /** The row with the check mark now, -1 when the stored value is outside the list. */
    public int checked() {
        int v = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY), 0);
        return valid(v) ? v : -1;
    }

    public static boolean valid(int position) {
        return position >= 0 && position < COUNT;
    }

    public String opened() {
        return opened;
    }

    /** OK on a row: stores its position (refused outside the list). */
    public boolean choose(int position) {
        return valid(position) && store.put(GeneralStore.GLOBAL, KEY, Integer.toString(position));
    }

    public boolean undo() {
        return isOpen && store.put(GeneralStore.GLOBAL, KEY, opened);
    }
}
