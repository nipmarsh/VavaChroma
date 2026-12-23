package org.prism.projector.core;

/**
 * The second restart after an update, made by the projector itself (user 2026-12-23). The root helper keeps the
 * previous version until the new one has started twice ({@code INSTALLED} until then) and takes no other update
 * meanwhile; turning the projector off is only a standby, so the second start could wait for weeks.
 * <ul>
 * <li>{@link #due}: the helper says {@code INSTALLED}, the picture is on, and this result was not restarted for yet
 *     ({@code asked}: the {@link #key} kept before the restart). At most one restart for one install, whatever the
 *     helper writes at the next start.</li>
 * <li>{@link #updatedTo}: the "Updated to version" notice then belongs to the start after it, when the helper is back
 *     to {@code IDLE}: the version kept at the first start, if it is still the one that runs.</li>
 * </ul>
 */
public final class OtaFinish {
    private OtaFinish() {
    }

    /** The file time is part of it, as the same version may be installed again later. */
    public static String key(OtaStatus s, long mtime) {
        return s.line() + "@" + mtime;
    }

    public static boolean due(OtaStatus s, long mtime, String asked, boolean interactive) {
        return s != null && s.state == OtaStatus.State.INSTALLED && interactive && !key(s, mtime).equals(asked);
    }

    /** The version to say at this start, or null. */
    public static String updatedTo(OtaStatus s, String kept, String running) {
        return s != null && s.state == OtaStatus.State.IDLE && kept != null && !kept.isEmpty() && kept.equals(running)
                ? kept : null;
    }
}
