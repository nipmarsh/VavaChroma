package org.prism.projector.core;

/**
 * Where a Home press goes once Prism's BootHomeActivity (or VAVA's patched ProjectorSettings home stub) passes it on
 * (plain Java; Prism's HomeForwarder does the starts). Moved from VavaMenu's HomeForwarder, which is no longer in the
 * image:
 * <ol>
 * <li>no home screen chosen yet and Alexa's sign-in (opened at the end of the first setup) on top, not deferred before:
 *     {@link Action#BACK_TO_ALEXA} (put it back in front, once; the question comes at the next Home);</li>
 * <li>no home screen chosen yet and the first setup done: {@link Action#ASK} (Prism's Interface screen, first mode);</li>
 * <li>otherwise the {@link HomeChoice} rule: {@link Action#PRISM}, {@link Action#PROJECTIVY} or {@link Action#FALLBACK}.</li>
 * </ol>
 * {@code chosen} is the stored {@code chroma_home} after {@link HomeChoice#migrate} (an old "vava" is "prism").
 *
 * <p>Crash guard for the question: {@code askStarts} counts the question's starts that never reached the screen
 * ({@link #ASK_STARTS}, cleared when the screen shows). From {@link #ASK_LIMIT} on, Home skips the question (unset
 * means Prism, so the HomeChoice rule applies) instead of re-opening a screen that crashes.
 */
public final class HomeForward {
    public enum Action { BACK_TO_ALEXA, ASK, PRISM, PROJECTIVY, FALLBACK }

    /** Settings.Global key: starts of the first-setup question not yet shown. */
    public static final String ASK_STARTS = "prism_home_ask_starts";
    public static final int ASK_LIMIT = 2;

    private HomeForward() {}

    public static Action decide(String chosen, boolean setupComplete, boolean alexaSignInOnTop, boolean alexaDeferred,
            boolean projectivyInstalled, boolean prismFailing) {
        return decide(chosen, setupComplete, alexaSignInOnTop, alexaDeferred, projectivyInstalled, prismFailing, 0);
    }

    public static Action decide(String chosen, boolean setupComplete, boolean alexaSignInOnTop, boolean alexaDeferred,
            boolean projectivyInstalled, boolean prismFailing, int askStarts) {
        if (chosen == null && alexaSignInOnTop && !alexaDeferred) return Action.BACK_TO_ALEXA;
        if (chosen == null && setupComplete && askStarts < ASK_LIMIT) return Action.ASK;
        return of(HomeChoice.target(chosen, projectivyInstalled, prismFailing));
    }

    /**
     * Done > Continue in the first setup: open the home screen choice (Prism's Interface screen, first mode) when no home
     * screen is chosen yet, whether Projectivy is installed or not (the screen offers its download): the user's
     * 2026-12-14 design. Never on a dry run (the screen would write {@code chroma_home}).
     */
    public static boolean askAfterSetup(String chosen, boolean dry) {
        return chosen == null && !dry;
    }

    /**
     * Where a failed start goes (BACK_TO_ALEXA, ASK or PROJECTIVY could not be started): Prism's Home, unless it is
     * known to be failing, then the fallback (never a Home that crashes again on every press).
     */
    public static Action whenStartFailed(boolean prismFailing) {
        return prismFailing ? Action.FALLBACK : Action.PRISM;
    }

    /** Prism's Home could not be started: Projectivy if present, else the fallback. */
    public static Action whenPrismHomeUnstartable(boolean projectivyInstalled) {
        return of(HomeChoice.whenPrismHomeUnstartable(projectivyInstalled));
    }

    private static Action of(HomeChoice.Target t) {
        switch (t) {
            case PROJECTIVY: return Action.PROJECTIVY;
            case FALLBACK: return Action.FALLBACK;
            default: return Action.PRISM;
        }
    }
}
