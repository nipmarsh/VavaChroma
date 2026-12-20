package org.prism.projector.core;

/**
 * The store of a setup dry run: every Global {@code prism_setup_*} key (step, starts, version, locale, done) lives in a
 * private place ({@link Keep}) instead, so a dry run never writes one to Settings. Everything else (the language, ...)
 * goes through to {@code real}. The real run uses {@code real} directly.
 */
public final class SetupDryStore implements GeneralStore {
    /** Where the dry run keeps its own copy (SharedPreferences "setup_dry" in the app). */
    public interface Keep {
        String get(String key);

        void put(String key, String value);

        void clear();
    }

    private final GeneralStore real;
    private final Keep keep;

    public SetupDryStore(GeneralStore real, Keep keep) {
        this.real = real;
        this.keep = keep;
    }

    private static boolean mine(String table, String key) {
        return GLOBAL.equals(table) && key != null && key.startsWith("prism_setup_");
    }

    @Override
    public String get(String table, String key) {
        return mine(table, key) ? keep.get(key) : real.get(table, key);
    }

    @Override
    public boolean put(String table, String key, String value) {
        if (!mine(table, key)) return real.put(table, key, value);
        keep.put(key, value);
        return true;
    }

    /**
     * Test hook: start the dry run at {@code stepName} (a step name of {@link SetupFlow}); false for an unknown name.
     * Only the dry copy is written.
     */
    public boolean seedStep(String stepName) {
        if (stepName == null) return false;
        for (SetupFlow.Step s : SetupFlow.Step.values()) {
            if (SetupFlow.name(s).equals(stepName)) {
                keep.put("prism_setup_step", stepName);
                return true;
            }
        }
        return false;
    }

    /** The dry run is over (it reached Done) or is restarted: forget its copy. */
    public void reset() {
        keep.clear();
    }
}
