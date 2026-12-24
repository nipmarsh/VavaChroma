package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import org.prism.projector.core.OtaScreen.Bytes;
import org.prism.projector.core.OtaScreen.DownloadState;
import org.prism.projector.core.OtaScreen.View;

public class OtaScreenTest {
    private static final OtaCheck.Kind AVAILABLE = OtaCheck.Kind.AVAILABLE;
    private static final long SIZE = 822_242_733L;

    private static View show(OtaCheck.Kind k, OtaStatus h, DownloadState d, boolean checking) {
        return OtaScreen.show(k, "1.2.0", SIZE, h, d, checking);
    }

    private static OtaStatus st(String line) {
        return OtaStatus.parse(line);
    }

    private static DownloadState running(int percent) {
        return new DownloadState(true, false, percent, false, null, 0);
    }

    private static DownloadState ended(String code, long missing) {
        return new DownloadState(false, false, 40, false, code, missing);
    }

    @Test
    public void applyingHasNoButtons() {
        // APPLYING: the helper asked the restart (2026-12-18: "Restarting to install..." just before it)
        View v = show(AVAILABLE, st("APPLYING 3 1.2.0"), running(50), true);
        assertEquals("status_restarting", v.statusKey);
        assertEquals(-1, v.progress);
        assertTrue(v.buttons.isEmpty());
        assertFalse(v.warning);
    }

