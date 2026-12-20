package org.prism.projector.core;

/** The "first setup done" marker (Global {@code prism_setup_done} = 1). */
public final class SetupDone {
    static final String DONE = "prism_setup_done";
    static final String STEP = "prism_setup_step";
    static final String LANGUAGE = "general_language";

    private SetupDone() {
    }

    public static boolean isDone(GeneralStore store) {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, DONE), 0) == 1;
    }

    /** A projector set up before Prism's wizard existed: no marker, no step, but a language already chosen. */
    public static boolean existingOwner(GeneralStore store) {
        return store.get(GeneralStore.GLOBAL, DONE) == null
                && store.get(GeneralStore.GLOBAL, STEP) == null
                && store.get(GeneralStore.GLOBAL, LANGUAGE) != null;
    }

    public static void markDone(GeneralStore store) {
        store.put(GeneralStore.GLOBAL, DONE, "1");
    }
}
