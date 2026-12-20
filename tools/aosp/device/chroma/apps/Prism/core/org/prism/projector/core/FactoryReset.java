package org.prism.projector.core;

import java.nio.charset.StandardCharsets;

/**
 * Rules of General &gt; Restore Factory Settings (spec 2026-12-17-prism-erase-user-data-design.md): Prism asks the root
 * helper ({@code chroma-ota erase}, request file {@code incoming/REQUEST} + doorbell {@code sys.chroma.ota=erase});
 * the helper checks again, writes the request for the boot image's starter and restarts; the starter erases userdata
 * before Android starts.
 * <ul>
 * <li>The row works only when {@code /data/chroma/ota/erase-ok} exists: {@code chroma-ota booted} writes it when the
 *     running boot image has the erase step (spec R9).</li>
 * <li>Before the confirmation card: an update being installed (any of the helper's armed/pending files, or a status of
 *     a running or unfinished install) shows the refusal card instead ({@link #before}). The helper refuses the same
 *     cases again on its side.</li>
 * <li>After Confirm, {@code /data/chroma/ota/erase-status} (root 0644, "{@code <WORD> <unix time>[ <reason>]}", its own
 *     file: the update's status line is never touched) tells how it went ({@link #during}).</li>
 * <li>A request the starter refused shows "Could not erase. Nothing was changed." once after the restart
 *     ({@link #failedNoticeDue}).</li>
 * </ul>
 */
public final class FactoryReset {
    private FactoryReset() {
    }

    public static final String STATUS_FILE = "erase-status", OK_FILE = "erase-ok";
    /** Request words: the real erase; test builds only: a dry run of the starter, and a real erase without the testkit
     *  (adb key and Wi-Fi config kept across the erase on test builds). */
    public static final String ERASE = "erase", DRY = "erase-dry", BARE = "erase-bare";
    /** How long the progress card waits for the helper's answer or the restart. */
    public static final long WAIT_MS = 30_000;
    /** Longest erase-status line read. */
    public static final int LINE_MAX = 128;

    /** The request word: {@link #ERASE}, or on test builds ({@code ro.debuggable=1}) the developer switches' choice. */
    public static String word(boolean debuggable, boolean dry, boolean bare) {
        if (!debuggable) return ERASE;
        if (dry) return DRY;
        if (bare) return BARE;
        return ERASE;
    }

    /** The request file's bytes for {@code word} ({@code "erase\n"}); null for any other word. */
    public static byte[] content(String word) {
        if (!ERASE.equals(word) && !DRY.equals(word) && !BARE.equals(word)) return null;
        return (word + "\n").getBytes(StandardCharsets.US_ASCII);
    }

    /** The first card after OK on the row. */
    public enum Card { CONFIRM, REFUSED_UPDATE }

    /**
     * An update is armed, pending or part way: {@code pending}, {@code armed}, {@code oadAllow} are the helper's files
     * in {@code /data/chroma/ota}; {@code s} its status line.
     */
    public static boolean updateBlocks(OtaStatus s, boolean pending, boolean armed, boolean oadAllow) {
        if (pending || armed || oadAllow) return true;
        if (s == null) return false;
        switch (s.state) {
            case STAGING: case APPLYING: case INSTALLED: case INSTALL_INCOMPLETE: case ROLLBACK_INCOMPLETE:
                return true;
            default:
                return false;
        }
    }

    public static Card before(OtaStatus s, boolean pending, boolean armed, boolean oadAllow) {
        return updateBlocks(s, pending, armed, oadAllow) ? Card.REFUSED_UPDATE : Card.CONFIRM;
    }

    /** One erase-status line. */
    public static final class Line {
        public final String word;
        public final long time;
        public final String reason;

        Line(String word, long time, String reason) {
            this.word = word;
            this.time = time;
            this.reason = reason;
        }

        public String line() {
            return word + " " + time + (reason.isEmpty() ? "" : " " + reason);
        }
    }

    /** The parsed line, or null when it is not one the helper writes. */
    public static Line parse(String text) {
        if (text == null) return null;
        String s = text;
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        if (s.isEmpty() || s.length() > LINE_MAX) return null;
        String[] f = s.split(" ", 3);
        if (f.length < 2 || !f[0].matches("ERASE_[A-Z_]{2,40}") || !f[1].matches("[0-9]{1,12}")) return null;
        return new Line(f[0], Long.parseLong(f[1]), f.length > 2 ? f[2] : "");
    }

    /** What the progress card does next. */
    public enum Wait {
        /** No answer yet: keep the progress card. */
        WAIT,
        /** The helper armed the erase and restarts the projector: keep the progress card (never "nothing changed": the
         *  request is on cache and the next start erases). */
        RESTARTING,
        /** An update is being installed: the refusal card. */
        REFUSED_UPDATE,
        /** Refused for another reason, or no answer in {@link #WAIT_MS}: the failed card ("Nothing was changed"). */
        FAILED
    }

    /**
     * {@code l}: erase-status now (null when missing or unreadable); {@code requestSec}: unix time (seconds, rounded
     * down) when Prism wrote its request; {@code elapsedMs}: since then. Lines older than the request are from an
     * earlier try.
     */
    public static Wait during(Line l, long requestSec, long elapsedMs) {
        if (l != null && l.time >= requestSec) {
            if ("ERASE_ARMED".equals(l.word)) return Wait.RESTARTING;
            if ("ERASE_REFUSED_UPDATE".equals(l.word)) return Wait.REFUSED_UPDATE;
            if (l.word.startsWith("ERASE_REFUSED_") || "ERASE_FAILED".equals(l.word)) return Wait.FAILED;
        }
        return elapsedMs >= WAIT_MS ? Wait.FAILED : Wait.WAIT;
    }

    /** After a restart: still the line written before it ({@code chroma-ota booted} has not looked at the starter's
     *  result yet): look again a little later. */
    public static boolean waitForHelper(Line l) {
        return l != null && "ERASE_ARMED".equals(l.word);
    }

    /** The key remembered once the failed notice for {@code l} written at {@code mtime} was shown. */
    public static String shownKey(Line l, long mtime) {
        return l.line() + "@" + mtime;
    }

    /** After a restart: the starter refused the request (ERASE_FAILED, written by {@code chroma-ota booted}) and this
     *  line was not shown yet ({@code shown}: the last remembered key, or null). */
    public static boolean failedNoticeDue(Line l, long mtime, String shown) {
        return l != null && "ERASE_FAILED".equals(l.word) && !shownKey(l, mtime).equals(shown);
    }
}
