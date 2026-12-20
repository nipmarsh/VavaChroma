package org.prism.projector.core;

/**
 * The one-time notice after the restart of an update (2026-12-18: the user saw no word on the result), from the root
 * helper's status once {@code chroma-ota booted} has run at this start:
 * <ul>
 * <li>{@code INSTALLED <s> <version>}: {@code status_installed(version)} ("Updated to version %1$s.");</li>
 * <li>{@code ROLLED_BACK} / {@code INSTALL_FAILED}: {@code notice_update_kept(running version)} ("The update could not
 *     be installed. Version %1$s was kept.");</li>
 * <li>anything else: none. {@code APPLYING} means the helper's boot step has not run yet ({@link #waitForHelper}).</li>
 * </ul>
 * Shown once per written line: the line and its file time are remembered ({@link #shownKey}), so the same result
 * written again by a later try shows again.
 */
public final class OtaResultNotice {
    private OtaResultNotice() {
    }

    /** A notice: a string key (without the {@code ota_} prefix) and its arguments. */
    public static final class Notice {
        public final String key;
        public final Object[] args;

        Notice(String key, Object... args) {
            this.key = key;
            this.args = args;
        }
    }

    /** The notice for {@code s}, or null; {@code running}: the version this start runs (ro.chroma.version). */
    public static Notice of(OtaStatus s, String running) {
        if (s == null) return null;
        String r = running == null ? "" : running;
        switch (s.state) {
            case INSTALLED: return new Notice("status_installed", s.detail.isEmpty() ? r : s.detail);
            case ROLLED_BACK:
            case INSTALL_FAILED:
                return new Notice("notice_update_kept", r);
            default: return null;
        }
    }

    public static String shownKey(OtaStatus s, long mtime) {
        return s.line() + "@" + mtime;
    }

    /** A notice is due for {@code s} written at {@code mtime}, {@code shown} being the last remembered key (or null). */
    public static boolean due(OtaStatus s, long mtime, String shown) {
        return of(s, "") != null && !shownKey(s, mtime).equals(shown);
    }

    /** The helper's boot step has not written this start's result yet: look again a little later. */
    public static boolean waitForHelper(OtaStatus s) {
        return s != null && s.state == OtaStatus.State.APPLYING;
    }
}
