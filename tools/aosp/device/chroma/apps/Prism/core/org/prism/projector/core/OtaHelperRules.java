package org.prism.projector.core;

/**
 * When the Software update screen rings the root helper by itself (always through {@link OtaRequest}), from the
 * helper's status line, its status file's age, {@code sys.chroma.ota} and init's {@code init.svc.<service>} values
 * (services of {@code chroma-ota.rc}). Controller rulings 2026-12-17 (Task 8 review I2-I4):
 * <ul>
 * <li>{@code REFUSED <s> rearm} / {@code armed} with {@code s > 0} (0 = nothing staged: plain refusal, no Install): Install now again, with Check now (the staged copy is kept, the helper re-verifies);
 *     {@code REFUSED <s> restart} and {@code INSTALL_INCOMPLETE <s> <marker>} ({@code s > 0}): the same buttons under
 *     "Restart the projector, then press Install now." / "Install failed"; {@code REFUSED boot_size} / {@code fallback}: plain
 *     refusal;
 *     once an Install press brought back the same line: "Install failed" + Check now;</li>
 * <li>{@code incoming/READY} while {@code INSTALLED} or {@code REFUSED … pending}: not shown, but {@code stage} is
 *     still rung (the helper stages it once the install's second good start is done);</li>
 * <li>{@code REFUSED <s> interrupted} (a stage cut by a power cut or a kill): {@code stage} again, by itself, at most
 *     once per screen opening;</li>
 * <li>{@code STAGING} whose status file is older than {@link #STALE_STAGING_MS} while the stage service does not run:
 *     {@code stage} again, at most once per screen opening;</li>
 * <li>before a new download while the helper's line is {@code REFUSED} or {@code VERIFY_FAILED} (any serial):
 *     {@code clear} first (the kept {@code staged/} + {@code rollback/} copies go), and the download starts only once
 *     the clear has ended (it empties {@code incoming/});</li>
 * <li>{@code STAGED} and Check now pressed on it: the check's verdict names another release, or none newer than the
 *     running build ({@link #clearStaged}): {@code clear} (the staged copy and the rollback copy go, the room comes
 *     back), and once the clear has ended the screen offers the new release or nothing (final review I5, M5);</li>
 * <li>{@code REFUSED <s> fallback} / {@code boot_size} from a stage, the fallback flag now {@code ok}: {@code stage}
 *     again by itself, once per status line and screen opening ({@link #restageKept}; the helper stages the files it kept
 *     in incoming/, helper m2);</li>
 * <li>{@code /data/chroma/ota/fallback} (helper, 0644, written at boot: {@code ok} or a reason word) holding a reason:
 *     no Download is offered ({@link #fallbackRefuses}; final review I4);</li>
 * <li>{@code sys.chroma.ota} still {@code stage} while the stage service does not run is free (a foreign app may have
 *     set it).</li>
 * </ul>
 */
public final class OtaHelperRules {
    private OtaHelperRules() {
    }

    public static final String STAGE_SERVICE = "chroma-ota-stage", APPLY_SERVICE = "chroma-ota-apply",
            CLEAR_SERVICE = "chroma-ota-clear";
    public static final long STALE_STAGING_MS = 15 * 60_000L;

    /** init's property for a service's state ("running" while it runs). */
    public static String serviceProperty(String service) {
        return "init.svc." + service;
    }

    /** The first word of the detail (REFUSED's reason). */
    public static String word(OtaStatus s) {
        if (s == null || s.detail.isEmpty()) return "";
        int sp = s.detail.indexOf(' ');
        return sp < 0 ? s.detail : s.detail.substring(0, sp);
    }

