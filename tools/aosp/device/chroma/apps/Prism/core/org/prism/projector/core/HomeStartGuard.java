package org.prism.projector.core;

/**
 * Crash guard for Prism Home (plain Java): {@code prism_home_starts} is raised when Home starts and cleared on its first
 * drawn frame; two starts in a row without a drawn frame mean Home is failing. {@code prism_home_version} (Prism's
 * versionCode) restarts the count when a new build is installed.
 */
public final class HomeStartGuard {
    static final String STARTS = "prism_home_starts";
    static final String VERSION = "prism_home_version";

    private final GeneralStore store;

    public HomeStartGuard(GeneralStore store) {
        this.store = store;
    }

    private int starts() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, STARTS), 0);
    }

    private int version() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, VERSION), -1);
    }

    public void started(int versionCode) {
        int n = version() == versionCode ? starts() + 1 : 1;
        store.put(GeneralStore.GLOBAL, VERSION, Integer.toString(versionCode));
        store.put(GeneralStore.GLOBAL, STARTS, Integer.toString(n));
    }

    public void drawn() {
        store.put(GeneralStore.GLOBAL, STARTS, "0");
    }

    /**
     * Home was stopped (covered by another screen, or left) before its first frame: that is not a crash, so the
     * pending start is cleared. Only a start that dies (no onStop) stays counted.
     */
    public void stopped() {
        drawn();
    }

    public boolean failing(int versionCode) {
        return starts() >= 2 && version() == versionCode;
    }
}
