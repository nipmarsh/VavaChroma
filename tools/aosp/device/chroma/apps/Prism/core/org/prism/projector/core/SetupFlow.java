package org.prism.projector.core;

/** Order of Prism's first-setup steps (plain Java). The current step is saved in Global {@code prism_setup_step}. */
public final class SetupFlow {
    // APPS (home screen and optional apps) right after NETWORK: its downloads need the network (user, 2026-12-18)
    public enum Step { LANGUAGE, REMOTE, NETWORK, APPS, PICTURE, TIME, ALEXA, DONE }

    static final String KEY = "prism_setup_step";

    private final GeneralStore store;
    private final boolean alexaAvailable;

    public SetupFlow(GeneralStore store, boolean alexaAvailable) {
        this.store = store;
        this.alexaAvailable = alexaAvailable;
    }

    /** The saved step, else LANGUAGE (also for an unknown saved name). */
    public Step start() {
        String saved = store.get(GeneralStore.GLOBAL, KEY);
        if (saved != null) {
            for (Step s : Step.values()) if (name(s).equals(saved.trim())) return s;
        }
        return Step.LANGUAGE;
    }

    /** {@link #start()}, moved forward when the saved step is not available here (ALEXA without Alexa). Not saved. */
    public Step startAvailable() {
        Step s = start();
        if (s == Step.ALEXA && !alexaAvailable) return Step.DONE;
        return s;
    }

    /** The step after {@code from} (ALEXA skipped when not available); saved. DONE stays DONE. */
    public Step next(Step from) {
        Step[] all = Step.values();
        int i = Math.min(from.ordinal() + 1, all.length - 1);
        if (all[i] == Step.ALEXA && !alexaAvailable) i++;
        Step n = all[i];
        store.put(GeneralStore.GLOBAL, KEY, name(n));
        return n;
    }

    /** The step before {@code from}; null on LANGUAGE. Not saved. */
    public Step previous(Step from) {
        Step[] all = Step.values();
        int i = from.ordinal() - 1;
        if (i < 0) return null;
        if (all[i] == Step.ALEXA && !alexaAvailable) i--;
        return i < 0 ? null : all[i];
    }

    public static String name(Step s) {
        return s.name().toLowerCase(java.util.Locale.ROOT);
    }
}