    @Test
    public void stagedShowsWarningAndInstall() {
        View v = show(AVAILABLE, st("STAGED 3 1.2.0"), DownloadState.NONE, false);
        assertEquals("status_ready", v.statusKey);
        assertTrue(v.warning);
        // final review I5: Check now too, so a staged release that was withdrawn or superseded can be dropped
        assertEquals(Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK), v.buttons);
        assertEquals(OtaScreen.Action.CHECK, OtaScreen.action(OtaScreen.BUTTON_CHECK, st("STAGED 3 1.2.0")));
        // Install now always comes with the warning, on "Ready" or (a re-arm: INSTALL_INCOMPLETE, REFUSED restart)
        // on "Install failed"; the warning never without Install
        for (View o : everyView()) {
            assertEquals(o.toString(), o.buttons.contains(OtaScreen.BUTTON_INSTALL), o.warning);
            if (o.warning) assertTrue(o.toString(), Arrays.asList("status_ready", "error_install_failed", "error_restart_first")
                    .contains(o.statusKey));
        }
    }

    @Test
    public void stagedWhileACheckRunsShowsChecking() {
        // Check now pressed on "Ready to install": the check shows, no Install until its verdict is in
        View v = show(AVAILABLE, st("STAGED 3 1.2.0"), DownloadState.NONE, true);
        assertEquals("status_checking", v.statusKey);
        assertTrue(v.buttons.isEmpty());
        assertFalse(v.warning);
    }

    private static View fb(OtaCheck.Kind k, OtaStatus h, DownloadState d, boolean refused) {
        return OtaScreen.show(k, "1.2.0", 9, SIZE, h, d, false, false, refused);
    }

    @Test
    public void fallbackRefusalHidesDownloadAndResume() {
        // final review I4: the helper's ota/fallback says the fallback is not in place: no 2 GB download it will refuse
        View failed = new View("error_install_failed", false, Collections.singletonList(OtaScreen.BUTTON_CHECK));
        assertEquals(failed, fb(AVAILABLE, OtaStatus.IDLE, DownloadState.NONE, true));
        assertEquals(failed, fb(AVAILABLE, OtaStatus.IDLE, ended(OtaDownloadRules.ERR_FAILED, 0), true));
        assertEquals(failed, fb(AVAILABLE, OtaStatus.IDLE, ended(OtaDownloadRules.ERR_STOPPED, 0), true));
        assertEquals(failed, fb(AVAILABLE, OtaStatus.IDLE, ended(OtaDownloadRules.ERR_NO_SPACE, 5), true));
        assertEquals(failed, fb(AVAILABLE, OtaStatus.IDLE, ended(OtaDownloadRules.ERR_VERIFY, 0), true));
        // not refused (no file, "ok"): as before
        assertEquals("status_available", fb(AVAILABLE, OtaStatus.IDLE, DownloadState.NONE, false).statusKey);
        // what offers no download stays as it is
        assertEquals("status_up_to_date", fb(OtaCheck.Kind.UP_TO_DATE, OtaStatus.IDLE, DownloadState.NONE, true).statusKey);
        assertEquals("status_ready", fb(AVAILABLE, st("STAGED 3"), DownloadState.NONE, true).statusKey);
        assertEquals("status_downloading", fb(AVAILABLE, OtaStatus.IDLE, running(5), true).statusKey);
        // helper NO_SPACE: its Download re-sends stage from staged/ (no download): kept
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_DOWNLOAD),
                fb(AVAILABLE, st("NO_SPACE 3 9"), DownloadState.NONE, true).buttons);
        // never a Download or Resume button while refused, whatever the state (except helper NO_SPACE's stage)
        for (OtaStatus.State s : OtaStatus.State.values()) {
            OtaStatus h = st(s.name() + " 3" + (s == OtaStatus.State.NO_SPACE ? " 9" : " 1.2.0"));
            if (s == OtaStatus.State.NO_SPACE) continue;
            for (OtaCheck.Kind k : OtaCheck.Kind.values()) {
                for (String e : new String[] {null, OtaDownloadRules.ERR_STOPPED, OtaDownloadRules.ERR_FAILED,
                        OtaDownloadRules.ERR_NO_SPACE, OtaDownloadRules.ERR_VERIFY}) {
                    View v = fb(k, h, e == null ? DownloadState.NONE : ended(e, 1), true);
                    assertFalse(v.toString(), v.buttons.contains(OtaScreen.BUTTON_DOWNLOAD));
                    assertFalse(v.toString(), v.buttons.contains(OtaScreen.BUTTON_RESUME));
                }
            }
        }
    }

    @Test
    public void availableShowsNotesAndDownload() {
        View v = show(AVAILABLE, OtaStatus.IDLE, DownloadState.NONE, false);
        assertEquals("status_available", v.statusKey);
        assertArrayEquals(new Object[] {"1.2.0", new Bytes(SIZE)}, v.args);
        assertEquals(Arrays.asList(OtaScreen.BUTTON_NOTES, OtaScreen.BUTTON_DOWNLOAD), v.buttons);
    }

    @Test
    public void downloadBytesAreTheThreeAssets() {
        OtaManifest m = OtaManifest.parse(OtaFixtures.JSON);
        assertEquals(m.system.gzSize + m.boot.gzSize + m.applySize, OtaScreen.downloadBytes(m));
        assertEquals(0, OtaScreen.downloadBytes(null));
    }

    @Test
    public void runningShowsPercentAndPause() {
        View v = show(AVAILABLE, OtaStatus.IDLE, running(42), false);
        assertEquals("status_downloading", v.statusKey);
        assertArrayEquals(new Object[] {42}, v.args);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_PAUSE), v.buttons);
        assertArrayEquals(new Object[] {100}, show(AVAILABLE, null, running(130), false).args);
    }

    @Test
    public void pausedShowsResume() {
        View v = show(AVAILABLE, OtaStatus.IDLE, ended(OtaDownloadRules.ERR_STOPPED, 0), false);
        assertEquals("status_paused", v.statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_RESUME), v.buttons);
    }

    @Test
    public void downloadEndsMapToTheirTexts() {
        assertEquals("status_download_failed",
                show(AVAILABLE, null, ended(OtaDownloadRules.ERR_FAILED, 0), false).statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_DOWNLOAD),
                show(AVAILABLE, null, ended(OtaDownloadRules.ERR_FAILED, 0), false).buttons);
        View w = show(AVAILABLE, null, ended(OtaDownloadRules.ERR_CHANGED, 0), false);
        assertEquals("status_withdrawn", w.statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), w.buttons);
        assertEquals("error_verify_failed",
                show(AVAILABLE, null, ended(OtaDownloadRules.ERR_VERIFY, 0), false).statusKey);
        View n = show(AVAILABLE, null, ended(OtaDownloadRules.ERR_NO_SPACE, 123_456_789L), false);
        assertEquals("error_no_space", n.statusKey);
        assertArrayEquals(new Object[] {new Bytes(123_456_789L)}, n.args);
        // an unknown code falls through to the check's result
        assertEquals("status_available", show(AVAILABLE, null, ended("weird", 0), false).statusKey);
    }

    @Test
    public void noSpaceShowsMissingAmount() {
        // Review Focus 3: the helper refuses the stage for lack of room; the screen says how much to free
        View v = show(AVAILABLE, st("NO_SPACE 3 2171715469"), DownloadState.NONE, false);
        assertEquals("error_no_space", v.statusKey);
        assertArrayEquals(new Object[] {new Bytes(2_171_715_469L)}, v.args);
        // the files stay in staged/: the same "Download" label, but it sends stage again (no new download)
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_DOWNLOAD), v.buttons);
        assertEquals(OtaScreen.Action.STAGE, OtaScreen.action(OtaScreen.BUTTON_DOWNLOAD, st("NO_SPACE 3 2171715469")));
        // everywhere else Download downloads
        assertEquals(OtaScreen.Action.DOWNLOAD, OtaScreen.action(OtaScreen.BUTTON_DOWNLOAD, OtaStatus.IDLE));
        assertEquals(OtaScreen.Action.DOWNLOAD, OtaScreen.action(OtaScreen.BUTTON_DOWNLOAD, null));
        assertEquals(OtaScreen.Action.DOWNLOAD,
                OtaScreen.action(OtaScreen.BUTTON_DOWNLOAD, st("VERIFY_FAILED 3")));
        assertEquals(OtaScreen.Action.CHECK, OtaScreen.action(OtaScreen.BUTTON_CHECK, st("NO_SPACE 3 9")));
        assertEquals(OtaScreen.Action.INSTALL, OtaScreen.action(OtaScreen.BUTTON_INSTALL, st("STAGED 3")));
        assertEquals(OtaScreen.Action.RESUME, OtaScreen.action(OtaScreen.BUTTON_RESUME, null));
        assertEquals(OtaScreen.Action.PAUSE, OtaScreen.action(OtaScreen.BUTTON_PAUSE, null));
        assertEquals(OtaScreen.Action.NOTES, OtaScreen.action(OtaScreen.BUTTON_NOTES, null));
        assertEquals(OtaScreen.Action.NONE, OtaScreen.action("x", null));
        assertEquals(OtaScreen.Action.NONE, OtaScreen.action(null, null));
    }

    @Test
    public void reopenAfterTheDownloadEndedShowsTheEnd() {
        // the download ended while the screen was closed: the service keeps its end code, the reopened screen shows it
        // over the check's "available" (which is still true)
        String[][] ends = {{OtaDownloadRules.ERR_STOPPED, "status_paused", OtaScreen.BUTTON_RESUME},
                {OtaDownloadRules.ERR_FAILED, "status_download_failed", OtaScreen.BUTTON_DOWNLOAD},
                {OtaDownloadRules.ERR_CHANGED, "status_withdrawn", OtaScreen.BUTTON_CHECK},
                {OtaDownloadRules.ERR_NO_SPACE, "error_no_space", OtaScreen.BUTTON_DOWNLOAD},
                {OtaDownloadRules.ERR_VERIFY, "error_verify_failed", OtaScreen.BUTTON_DOWNLOAD}};
        for (String[] e : ends) {
            View v = OtaScreen.show(AVAILABLE, "1.2.0", 4, SIZE, OtaStatus.IDLE, ended(e[0], 5), false);
            assertEquals(e[0], e[1], v.statusKey);
            assertEquals(e[0], Collections.singletonList(e[2]), v.buttons);
        }
        // a READY end leaves no code: incoming/READY is read from the disk instead
        View r = OtaScreen.show(AVAILABLE, "1.2.0", 4, SIZE, OtaStatus.IDLE,
                new DownloadState(false, false, 100, true, null, 0), false);
        assertEquals("status_verifying", r.statusKey);
    }

    @Test
    public void noNetworkShowsItsReason() {
        View v = show(AVAILABLE, null, new DownloadState(true, true, 37, false, null, 0), false);
        assertEquals("status_waiting_network", v.statusKey);
        assertEquals(0, v.args.length);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_PAUSE), v.buttons);
        // not running (a stale flag): no network text
        assertEquals("status_available",
                show(AVAILABLE, null, new DownloadState(false, true, 0, false, null, 0), false).statusKey);
        // standby or a hash/unpack wait has no text of its own: downloading
        assertEquals("status_downloading", show(AVAILABLE, null, running(37), false).statusKey);
    }

    @Test
    public void newerReleaseBeatsAnOldResult() {
        // "Updated to version 1.1.0" (serial 3) must not hide 1.2.0 (serial 4) found by a later check
        View v = OtaScreen.show(AVAILABLE, "1.2.0", 4, SIZE, st("INSTALLED 3 1.1.0"), DownloadState.NONE, false);
        assertEquals("status_available", v.statusKey);
        assertEquals("status_available", OtaScreen.show(AVAILABLE, "1.2.0", 4, SIZE, st("ROLLED_BACK 3"),
                DownloadState.NONE, false).statusKey);
        // NO_SPACE stays even then: staged/ still holds the room; its Download re-sends stage
        View n = OtaScreen.show(AVAILABLE, "1.2.0", 4, SIZE, st("NO_SPACE 3 99"), DownloadState.NONE, false);
        assertEquals("error_no_space", n.statusKey);
        assertArrayEquals(new Object[] {new Bytes(99)}, n.args);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_DOWNLOAD), n.buttons);
        assertEquals(OtaScreen.Action.STAGE, OtaScreen.action(OtaScreen.BUTTON_DOWNLOAD, st("NO_SPACE 3 99")));
        // the same release (or no serial known): the result stays
        assertEquals("status_installed", OtaScreen.show(AVAILABLE, "1.2.0", 3, SIZE, st("INSTALLED 3 1.1.0"),
                DownloadState.NONE, false).statusKey);
        assertEquals("status_rolled_back", OtaScreen.show(AVAILABLE, "1.2.0", 0, SIZE, st("ROLLED_BACK 3"),
                DownloadState.NONE, false).statusKey);
        // not a check verdict of "available": the result stays
        assertEquals("status_installed", OtaScreen.show(OtaCheck.Kind.UP_TO_DATE, null, 9, 0, st("INSTALLED 3 1.1.0"),
                DownloadState.NONE, false).statusKey);
        // running states are never hidden
        assertEquals("status_ready", OtaScreen.show(AVAILABLE, "1.2.0", 9, SIZE, st("STAGED 3"),
                DownloadState.NONE, false).statusKey);
        assertEquals("status_restarting", OtaScreen.show(AVAILABLE, "1.2.0", 9, SIZE, st("APPLYING 3"),
                DownloadState.NONE, false).statusKey);
    }

    @Test
    public void reopenWhileStagingShowsVerifying() {
        // Review Focus 4: Back while the helper stages, then the screen is opened again: it re-reads the status file
        View v = show(null, st("STAGING 3"), DownloadState.NONE, false);
        assertEquals("status_verifying", v.statusKey);
        assertTrue(v.buttons.isEmpty());
        // READY written, the stage not started yet: the same line, still no button (no second trigger by hand)
        View r = show(AVAILABLE, OtaStatus.IDLE, new DownloadState(false, false, 100, true, null, 0), false);
        assertEquals("status_verifying", r.statusKey);
        assertTrue(r.buttons.isEmpty());
    }

    @Test
    public void rolledBackBeatsLastCheck() {
        View v = show(AVAILABLE, st("ROLLED_BACK 3"), running(10), true);
        assertEquals("status_rolled_back", v.statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
        assertEquals("status_installed", show(AVAILABLE, st("INSTALLED 3 1.2.0"), null, false).statusKey);
        assertArrayEquals(new Object[] {"1.2.0"}, show(AVAILABLE, st("INSTALLED 3 1.2.0"), null, false).args);
        assertEquals("error_install_failed", show(AVAILABLE, st("INSTALL_FAILED 3"), null, false).statusKey);
        assertEquals("error_install_failed", show(AVAILABLE, st("REFUSED 3 fallback"), null, false).statusKey);
        assertEquals("error_verify_failed", show(AVAILABLE, st("VERIFY_FAILED 3"), null, false).statusKey);
        assertEquals("error_not_newer", show(AVAILABLE, st("NOT_NEWER 3"), null, false).statusKey);
    }

    @Test
    public void checkResults() {
        assertEquals("status_checking", show(AVAILABLE, null, null, true).statusKey);
        assertTrue(show(AVAILABLE, null, null, true).buttons.isEmpty());
        assertEquals("status_up_to_date", show(OtaCheck.Kind.UP_TO_DATE, null, null, false).statusKey);
        // no update file published in the channel: nothing to install, said as "up to date", Check now stays
        View nothing = show(OtaCheck.Kind.NONE, null, null, false);
        assertEquals("status_up_to_date", nothing.statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), nothing.buttons);
        for (OtaCheck.Kind k : new OtaCheck.Kind[] {OtaCheck.Kind.FAILED, OtaCheck.Kind.RATE_LIMITED,
                OtaCheck.Kind.UNCHANGED}) {
            View v = show(k, null, null, false);
            assertEquals("status_check_failed", v.statusKey);
            assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
        }
        View none = show(null, null, null, false);
        assertNull(none.statusKey);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), none.buttons);
    }

    @Test
    public void everyKeyIsApproved() {
        for (View v : everyView()) {
            if (v.statusKey != null) assertTrue(v.statusKey, OtaScreen.STATUS_KEYS.contains(v.statusKey));
            assertTrue(v.toString(), OtaScreen.BUTTON_KEYS.containsAll(v.buttons));
        }
        // and the approved set is exactly what the table can return
        List<String> seen = new ArrayList<>();
        for (View v : everyView()) if (v.statusKey != null && !seen.contains(v.statusKey)) seen.add(v.statusKey);
        assertEquals(OtaScreen.STATUS_KEYS.size(), seen.size());
    }

    /** Every combination of the inputs' kinds. */
    private static List<View> everyView() {
        List<View> out = new ArrayList<>();
        List<OtaStatus> helpers = new ArrayList<>();
        for (OtaStatus.State s : OtaStatus.State.values()) {
            helpers.add(st(s.name() + " 3" + (s == OtaStatus.State.NO_SPACE ? " 9" : " 1.2.0")));
        }
        helpers.add(st("REFUSED 3 restart"));
        helpers.add(st("REFUSED 3 rearm"));
        List<DownloadState> dls = new ArrayList<>(Arrays.asList(null, DownloadState.NONE, running(5),
                new DownloadState(true, true, 5, false, null, 0), new DownloadState(false, false, 100, true, null, 0)));
        for (String e : new String[] {OtaDownloadRules.ERR_STOPPED, OtaDownloadRules.ERR_FAILED,
                OtaDownloadRules.ERR_CHANGED, OtaDownloadRules.ERR_NO_SPACE, OtaDownloadRules.ERR_VERIFY, "x"}) {
            dls.add(ended(e, 7));
        }
        List<OtaCheck.Kind> kinds = new ArrayList<>(Arrays.asList(OtaCheck.Kind.values()));
        kinds.add(null);
        for (OtaStatus h : helpers) {
            for (DownloadState d : dls) {
                for (OtaCheck.Kind k : kinds) {
                    out.add(show(k, h, d, false));
                    out.add(show(k, h, d, true));
                }
            }
        }
        return out;
    }

    // ---- the helper's checks with a percent bar (2026-12-18: nothing was shown for 1.5 min after Install)

    private static OtaProgress prog(String l) {
        return OtaProgress.parse(l);
    }

    @Test
    public void installPressedShowsCheckingWithoutButtons() {
        View staged = show(AVAILABLE, st("STAGED 3 1.2.0"), DownloadState.NONE, false);
        View v = OtaScreen.during(staged, st("STAGED 3 1.2.0"), true, false, null);
        assertEquals("status_last_check", v.statusKey);    // not the download check's words
        assertTrue(v.buttons.isEmpty());                  // Install can not be pressed twice
        assertFalse(v.warning);
        assertEquals(0, v.progress);                      // the bar from 0 until the helper writes its first line
        v = OtaScreen.during(staged, st("STAGED 3 1.2.0"), true, false, prog("apply 40 100"));
        assertEquals(40, v.progress);
        // a stage's line left over: not this apply's
        assertEquals(0, OtaScreen.during(staged, st("STAGED 3 1.2.0"), true, false, prog("stage 40 100")).progress);
    }

    @Test
    public void applyCheckOnEveryInstallLine() {
        // Install is offered on STAGED, REFUSED rearm/restart, INSTALL_INCOMPLETE: each gets the checking state
        for (String l : new String[] {"STAGED 3 1.2.0", "REFUSED 3 rearm", "REFUSED 3 restart", "INSTALL_INCOMPLETE 3 boot"}) {
            View before = show(AVAILABLE, st(l), DownloadState.NONE, false);
            assertTrue(l, before.buttons.contains(OtaScreen.BUTTON_INSTALL));
            View v = OtaScreen.during(before, st(l), true, false, prog("apply 10 100"));
            assertEquals(l, "status_last_check", v.statusKey);
            assertTrue(l, v.buttons.isEmpty());
            assertEquals(l, 10, v.progress);
        }
    }

    @Test
    public void applyingWinsOverTheRunningService() {
        View applying = show(AVAILABLE, st("APPLYING 3 1.2.0"), DownloadState.NONE, false);
        View v = OtaScreen.during(applying, st("APPLYING 3 1.2.0"), true, false, prog("apply 99 100"));
        assertEquals("status_restarting", v.statusKey);
        assertEquals(-1, v.progress);
    }

    @Test
    public void stagingShowsTheStageBar() {
        View staging = show(AVAILABLE, st("STAGING 3"), DownloadState.NONE, false);
        assertEquals("status_verifying", staging.statusKey);
        assertEquals(-1, staging.progress);
        View v = OtaScreen.during(staging, st("STAGING 3"), false, true, prog("stage 25 100"));
        assertEquals("status_verifying", v.statusKey);
        assertEquals(25, v.progress);
        assertEquals(0, OtaScreen.during(staging, st("STAGING 3"), false, true, prog("apply 25 100")).progress);
        // the stage service does not run (killed, or not started yet): no bar, the text alone
        assertEquals(-1, OtaScreen.during(staging, st("STAGING 3"), false, false, prog("stage 25 100")).progress);
    }

    @Test
    public void unpackingAfterTheDownloadHasItsOwnTextAndBar() {
        View full = show(AVAILABLE, OtaStatus.IDLE, new DownloadState(true, false, 100, false, null, 0), false);
        assertEquals("status_downloading", full.statusKey);
        assertEquals(full, OtaScreen.unpacking(full, -1));       // still downloading
        View v = OtaScreen.unpacking(full, 0);
        assertEquals("status_unpacking", v.statusKey);
        assertEquals(0, v.progress);
        assertEquals(full.buttons, v.buttons);                   // Pause works then too
        assertEquals(60, OtaScreen.unpacking(full, 60).progress);
        assertEquals(100, OtaScreen.unpacking(full, 100).progress);
        View net = show(AVAILABLE, OtaStatus.IDLE, new DownloadState(true, true, 40, false, null, 0), false);
        assertEquals(net, OtaScreen.unpacking(net, 10));
    }

    @Test
    public void workPercentCountsUnpackingThenChecking() throws Exception {
        OtaManifest m = OtaManifest.parse(OtaFixtures.JSON);
        long raw = m.system.size + m.boot.size;
        assertEquals(0, OtaDownloadRules.workPercent(0, m));
        long total = m.system.gzSize + 2 * raw + m.applySize;
        assertEquals(50, OtaDownloadRules.workPercent(total / 2 + 1, m));
        assertTrue(OtaDownloadRules.workPercent(total - 1, m) < 100);
        assertEquals(100, OtaDownloadRules.workPercent(total, m));
        assertEquals(100, OtaDownloadRules.workPercent(9 * raw, m));
    }

    @Test
    public void nothingRunningChangesNothing() {
        for (View o : everyView()) {
            assertEquals(o.toString(), o, OtaScreen.during(o, OtaStatus.IDLE, false, false, prog("apply 5 10")));
            assertEquals(-1, o.progress);
        }
        // a stage running under another screen state (e.g. a result shown): no bar on it
        View done = show(AVAILABLE, st("INSTALLED 3 1.2.0"), DownloadState.NONE, false);
        assertEquals(done, OtaScreen.during(done, st("INSTALLED 3 1.2.0"), false, true, prog("stage 5 10")));
    }
}
