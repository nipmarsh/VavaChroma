package org.prism.projector.core;

/**
 * General > Language Settings (VAVA LanguageFragment): one row per tag of VAVA's language_values array (its order
 * differs by UI language, so the app passes the array it loaded). The check mark is on the row whose tag equals
 * {@code Settings.Global general_language} (a string; not set = "" = no row). OK stores the tag and, 500 ms later,
 * VAVA switches the system locale to it (LocalePicker.updateLocale). Nothing is written on open or Back. The first
 * focus is the first row (VAVA does not move it to the checked row).
 *
 * <p>{@link #undo()} puts the stored string back as read and returns the system locale tag that was in use when the
 * screen opened, for the app to switch back to.
 */
public final class GeneralLanguageSession {
    public static final String KEY = "general_language";
    /** VAVA LanguageFragment: the locale switch runs this long after the write. */
    public static final long APPLY_DELAY_MS = 500;

    private final GeneralStore store;
    private final String[] tags;
    private String opened, openedLocale;
    private boolean isOpen;

    public GeneralLanguageSession(GeneralStore store, String[] tags) {
        this.store = store;
        this.tags = tags.clone();
    }

    /** Reads the stored tag (kept for undo) and remembers the system locale in use; returns the checked row or -1. */
    public int open(String systemLocaleTag) {
        opened = store.get(GeneralStore.GLOBAL, KEY);
        openedLocale = systemLocaleTag;
        isOpen = true;
        return checked();
    }

    /** VAVA's getSettingValueString: the stored tag, "" when not set. */
    public String current() {
        String v = store.get(GeneralStore.GLOBAL, KEY);
        return v == null ? "" : v;
    }

    public int checked() {
        String v = current();
        for (int i = 0; i < tags.length; i++) if (tags[i].equals(v)) return i;
        return -1;
    }

    public int count() {
        return tags.length;
    }

    public String tag(int position) {
        return tags[position];
    }

    public static boolean isTag(String[] tags, String tag) {
        for (String t : tags) if (t.equals(tag)) return true;
        return false;
    }

    public String opened() {
        return opened;
    }

    /** OK on a row: stores its tag (refused outside the list). The app switches the locale APPLY_DELAY_MS later. */
    public boolean choose(int position) {
        return position >= 0 && position < tags.length && store.put(GeneralStore.GLOBAL, KEY, tags[position]);
    }

    /** Stores the tag read on open again; returns the locale tag to switch back to (null when never opened or failed). */
    public String undo() {
        if (!isOpen || !store.put(GeneralStore.GLOBAL, KEY, opened)) return null;
        return openedLocale;
    }
}
