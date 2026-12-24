package org.prism.projector.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the Software update screen shows: one status line (a key of {@code strings_ota.xml} without its {@code ota_}
 * prefix, with its format arguments), the install warning or not, and the buttons, from the root helper's status,
 * the download service's state, the last check and whether a check is running. First match wins:
 * <ol>
 * <li>helper {@code APPLYING} (the helper asked the restart): {@code status_restarting}, no button;</li>
 * <li>{@code INSTALLED}: {@code status_installed(version)}; {@code ROLLED_BACK}: {@code status_rolled_back};
 *     {@code INSTALL_FAILED} / {@code REFUSED}: {@code error_install_failed} ({@code REFUSED rearm} / {@code armed}:
 *     {@code status_ready} + the warning + Install now, the staged copy is kept); {@code VERIFY_FAILED}:
 *     {@code error_verify_failed}; {@code NOT_NEWER}: {@code error_not_newer}; {@code NO_SPACE}:
 *     {@code error_no_space(missing)}; each with Check now, except {@code NO_SPACE}: Download, which sends
 *     {@code stage} again (the helper keeps {@code staged/}: {@link #action}); the screen passes {@code IDLE} once the
 *     user has moved on from a result (see AboutUpdateActivity), and a result older than the release the last check
 *     found ({@code AVAILABLE} with a higher serial) does not hide it, except {@code NO_SPACE} (staged/ still holds
 *     the room);</li>
 * <li>{@code INSTALL_INCOMPLETE} (not a result: always shown): {@code error_install_failed} + the warning + Install
 *     now + Check now ({@code s > 0}; after an Install press that brought back the same line: Check now only);
 *     {@code REFUSED restart}: {@code error_restart_first} + the warning + Install now + Check now (the same no-loop
 *     rule); {@code REFUSED boot_size} / {@code fallback}: as other refusals;</li>
 * <li>{@code ROLLBACK_INCOMPLETE} (not a result): {@code error_install_failed} + Check now;</li>
 * <li>{@code STAGING}: {@code status_verifying}, no button; {@code STAGED}: {@code status_ready} + the install
 *     warning + Install now + Check now (a check finding another release drops the staged one:
 *     {@link OtaHelperRules#clearStaged}), while a check runs: {@code status_checking}, no button;</li>
 * <li>the download finished ({@code incoming/READY}, the screen starts the helper's stage):
 *     {@code status_verifying}, no button;</li>
 * <li>the download runs: {@code status_downloading(percent)} + Pause; waiting for Wi-Fi or Ethernet:
 *     {@code status_waiting_network} + Pause; waiting for the end of standby: no text of its own (downloading);</li>
 * <li>the download's last end: {@code stopped} (the user's Pause): {@code status_paused} + Resume;
 *     {@code download_failed}: {@code status_download_failed} + Download; {@code manifest_changed}:
 *     {@code status_withdrawn} + Check now; {@code error_no_space}: {@code error_no_space(missing)} + Download;
 *     {@code error_verify_failed}: {@code error_verify_failed} + Download;</li>
 * <li>a check runs: {@code status_checking}, no button;</li>
 * <li>the last check: {@code AVAILABLE}: {@code status_available(version, size)} + What's new + Download;
 *     {@code UP_TO_DATE}: {@code status_up_to_date} + Check now (also {@code NONE}, no update file published); {@code FAILED} / {@code RATE_LIMITED} (or anything
 *     else): {@code status_check_failed} + Check now; no check yet: no status line, Check now.</li>
 * </ol>
 * When the helper's fallback flag refuses an update ({@link OtaHelperRules#fallbackRefuses}), every view offering
 * Download or Resume (a new download) shows {@code error_install_failed} + Check now instead: the text the screen shows
 * for the helper's own {@code REFUSED <s> fallback} (helper {@code NO_SPACE}'s Download is a re-stage: kept).
 * <p>While the helper's stage or apply runs, {@link #during} turns the view into "checking" with a percent bar from
 * the helper's progress file ({@link OtaProgress}).
 * <p>Sizes are {@link Bytes} arguments: the screen formats them in the user's language.
 */
public final class OtaScreen {
    private OtaScreen() {
    }

    public static final String BUTTON_CHECK = "button_check", BUTTON_NOTES = "button_release_notes",
            BUTTON_DOWNLOAD = "button_download", BUTTON_PAUSE = "button_pause", BUTTON_RESUME = "button_resume",
            BUTTON_INSTALL = "button_install";

    /** Every status key {@link #show} can return ({@link #unpacking} adds {@code status_unpacking}, {@link #during} {@code status_last_check}; each is a string {@code ota_<key>} approved by the user). */
    public static final Set<String> STATUS_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "status_restarting", "status_installed", "status_rolled_back", "error_install_failed",
            "error_verify_failed", "error_restart_first", "error_not_newer", "error_no_space", "status_verifying", "status_ready",
            "status_downloading", "status_waiting_network", "status_paused",
            "status_download_failed", "status_withdrawn", "status_checking", "status_available", "status_up_to_date", "status_check_failed")));

    public static final Set<String> BUTTON_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            BUTTON_CHECK, BUTTON_NOTES, BUTTON_DOWNLOAD, BUTTON_PAUSE, BUTTON_RESUME, BUTTON_INSTALL)));

    /** What a button press does. {@link #STAGE}: the helper's {@code stage} again, from its kept {@code staged/}. */
    public enum Action { CHECK, NOTES, DOWNLOAD, PAUSE, RESUME, INSTALL, STAGE, NONE }

    /**
     * The action of {@code button} in the state {@code helper} (the effective status the screen shows): Download under
     * a helper {@code NO_SPACE} re-sends {@code stage} (the files are kept in {@code staged/}, no new download).
     */
    public static Action action(String button, OtaStatus helper) {
        if (button == null) return Action.NONE;
        switch (button) {
            case BUTTON_CHECK: return Action.CHECK;
            case BUTTON_NOTES: return Action.NOTES;
            case BUTTON_DOWNLOAD:
                return helper != null && helper.state == OtaStatus.State.NO_SPACE ? Action.STAGE : Action.DOWNLOAD;
            case BUTTON_PAUSE: return Action.PAUSE;
            case BUTTON_RESUME: return Action.RESUME;
            case BUTTON_INSTALL: return Action.INSTALL;
            default: return Action.NONE;
        }
    }

    /** A size in bytes, shown formatted (e.g. "812 MB"). */
    public static final class Bytes {
        public final long n;

        public Bytes(long n) {
            this.n = n;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Bytes && ((Bytes) o).n == n;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(n);
        }

        @Override
        public String toString() {
            return n + " B";
        }
    }

    /** The download service as the screen sees it. */
    public static final class DownloadState {
        /** A job runs. */
        public final boolean running;
        public final int percent;
        /** {@code incoming/READY} exists: the download is complete. */
        public final boolean ready;
        /** The last job's end code ({@link OtaDownloadRules}'s ERR_*), or null when none is known. */
        public final String end;
        /** Bytes missing with {@code error_no_space}. */
        public final long missing;
        /** The running job waits for Wi-Fi or Ethernet. */
        public final boolean noNetwork;

        /** The download is complete but waits for a restart ({@link OtaHelperRules#readyNeedsRestart}). */
        public final boolean needsRestart;

        public DownloadState(boolean running, boolean noNetwork, int percent, boolean ready, String end, long missing) {
            this(running, noNetwork, percent, ready, end, missing, false);
        }

        public DownloadState(boolean running, boolean noNetwork, int percent, boolean ready, String end, long missing,
                             boolean needsRestart) {
            this.needsRestart = needsRestart;
            this.running = running;
            this.noNetwork = noNetwork;
            this.percent = percent;
            this.ready = ready;
            this.end = end;
            this.missing = missing;
        }

        public static final DownloadState NONE = new DownloadState(false, false, 0, false, null, 0);
    }

    /** One screen state. {@code statusKey} null: no status line. */
    public static final class View {
        public final String statusKey;
        public final Object[] args;
        public final List<String> buttons;
        public final boolean warning;
        /** The helper's check percent under the status line (0..99), -1: no bar. */
        public final int progress;

        View(String statusKey, boolean warning, List<String> buttons, Object... args) {
            this(statusKey, warning, -1, buttons, args);
        }

        View(String statusKey, boolean warning, int progress, List<String> buttons, Object... args) {
            this.statusKey = statusKey;
            this.args = args;
            this.buttons = Collections.unmodifiableList(buttons);
            this.warning = warning;
            this.progress = progress;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof View)) return false;
            View v = (View) o;
            return java.util.Objects.equals(statusKey, v.statusKey) && Arrays.equals(args, v.args)
                    && buttons.equals(v.buttons) && warning == v.warning && progress == v.progress;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(statusKey, buttons, warning, progress) * 31 + Arrays.hashCode(args);
        }

        @Override
        public String toString() {
            return statusKey + Arrays.toString(args) + buttons + (warning ? " +warning" : "")
                    + (progress >= 0 ? " " + progress + "%" : "");
        }
    }

    private static View v(String key, List<String> buttons, Object... args) {
        return new View(key, false, buttons, args);
    }

    private static List<String> none() {
        return Collections.emptyList();
    }

    private static List<String> of(String... b) {
        return Arrays.asList(b);
    }

    /**
     * @param lastCheck the last check's verdict (null: none yet)
     * @param version   the available release's version (for AVAILABLE)
     * @param bytes     what the available release downloads, in bytes (for AVAILABLE)
     * @param helper    the helper's status (null = IDLE)
     * @param dl        the download (null = nothing known)
     * @param checking  a check runs now
     */
    public static View show(OtaCheck.Kind lastCheck, String version, long bytes, OtaStatus helper, DownloadState dl,
                            boolean checking) {
        return show(lastCheck, version, 0, bytes, helper, dl, checking);
    }

    /**
     * As {@link #show(OtaCheck.Kind, String, long, OtaStatus, DownloadState, boolean)}, with the serial of the
     * available release: a helper result for an older serial gives way to it.
     */
    public static View show(OtaCheck.Kind lastCheck, String version, int availableSerial, long bytes, OtaStatus helper,
                            DownloadState dl, boolean checking) {
        return show(lastCheck, version, availableSerial, bytes, helper, dl, checking, false);
    }

    /**
     * As above; {@code installRefusedAgain}: an Install press on this {@code REFUSED rearm/armed} line brought back the
     * same line ({@link OtaHelperRules#installRefusedAgain}): "Install failed" + Check now instead of Install.
     */
    public static View show(OtaCheck.Kind lastCheck, String version, int availableSerial, long bytes, OtaStatus helper,
                            DownloadState dl, boolean checking, boolean installRefusedAgain) {
        return show(lastCheck, version, availableSerial, bytes, helper, dl, checking, installRefusedAgain, false);
    }

    /**
     * As above; {@code fallbackRefused}: the helper's fallback flag refuses updates ({@link
     * OtaHelperRules#fallbackRefuses}): no Download / Resume, "Install failed" + Check now instead.
     */
    public static View show(OtaCheck.Kind lastCheck, String version, int availableSerial, long bytes, OtaStatus helper,
                            DownloadState dl, boolean checking, boolean installRefusedAgain, boolean fallbackRefused) {
        View v = view(lastCheck, version, availableSerial, bytes, helper, dl, checking, installRefusedAgain);
        boolean stage = helper != null && helper.state == OtaStatus.State.NO_SPACE;
        if (fallbackRefused && !stage
                && (v.buttons.contains(BUTTON_DOWNLOAD) || v.buttons.contains(BUTTON_RESUME))) {
            return v("error_install_failed", of(BUTTON_CHECK));
        }
        return v;
    }

    private static View view(OtaCheck.Kind lastCheck, String version, int availableSerial, long bytes, OtaStatus helper,
                             DownloadState dl, boolean checking, boolean installRefusedAgain) {
        OtaStatus h = helper == null ? OtaStatus.IDLE : helper;
        // NO_SPACE stays: staged/ still holds the room, and its Download re-sends stage (see #action)
        if (h.isResult() && h.state != OtaStatus.State.NO_SPACE && lastCheck == OtaCheck.Kind.AVAILABLE
                && availableSerial > h.serial) {
            h = OtaStatus.IDLE;
        }
        DownloadState d = dl == null ? DownloadState.NONE : dl;
        switch (h.state) {
            case APPLYING: return v("status_restarting", none());
            case INSTALLED: return v("status_installed", of(BUTTON_CHECK), h.detail);
            case ROLLED_BACK: return v("status_rolled_back", of(BUTTON_CHECK));
            case REFUSED:
                // the staged copy is kept and Install re-verifies it (helper ruling 2026-12-17)
                // with Check now too: moving on is always possible; once a retry brought back the same line: failed
                if (OtaHelperRules.installAgain(h) && !installRefusedAgain) {
                    // REFUSED restart: "Restart the projector, then press Install now." (user-approved 2026-12-17)
                    return new View("restart".equals(OtaHelperRules.word(h)) ? "error_restart_first" : "status_ready",
                            true, of(BUTTON_INSTALL, BUTTON_CHECK));
                }
                return v("error_install_failed", of(BUTTON_CHECK));
            case ROLLBACK_INCOMPLETE:
                // the fallback's rollback stopped part way: nothing to press but Check now (no text of its own yet)
                return v("error_install_failed", of(BUTTON_CHECK));
            case INSTALL_INCOMPLETE:
                // the apply script stopped part way, arming kept: Install re-arms; once it brought back the same line
                // (the new serial runs, nothing to re-arm): Check now only
                if (OtaHelperRules.installAgain(h) && !installRefusedAgain) {
                    return new View("error_install_failed", true, of(BUTTON_INSTALL, BUTTON_CHECK));
                }
                return v("error_install_failed", of(BUTTON_CHECK));
            case INSTALL_FAILED: return v("error_install_failed", of(BUTTON_CHECK));
            case VERIFY_FAILED: return v("error_verify_failed", of(BUTTON_CHECK));
            case NOT_NEWER: return v("error_not_newer", of(BUTTON_CHECK));
            case NO_SPACE: return v("error_no_space", of(BUTTON_DOWNLOAD), new Bytes(Math.max(0, h.missingBytes())));
            case STAGING: return v("status_verifying", none());
            case STAGED:
                // Check now too: a staged release that was withdrawn or superseded can be dropped (final review I5)
                if (checking) return v("status_checking", none());
                return new View("status_ready", true, of(BUTTON_INSTALL, BUTTON_CHECK));
            default: break;
        }
        if (d.ready) return v("status_verifying", none());
        if (d.needsRestart && !d.running) {
            return checking ? v("status_checking", none()) : v("error_restart_first", of(BUTTON_CHECK));
        }
        if (d.running) {
            if (d.noNetwork) return v("status_waiting_network", of(BUTTON_PAUSE));
            return v("status_downloading", of(BUTTON_PAUSE), Math.max(0, Math.min(100, d.percent)));
        }
        if (d.end != null) {
            switch (d.end) {
                case OtaDownloadRules.ERR_STOPPED: return v("status_paused", of(BUTTON_RESUME));
                case OtaDownloadRules.ERR_FAILED: return v("status_download_failed", of(BUTTON_DOWNLOAD));
                case OtaDownloadRules.ERR_CHANGED: return v("status_withdrawn", of(BUTTON_CHECK));
                case OtaDownloadRules.ERR_NO_SPACE:
                    return v("error_no_space", of(BUTTON_DOWNLOAD), new Bytes(Math.max(0, d.missing)));
                case OtaDownloadRules.ERR_VERIFY: return v("error_verify_failed", of(BUTTON_DOWNLOAD));
                default: break;
            }
        }
        if (checking) return v("status_checking", none());
        if (lastCheck == null) return v(null, of(BUTTON_CHECK));
        switch (lastCheck) {
            case AVAILABLE:
                return v("status_available", of(BUTTON_NOTES, BUTTON_DOWNLOAD), version == null ? "" : version,
                        new Bytes(Math.max(0, bytes)));
            case UP_TO_DATE:
            case NONE:          // no update file in the channel: nothing to install
                return v("status_up_to_date", of(BUTTON_CHECK));
            default:
                return v("status_check_failed", of(BUTTON_CHECK));
        }
    }

    /**
     * {@code v} while the root helper works ({@code helper}: the status shown):
     * <ul>
     * <li>{@code APPLYING}: unchanged ("Restarting to install...");</li>
     * <li>{@code applyBusy} (the apply service runs, or Install was just pressed and the helper has not answered):
     *     {@code status_last_check} (its own words: with the download check's it looked like the same check starting
     *     again, user 2026-12-24), no button (Install can not be pressed again), the apply's percent bar;</li>
     * <li>{@code stageBusy} (the stage service runs) under {@code status_verifying}: the stage's percent bar;</li>
     * <li>else unchanged (no bar).</li>
     * </ul>
     * The bar starts at 0 until the helper's progress file names this phase.
     */
    public static View during(View v, OtaStatus helper, boolean applyBusy, boolean stageBusy, OtaProgress p) {
        if (helper != null && helper.state == OtaStatus.State.APPLYING) return v;
        if (applyBusy) return new View("status_last_check", false, OtaProgress.percent(p, OtaProgress.APPLY), none());
        if (stageBusy && "status_verifying".equals(v.statusKey)) {
            return new View(v.statusKey, v.warning, OtaProgress.percent(p, OtaProgress.STAGE), v.buttons, v.args);
        }
        return v;
    }

    /**
     * {@code v} while the download service unpacks and checks what it downloaded ({@code work}: its percent, -1: still
     * downloading): "Unpacking the update..." with its own bar, instead of "Downloading... 100%" standing still for
     * minutes (user 2026-12-24). The buttons stay (Pause works then too).
     */
    public static View unpacking(View v, int work) {
        if (work < 0 || !"status_downloading".equals(v.statusKey)) return v;
        return new View("status_unpacking", false, Math.min(100, work), v.buttons);
    }

    /** What the available release downloads: both images' {@code .gz} and the apply template. */
    public static long downloadBytes(OtaManifest m) {
        return m == null ? 0 : m.system.gzSize + m.boot.gzSize + m.applySize;
    }
}
