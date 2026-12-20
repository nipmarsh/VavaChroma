package org.prism.projector.core;

/**
 * Prism's test entry points refuse to act on a release (user) build. The {@code *Hook} activity-aliases (the test
 * tools start them with extras through adb) and {@code StatusActivity} (developer texts) stay in the manifest, so
 * the test builds keep them, but on a build without {@code ro.debuggable=1} a screen started through one of them
 * reads no extra: it closes at once (ruling 2026-12-19, release prep: gate, not remove).
 */
public final class HookGate {
    public static final String PACKAGE = "org.prism.projector.";
    public static final String STATUS = PACKAGE + "StatusActivity";

    private HookGate() {
    }

    /** True for a component that is a test entry point: a Prism {@code *Hook} alias or the status screen. */
    public static boolean isTestEntry(String className) {
        if (className == null || !className.startsWith(PACKAGE)) return false;
        String simple = className.substring(PACKAGE.length());
        if (simple.indexOf('.') >= 0) return false;
        return simple.endsWith("Hook") && simple.length() > "Hook".length() || className.equals(STATUS);
    }

    /** True when a start through {@code className} must be refused: a test entry on a non-debuggable build. */
    public static boolean refuse(String className, boolean debuggable) {
        return !debuggable && isTestEntry(className);
    }
}
