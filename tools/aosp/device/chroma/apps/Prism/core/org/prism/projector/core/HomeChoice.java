package org.prism.projector.core;

/**
 * Which home screen the Home key opens (plain Java), from Settings.Global {@code chroma_home} ("prism", "projectivy";
 * unset = Prism; an old stored "vava" also means Prism, VAVA's launcher is no longer in the image). A choice that is
 * not installed, or an unknown value, means Prism. When Prism's own Home keeps failing, the fallback is Projectivy if
 * installed, else {@link Target#FALLBACK} (Android's TV Settings, see Prism's HomeForwarder): there is always a home,
 * never a loop.
 */
public final class HomeChoice {
    public enum Target { PRISM, PROJECTIVY, FALLBACK }

    /** Settings.Global key of the choice. */
    public static final String KEY = "chroma_home";
    public static final String PRISM = "prism";
    public static final String PROJECTIVY = "projectivy";
    /** An old stored value (VAVA's launcher, gone): read as {@link #PRISM}, rewritten to it by {@link #migrate}. */
    public static final String VAVA = "vava";

    /** The home screens the Interface screen offers, in its order (the Aptoide TV store row is not a home screen). */
    public static final String[] CHOICES = {PRISM, PROJECTIVY};

    private HomeChoice() {}

    public static Target target(String chromaHome, boolean projectivyInstalled, boolean prismFailing) {
        if (PROJECTIVY.equals(chromaHome) && projectivyInstalled) return Target.PROJECTIVY;
        if (prismFailing) return whenPrismHomeUnstartable(projectivyInstalled);
        return Target.PRISM;
    }

    /** Prism's Home cannot be used (failing, or it cannot even be started): Projectivy if present, else the fallback. */
    public static Target whenPrismHomeUnstartable(boolean projectivyInstalled) {
        return projectivyInstalled ? Target.PROJECTIVY : Target.FALLBACK;
    }

    /** True for a value the Interface screen may store: one of {@link #CHOICES}. */
    public static boolean storable(String choice) {
        for (String c : CHOICES) if (c.equals(choice)) return true;
        return false;
    }

    /**
     * The value to keep for a stored one: an old "vava" (VAVA home, no longer in the image) becomes "prism"; anything
     * else (unset included) is kept as it is. Returns null when nothing needs writing.
     */
    public static String migrate(String stored) {
        return VAVA.equals(stored) ? PRISM : null;
    }
}