    /**
     * {@code REFUSED <s> rearm} / {@code armed} with {@code s > 0}: the staged copy can be installed again (the helper
     * accepts apply). Serial 0 means nothing is staged (the helper writes 0 then): no Install offer, the plain refusal.
     */
    public static boolean installAgain(OtaStatus s) {
        if (s == null || s.serial <= 0) return false;
        // the apply script stopped part way: Install re-arms (old system) or changes nothing (installRefusedAgain)
        if (s.state == OtaStatus.State.INSTALL_INCOMPLETE) return true;
        if (s.state != OtaStatus.State.REFUSED) return false;
        String w = word(s);
        return "rearm".equals(w) || "armed".equals(w) || "restart".equals(w);
    }



    /**
     * Whether {@code incoming/READY} is shown ("verifying"): not while an install waits for its second good start
     * ({@code INSTALLED}, or {@code REFUSED … pending}): that result stays on screen. {@code stage} is still rung
     * ({@link #ringStageForReady}): the helper keeps READY while pending and stages it once pending is gone.
     */
    public static boolean readyShown(OtaStatus raw) {
        if (raw == null) return true;
        if (raw.state == OtaStatus.State.INSTALLED || raw.state == OtaStatus.State.INSTALL_INCOMPLETE
                || raw.state == OtaStatus.State.ROLLBACK_INCOMPLETE) {
            return false;
        }
        return !(raw.state == OtaStatus.State.REFUSED && "pending".equals(word(raw)));
    }

    /**
     * Whether a finished download waits for a restart: the last install still waits for its second good start
     * ({@code INSTALLED}, or {@code REFUSED … pending}), so the helper keeps READY and does nothing with it. The
     * screen says "restart first" then, not "available" + Download again (seen 2026-12-23).
     */
    public static boolean readyNeedsRestart(boolean readyFile, OtaStatus raw) {
        return readyFile && raw != null && (raw.state == OtaStatus.State.INSTALLED
                || (raw.state == OtaStatus.State.REFUSED && "pending".equals(word(raw))));
    }

    /**
     * Ring {@code stage} for {@code incoming/READY} (on the screen's 10 s throttle): the helper's shown line is IDLE,
     * or the raw line is one that hides READY (an install pending: the helper takes READY once it is gone).
     *
     * @param readyFile READY exists and no download runs
     * @param raw       the helper's line as written
     * @param shown     the line the screen goes by (a result the user moved on from = IDLE)
     */
    public static boolean ringStageForReady(boolean readyFile, OtaStatus raw, OtaStatus shown) {
        if (!readyFile) return false;
        if (shown == null || shown.state == OtaStatus.State.IDLE) return true;
        return !readyShown(raw);
    }

    /**
     * Whether a finished download is handed to the helper without the update screen: when a download ends
     * ({@code justDownloaded}: an older release's result does not count, the user moved on from it by downloading) and
     * after a start (the last install is finished then).
     */
    public static boolean stageInBackground(boolean readyFile, OtaStatus raw, boolean justDownloaded) {
        return ringStageForReady(readyFile, raw, justDownloaded && raw != null && raw.isResult() ? OtaStatus.IDLE : raw);
    }

    /**
     * Whether to ring {@code stage} by itself now.
     *
     * @param statusAgeMs  age of the status file (now - its mtime); negative or unknown: not stale
     * @param stageRunning init says the stage service runs
     * @param alreadyRung  this screen opening already rang it once
     */
    public static boolean stageAgain(OtaStatus s, long statusAgeMs, boolean stageRunning, boolean alreadyRung) {
        if (s == null || alreadyRung) return false;
        if (s.state == OtaStatus.State.REFUSED && "interrupted".equals(word(s))) return true;
        return s.state == OtaStatus.State.STAGING && statusAgeMs > STALE_STAGING_MS && !stageRunning;
    }

