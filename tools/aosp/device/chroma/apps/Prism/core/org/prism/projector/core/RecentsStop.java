package org.prism.projector.core;

/**
 * Whether closing an app in Prism's recent apps (Down, or Menu for all) may also force-stop it (plain Java;
 * RecentsActivity does the calls). Closing always removes the task; the app is stopped too only when it is an
 * ordinary user app. Never stopped, task removed only:
 * <ul>
 * <li>persistent apps ({@code ApplicationInfo.FLAG_PERSISTENT});</li>
 * <li>system uids (below {@code Process.FIRST_APPLICATION_UID}, 10000);</li>
 * <li>Prism itself;</li>
 * <li>the {@link #PROTECTED} packages and prefixes: LiveTV (HDMI picture), VAVA's projector services, Alexa,
 *     MediaTek's TV stack and the screen-sharing receivers.</li>
 * </ul>
 */
public final class RecentsStop {
    /** Process.FIRST_APPLICATION_UID. */
    public static final int FIRST_APPLICATION_UID = 10000;
    public static final String SELF = "org.prism.projector";
    /** Exact names, and prefixes ending in '.'. */
    public static final String[] PROTECTED = {
        "com.mediatek.wwtv.tvcenter",
        "com.smc.",
        "com.zeasn.",
        "com.mediatek.",
        "com.ecloud.",
    };

    private RecentsStop() {}

    public static boolean isProtected(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(SELF)) return true;
        for (String p : PROTECTED) {
            if (p.endsWith(".") ? pkg.startsWith(p) : pkg.equals(p)) return true;
        }
        return false;
    }

    /**
     * True only for an ordinary user app. {@code known} is false when its ApplicationInfo could not be read (then it
     * is not stopped either).
     */
    public static boolean mayForceStop(String pkg, boolean known, boolean persistent, int uid) {
        return known && !persistent && uid >= FIRST_APPLICATION_UID && !isProtected(pkg);
    }
}
