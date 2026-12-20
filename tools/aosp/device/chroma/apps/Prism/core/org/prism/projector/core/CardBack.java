package org.prism.projector.core;

/**
 * Back on Files' modal cards, so a card can never trap the remote (static UI audit S13, 2026-12-19). The copy card
 * takes every key while FileCopyService copies; if the service never says "end" (its process died, a USB stick
 * stalls, Stop reached a service that had already stopped) the user was left with only Home.
 *
 * <ul>
 *   <li>Copy card: Back while the copy runs is Stop copy (the card's only button); a second Back after Stop, or any
 *       Back once the service no longer runs, closes the card here (the copy, if any, ends on its own).</li>
 *   <li>The "Deleting" card: keys wait, as VAVA's; only after {@link #BUSY_ESCAPE_MS} may Back close it (a delete
 *       stuck on a stalled stick), the delete itself goes on.</li>
 * </ul>
 */
public final class CardBack {
    public enum Action { STOP, CLOSE, WAIT }

    /** A normal delete is long done by then. */
    public static final long BUSY_ESCAPE_MS = 10_000;
    /** onResume: a copy card shown at least this long while the service is not running is stale. */
    public static final long STALE_COPY_MS = 3_000;

    private CardBack() {
    }

    public static Action copy(boolean running, boolean stopSent) {
        if (running && !stopSent) return Action.STOP;
        return Action.CLOSE;
    }

    public static Action busy(long shownAtMs, long nowMs) {
        return nowMs - shownAtMs >= BUSY_ESCAPE_MS ? Action.CLOSE : Action.WAIT;
    }

    /** The copy card is left over (no "end" came): close it when the screen comes back. */
    public static boolean staleCopyCard(boolean showing, boolean running, long shownAtMs, long nowMs) {
        return showing && !running && nowMs - shownAtMs >= STALE_COPY_MS;
    }
}
