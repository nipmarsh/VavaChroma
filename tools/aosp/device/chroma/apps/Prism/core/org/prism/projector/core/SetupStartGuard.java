package org.prism.projector.core;

/**
 * Crash guard for the first-setup wizard: like {@link HomeStartGuard}, but it ends setup only on the 3rd start in a row that never drew a frame (a false positive costs a new owner the whole wizard). A start caused by a language change
 * ({@link #localeChanging()}) does not count.
 */
public final class SetupStartGuard {
    static final String STARTS = "prism_setup_starts";
    static final String VERSION = "prism_setup_version";
    static final String LOCALE = "prism_setup_locale";

    private final GeneralStore store;

    public SetupStartGuard(GeneralStore store) {
        this.store = store;
    }

    private int starts() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, STARTS), 0);
    }

    private int version() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, VERSION), -1);
    }

    public void started(int versionCode) {
        if (GeneralStore.intOf(store.get(GeneralStore.GLOBAL, LOCALE), 0) == 1) {
            store.put(GeneralStore.GLOBAL, LOCALE, "0");
            return;
        }
        int n = version() == versionCode ? starts() + 1 : 1;
        store.put(GeneralStore.GLOBAL, VERSION, Integer.toString(versionCode));
        store.put(GeneralStore.GLOBAL, STARTS, Integer.toString(n));
    }

    public void drawn() {
        store.put(GeneralStore.GLOBAL, STARTS, "0");
    }

    public boolean failing(int versionCode) {
        return starts() >= 3 && version() == versionCode;
    }

    /** The activity is about to be recreated by a language change: the next start is not a failure. */
    public void localeChanging() {
        store.put(GeneralStore.GLOBAL, LOCALE, "1");
    }
}
