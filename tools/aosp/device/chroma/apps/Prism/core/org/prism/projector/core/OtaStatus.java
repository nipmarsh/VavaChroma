package org.prism.projector.core;

/**
 * One line of the root helper's status file ({@code /data/chroma/ota/status}, root 0644):
 * {@code "<STATE> <serial> <detail>"}, fields split by single spaces, the detail is the rest of the line (it may be
 * empty, and the serial may be missing for {@code IDLE}). The detail is the version for {@code STAGED},
 * {@code APPLYING} and {@code INSTALLED}, the bytes missing for {@code NO_SPACE}, a reason word for
 * {@code REFUSED} and the apply or rollback script's marker for {@code INSTALL_INCOMPLETE} /
 * {@code ROLLBACK_INCOMPLETE}.
 * <p>Anything this class cannot read for sure is {@link State#IDLE}: an empty or missing file, an unknown state (a
 * state word a newer helper may write), a serial that is not a number of at most 9 digits ({@link OtaPolicy#SERIAL_MAX}), a {@code NO_SPACE} without a byte count, a line over {@link #LINE_MAX} characters. The
 * screen then shows the check's result, never a wrong install state.
 */
public final class OtaStatus {
    public enum State {
        IDLE, STAGING, STAGED, APPLYING, INSTALLED, ROLLED_BACK, INSTALL_FAILED, VERIFY_FAILED, NOT_NEWER, NO_SPACE,
        REFUSED,
        /** The apply script stopped part way (detail: {@code start|boot|system|none}); arming, staged/ and rollback/
         *  kept. Not a result: never hidden as seen, no new download offered while it lasts. */
        INSTALL_INCOMPLETE,
        /** The fallback's rollback stopped part way (detail: {@code start|boot|system}); arming, rollback/ and pending
         *  kept until MBOOT finishes it. Not a result; Install and stage change nothing. */
        ROLLBACK_INCOMPLETE
    }

    /** Longest line read (the helper writes far less). */
    public static final int LINE_MAX = 256;

    public static final OtaStatus IDLE = new OtaStatus(State.IDLE, 0, "");

    public final State state;
    public final int serial;
    public final String detail;

    private OtaStatus(State state, int serial, String detail) {
        this.state = state;
        this.serial = serial;
        this.detail = detail;
    }

    /** The parsed line; see the class comment for what counts as {@link #IDLE}. */
    public static OtaStatus parse(String line) {
        if (line == null) return IDLE;
        String s = line;
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.length() > LINE_MAX) return IDLE;
        String[] f = s.split(" ", 3);
        State st;
        try {
            st = State.valueOf(f[0]);
        } catch (IllegalArgumentException e) {
            return IDLE;
        }
        int serial = 0;
        if (f.length > 1) {
            // the helper's serial range: 0 (nothing staged) ... OtaPolicy.SERIAL_MAX, decimal, no sign (final review M9)
            if (!f[1].matches("[0-9]{1,9}")) return IDLE;
            serial = Integer.parseInt(f[1]);
        } else if (st != State.IDLE) {
            return IDLE;
        }
        String detail = f.length > 2 ? f[2].trim() : "";
        OtaStatus r = new OtaStatus(st, serial, detail);
        if (st == State.NO_SPACE && r.missingBytes() < 0) return IDLE;
        return r;
    }

    /** {@code NO_SPACE}'s bytes missing; -1 when the detail is not a byte count (or for another state). */
    public long missingBytes() {
        if (state != State.NO_SPACE || !detail.matches("[0-9]{1,18}")) return -1;
        return Long.parseLong(detail);
    }

    /** A finished attempt's result (installed, rolled back, failed, refused, not newer, no space), shown until the user
     *  moves on; IDLE and the running/ready states are not results. */
    public boolean isResult() {
        switch (state) {
            case INSTALLED: case ROLLED_BACK: case INSTALL_FAILED: case REFUSED: case VERIFY_FAILED: case NOT_NEWER:
            case NO_SPACE:
                return true;
            default:
                return false;
        }
    }

    /** The line as the helper writes it (for remembering which result the user has seen). */
    public String line() {
        return state.name() + " " + serial + (detail.isEmpty() ? "" : " " + detail);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof OtaStatus)) return false;
        OtaStatus t = (OtaStatus) o;
        return t.state == state && t.serial == serial && t.detail.equals(detail);
    }

    @Override
    public int hashCode() {
        return line().hashCode();
    }

    @Override
    public String toString() {
        return line();
    }
}