    /**
     * A new download must first ring {@code clear}: the helper's line (seen or not) is REFUSED or VERIFY_FAILED, and
     * it is not the line already cleared for ({@code clearedLine}): {@code clear} also empties {@code incoming/}, and
     * when it cannot change the line (an install pending) a second clear would only delete the {@code .part} files.
     */
    public static boolean clearBeforeDownload(OtaStatus raw, String clearedLine) {
        return raw != null && (raw.state == OtaStatus.State.REFUSED || raw.state == OtaStatus.State.VERIFY_FAILED)
                && !raw.line().equals(clearedLine);
    }

    /**
     * Install was pressed on a {@code REFUSED rearm/armed} line and the helper wrote that very line again (the file
     * changed after the press, the line did not): the retry failed, the screen shows "Install failed".
     *
     * @param pressedLine  the line when Install was pressed (null: not pressed)
     * @param pressedMtime the status file's mtime then
     */
    public static boolean installRefusedAgain(OtaStatus now, long nowMtime, String pressedLine, long pressedMtime) {
        return now != null && installAgain(now) && now.line().equals(pressedLine) && nowMtime > pressedMtime;
    }

    /** {@code sys.chroma.ota} lets a new {@code stage} through: not {@code stage}, or its service does not run. */
    public static boolean stageFree(String property, boolean stageRunning) {
        return !OtaRequest.STAGE.equals(property) || !stageRunning;
    }

    /** The {@code clear} asked has ended: the property left {@code clear} and its service does not run. */
    public static boolean clearDone(String property, boolean clearRunning) {
        return !OtaRequest.CLEAR.equals(property) && !clearRunning;
    }

    /** The helper's fallback flag file (root 0644): {@code ok}, or a word saying why an install would be refused. */
    public static final String FALLBACK_PATH = "/data/chroma/ota/fallback";

    /**
     * After Check now on {@code STAGED}: drop the staged release ({@code clear}) because the check found another
     * release ({@code AVAILABLE} with a different serial: newer, or the staged one was withdrawn) or none newer than
     * the running build ({@code UP_TO_DATE}: the staged one was withdrawn). A check with no verdict (failed, rate
     * limited) keeps it. No update file in the channel at all answers NONE (404): kept, Install stays.
     */
    public static boolean clearStaged(OtaStatus raw, OtaCheck.Kind kind, int latestSerial) {
        if (raw == null || raw.state != OtaStatus.State.STAGED || kind == null) return false;
        if (kind == OtaCheck.Kind.UP_TO_DATE) return true;
        return kind == OtaCheck.Kind.AVAILABLE && latestSerial != raw.serial;
    }

    /**
     * The fallback flag file's content (null: no file) refuses an update: its first line is something other than
     * {@code ok}. No file, an empty one or an empty first line is unknown: as before the flag existed (the helper still
     * checks at apply).
     */
    public static boolean fallbackRefuses(String content) {
        String s = firstLine(content);
        return s != null && !s.isEmpty() && !"ok".equals(s);
    }

    /** The fallback flag file reads exactly {@code ok} (one line). */
    public static boolean fallbackOk(String content) {
        return "ok".equals(firstLine(content));
    }

    private static String firstLine(String content) {
        if (content == null) return null;
        String s = content;
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /**
     * Ring {@code stage} without READY (helper m2): the line is a stage-time {@code REFUSED <s> fallback} or
     * {@code boot_size} (the five files stay in incoming/; an apply-time fallback refusal leaves none, and the helper
     * then does nothing) and the fallback flag now reads {@code ok}. Once per {@link #restageKey}.
     */
    public static boolean restageKept(OtaStatus raw, String fallbackContent) {
        if (raw == null || raw.state != OtaStatus.State.REFUSED) return false;
        String w = word(raw);
        return ("fallback".equals(w) || "boot_size".equals(w)) && fallbackOk(fallbackContent);
    }

    /**
     * What one {@link #restageKept} ring is remembered by (per screen opening): the status line only, so the helper
     * writing the same refusal again (new file time) never brings a second ring: no loop.
     */
    public static String restageKey(OtaStatus raw) {
        return raw == null ? "" : raw.line();
    }
}
