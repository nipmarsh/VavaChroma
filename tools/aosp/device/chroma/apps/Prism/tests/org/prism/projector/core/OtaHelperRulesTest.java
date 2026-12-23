package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class OtaHelperRulesTest {
    private static final long MIN = 60_000L;

    private static OtaStatus st(String line) {
        return OtaStatus.parse(line);
    }

    @Test
    public void rearmOffersInstallAgainWithCheckNow() {
        for (String w : new String[] {"rearm", "armed", "rearm more words"}) {
            OtaStatus s = st("REFUSED 5 " + w);
            assertTrue(w, OtaHelperRules.installAgain(s));
            OtaScreen.View v = OtaScreen.show(null, null, 0, s, OtaScreen.DownloadState.NONE, false);
            assertEquals(w, "status_ready", v.statusKey);
            assertTrue(v.warning);
            assertEquals(Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK), v.buttons);
            assertEquals(OtaScreen.Action.INSTALL, OtaScreen.action(OtaScreen.BUTTON_INSTALL, s));
            assertEquals(OtaScreen.Action.CHECK, OtaScreen.action(OtaScreen.BUTTON_CHECK, s));
        }
        for (String line : new String[] {"REFUSED 5 interrupted", "REFUSED 5 fragmented",
                "REFUSED 5", "REFUSED 5 rearmed", "VERIFY_FAILED 5 rearm", "INSTALL_FAILED 5 rearm"}) {
            OtaStatus s = st(line);
            assertFalse(line, OtaHelperRules.installAgain(s));
            OtaScreen.View v = OtaScreen.show(null, null, 0, s, OtaScreen.DownloadState.NONE, false);
            assertEquals(line, Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
        }
    }

    @Test
    public void rearmWithSerialZeroOffersNoInstall() {
        // serial 0 = nothing staged (the helper writes 0): the plain refusal, no Install now
        for (String line : new String[] {"REFUSED 0 armed", "REFUSED 0 rearm", "REFUSED 0 rearm more words"}) {
            OtaStatus s = st(line);
            assertEquals(line, OtaStatus.State.REFUSED, s.state);
            assertFalse(line, OtaHelperRules.installAgain(s));
            OtaScreen.View v = OtaScreen.show(null, null, 0, s, OtaScreen.DownloadState.NONE, false);
            assertEquals(line, "error_install_failed", v.statusKey);
            assertEquals(line, Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
            assertFalse(line, OtaHelperRules.installRefusedAgain(s, 2000, s.line(), 1000));
        }
        OtaStatus s = st("REFUSED 5 armed");
        assertTrue(OtaHelperRules.installAgain(s));
        assertEquals(Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK),
                OtaScreen.show(null, null, 0, s, OtaScreen.DownloadState.NONE, false).buttons);
        assertTrue(OtaHelperRules.installAgain(st("REFUSED 1 rearm")));
        assertTrue(OtaHelperRules.installAgain(st("REFUSED 999999999 armed")));
    }

    @Test
    public void installRefusedAgainShowsFailed() {
        OtaStatus s = st("REFUSED 5 rearm");
        String line = s.line();
        // pressed, the helper wrote the very same line again (newer mtime): failed
        assertTrue(OtaHelperRules.installRefusedAgain(s, 2000, line, 1000));
        OtaScreen.View v = OtaScreen.show(null, null, 0, 0, s, OtaScreen.DownloadState.NONE, false, true);
        assertEquals("error_install_failed", v.statusKey);
        assertFalse(v.warning);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
        // not rewritten yet, never pressed, another line, or not a rearm line: no
        assertFalse(OtaHelperRules.installRefusedAgain(s, 1000, line, 1000));
        assertFalse(OtaHelperRules.installRefusedAgain(s, 2000, null, 0));
        assertFalse(OtaHelperRules.installRefusedAgain(s, 2000, "REFUSED 4 rearm", 1000));
        assertFalse(OtaHelperRules.installRefusedAgain(st("STAGED 5 1.2.0"), 2000, "STAGED 5 1.2.0", 1000));
        assertFalse(OtaHelperRules.installRefusedAgain(null, 2000, line, 1000));
    }

    @Test
    public void readyIsHiddenWhileAnInstallIsPendingButStillRingsStage() {
        OtaStatus installed = st("INSTALLED 5 1.2.0"), pending = st("REFUSED 0 pending");
        assertFalse(OtaHelperRules.readyShown(installed));
        assertFalse(OtaHelperRules.readyShown(pending));
        assertTrue(OtaHelperRules.readyShown(OtaStatus.IDLE));
        assertTrue(OtaHelperRules.readyShown(null));
        assertTrue(OtaHelperRules.readyShown(st("REFUSED 5 fragmented")));
        // READY + INSTALLED (shown, or seen = IDLE on screen): stage is rung all the same
        assertTrue(OtaHelperRules.ringStageForReady(true, installed, installed));
        assertTrue(OtaHelperRules.ringStageForReady(true, installed, OtaStatus.IDLE));
        assertTrue(OtaHelperRules.ringStageForReady(true, pending, pending));
        // plain READY with an IDLE helper: rung, as before
        assertTrue(OtaHelperRules.ringStageForReady(true, OtaStatus.IDLE, OtaStatus.IDLE));
        // no READY, or a helper that is busy / shows another result: not rung
        assertFalse(OtaHelperRules.ringStageForReady(false, installed, OtaStatus.IDLE));
        assertFalse(OtaHelperRules.ringStageForReady(true, st("STAGING 5"), st("STAGING 5")));
        assertFalse(OtaHelperRules.ringStageForReady(true, st("STAGED 5 1.2.0"), st("STAGED 5 1.2.0")));
        assertFalse(OtaHelperRules.ringStageForReady(true, st("NO_SPACE 5 9"), st("NO_SPACE 5 9")));
        // the screen: INSTALLED stays the result even with READY on disk (not "verifying")
        OtaScreen.View v = OtaScreen.show(OtaCheck.Kind.AVAILABLE, "1.3.0", 5, 9, installed,
                new OtaScreen.DownloadState(false, false, 100, OtaHelperRules.readyShown(installed), null, 0), false);
        assertEquals("status_installed", v.statusKey);
        OtaScreen.View seen = OtaScreen.show(OtaCheck.Kind.UP_TO_DATE, null, 0, 0, OtaStatus.IDLE,
                new OtaScreen.DownloadState(false, false, 100, OtaHelperRules.readyShown(installed), null, 0), false);
        assertEquals("status_up_to_date", seen.statusKey);
    }

    @Test
    public void finishedDownloadWaitingForARestartSaysSo() {
        // 2.0.1 installed, started once; the next release is downloaded: READY waits for the second good start
        for (OtaStatus raw : new OtaStatus[] {st("INSTALLED 4 2.0.1"), st("REFUSED 0 pending")}) {
            assertTrue(OtaHelperRules.readyNeedsRestart(true, raw));
            assertFalse(OtaHelperRules.readyNeedsRestart(false, raw));
            OtaScreen.DownloadState d = new OtaScreen.DownloadState(false, false, 100, false, null, 0, true);
            for (OtaStatus shown : new OtaStatus[] {raw, OtaStatus.IDLE}) {    // IDLE: the user moved on from it
                OtaScreen.View v = OtaScreen.show(OtaCheck.Kind.AVAILABLE, "2.0.0", 5, 9, shown, d, false);
                assertEquals("error_restart_first", v.statusKey);
                assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
                assertEquals("status_checking",
                        OtaScreen.show(OtaCheck.Kind.AVAILABLE, "2.0.0", 5, 9, shown, d, true).statusKey);
            }
        }
        assertFalse(OtaHelperRules.readyNeedsRestart(true, OtaStatus.IDLE));
        assertFalse(OtaHelperRules.readyNeedsRestart(true, st("STAGED 5 2.0.0")));
        assertFalse(OtaHelperRules.readyNeedsRestart(true, null));
    }

    @Test
    public void finishedDownloadIsStagedWithoutTheScreen() {
        assertTrue(OtaHelperRules.stageInBackground(true, OtaStatus.IDLE, true));       // the download just ended
        assertTrue(OtaHelperRules.stageInBackground(true, OtaStatus.IDLE, false));      // after the second start
        assertTrue(OtaHelperRules.stageInBackground(true, st("INSTALLED 4 2.0.1"), false));  // the helper keeps READY
        assertTrue(OtaHelperRules.stageInBackground(true, st("VERIFY_FAILED 4"), true));     // an older release's result
        assertFalse(OtaHelperRules.stageInBackground(true, st("VERIFY_FAILED 5"), false));   // never retried at each start
        assertFalse(OtaHelperRules.stageInBackground(true, st("STAGING 5"), true));
        assertFalse(OtaHelperRules.stageInBackground(true, st("STAGED 5 2.0.0"), false));
        assertFalse(OtaHelperRules.stageInBackground(false, OtaStatus.IDLE, true));
    }

    @Test
    public void interruptedStagesAgainOncePerOpening() {
        OtaStatus s = st("REFUSED 5 interrupted");
        assertTrue(OtaHelperRules.stageAgain(s, 0, false, false));
        assertTrue(OtaHelperRules.stageAgain(s, -1, true, false));
        assertFalse(OtaHelperRules.stageAgain(s, 0, false, true));
        assertFalse(OtaHelperRules.stageAgain(st("REFUSED 5 rearm"), 99 * MIN, false, false));
        assertFalse(OtaHelperRules.stageAgain(st("VERIFY_FAILED 5"), 99 * MIN, false, false));
        assertFalse(OtaHelperRules.stageAgain(OtaStatus.IDLE, 99 * MIN, false, false));
        assertFalse(OtaHelperRules.stageAgain(null, 99 * MIN, false, false));
    }

    @Test
    public void staleStagingStagesAgainOnlyWhenTheServiceIsGone() {
        OtaStatus s = st("STAGING 5");
        assertFalse(OtaHelperRules.stageAgain(s, 15 * MIN, false, false));          // not older than 15 minutes
        assertTrue(OtaHelperRules.stageAgain(s, 15 * MIN + 1, false, false));
        assertFalse(OtaHelperRules.stageAgain(s, 60 * MIN, true, false));            // still working
        assertFalse(OtaHelperRules.stageAgain(s, 60 * MIN, false, true));            // once per opening
        assertFalse(OtaHelperRules.stageAgain(s, -5, false, false));                 // mtime unknown / in the future
        assertFalse(OtaHelperRules.stageAgain(st("STAGED 5 1.2.0"), 60 * MIN, false, false));
    }

    @Test
    public void clearBeforeANewDownloadAfterRefusedOrVerifyFailed() {
        for (String line : new String[] {"REFUSED 5 fragmented", "REFUSED 0 pending", "VERIFY_FAILED 0",
                "VERIFY_FAILED 999999999", "REFUSED 5 rearm"}) {
            assertTrue(line, OtaHelperRules.clearBeforeDownload(st(line), null));
            assertTrue(line, OtaHelperRules.clearBeforeDownload(st(line), "IDLE 0"));
            // never twice for the same line: the .part files survive retries
            assertFalse(line, OtaHelperRules.clearBeforeDownload(st(line), st(line).line()));
        }
        for (String line : new String[] {"IDLE", "STAGED 5 1.2.0", "NO_SPACE 5 9", "INSTALLED 5 1.2.0",
                "ROLLED_BACK 5", "INSTALL_FAILED 5", "NOT_NEWER 5", "STAGING 5"}) {
            assertFalse(line, OtaHelperRules.clearBeforeDownload(st(line), null));
        }
        assertFalse(OtaHelperRules.clearBeforeDownload(null, null));
    }

    @Test
    public void propertyRules() {
        assertTrue(OtaHelperRules.stageFree("idle", true));
        assertTrue(OtaHelperRules.stageFree("", false));
        assertTrue(OtaHelperRules.stageFree("stage", false));        // left by a foreign app, nothing runs
        assertFalse(OtaHelperRules.stageFree("stage", true));
        assertFalse(OtaHelperRules.clearDone("clear", false));       // not taken yet
        assertFalse(OtaHelperRules.clearDone("idle", true));         // still running
        assertTrue(OtaHelperRules.clearDone("idle", false));
        assertTrue(OtaHelperRules.clearDone("", false));
        assertEquals("init.svc.chroma-ota-stage", OtaHelperRules.serviceProperty(OtaHelperRules.STAGE_SERVICE));
        assertEquals("init.svc.chroma-ota-clear", OtaHelperRules.serviceProperty(OtaHelperRules.CLEAR_SERVICE));
    }

    @Test
    public void stagedIsClearedWhenACheckFindsAnotherRelease() {
        // final review I5 / M5: Check now on "Ready to install" found a release other than the staged one, or none newer
        OtaStatus staged = st("STAGED 5 1.5.0");
        assertTrue(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.AVAILABLE, 6));
        assertTrue(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.AVAILABLE, 4));   // 5 withdrawn, 4 is latest
        assertTrue(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.UP_TO_DATE, 3));  // 5 withdrawn, nothing newer
        assertTrue(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.UP_TO_DATE, 0));
        // the staged release is still the latest: kept
        assertFalse(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.AVAILABLE, 5));
        // no verdict (failed, rate limited, none): kept
        assertFalse(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.FAILED, 6));
        assertFalse(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.RATE_LIMITED, 6));
        assertFalse(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.UNCHANGED, 6));
        // no update file in the channel (404, maybe while it is replaced): the verified staged copy stays installable
        assertFalse(OtaHelperRules.clearStaged(staged, OtaCheck.Kind.NONE, 0));
        assertFalse(OtaHelperRules.clearStaged(staged, null, 6));
        // not STAGED: other rules (clearBeforeDownload) apply
        for (String l : new String[] {"STAGING 5", "APPLYING 5 1.5.0", "INSTALLED 5 1.5.0", "REFUSED 5 rearm", "IDLE"}) {
            assertFalse(l, OtaHelperRules.clearStaged(st(l), OtaCheck.Kind.AVAILABLE, 6));
        }
        assertFalse(OtaHelperRules.clearStaged(null, OtaCheck.Kind.AVAILABLE, 6));
    }

    @Test
    public void fallbackFileRefusesOnlyWithAReason() {
        // final review I4: /data/chroma/ota/fallback, written by the helper at boot: "ok" or a reason word
        assertFalse(OtaHelperRules.fallbackRefuses(null));            // no file: unknown, as before
        assertFalse(OtaHelperRules.fallbackRefuses(""));              // empty: unknown
        assertFalse(OtaHelperRules.fallbackRefuses("\n"));
        assertFalse(OtaHelperRules.fallbackRefuses("ok"));
        assertFalse(OtaHelperRules.fallbackRefuses("ok\n"));
        assertFalse(OtaHelperRules.fallbackRefuses("ok\r\n"));
        assertTrue(OtaHelperRules.fallbackRefuses("bootcmd\n"));
        assertTrue(OtaHelperRules.fallbackRefuses("fail"));
        assertTrue(OtaHelperRules.fallbackRefuses("OK"));             // only the exact word counts
        assertTrue(OtaHelperRules.fallbackRefuses("ok more"));
        assertTrue(OtaHelperRules.fallbackRefuses("okay"));
    }

    private static final OtaScreen.DownloadState NONE = OtaScreen.DownloadState.NONE;

    @Test
    public void installIncompleteShowsFailedWithInstallAndCheck() {
        // helper fix wave I2: "Install failed" + Install now (re-arm) + Check now; Install's warning goes with it
        for (String m : new String[] {"start", "boot", "system", "none"}) {
            OtaStatus s = st("INSTALL_INCOMPLETE 7 " + m);
            assertTrue(m, OtaHelperRules.installAgain(s));
            OtaScreen.View v = OtaScreen.show(OtaCheck.Kind.AVAILABLE, "1.3.0", 9, 5, s, NONE, false, false);
            assertEquals(m, "error_install_failed", v.statusKey);
            assertTrue(m, v.warning);
            assertEquals(m, Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK), v.buttons);
            assertEquals(OtaScreen.Action.INSTALL, OtaScreen.action(OtaScreen.BUTTON_INSTALL, s));
            // no Download ever (arming kept), even with a newer release found or a download's end on record
            for (OtaScreen.DownloadState d : new OtaScreen.DownloadState[] {NONE,
                    new OtaScreen.DownloadState(false, false, 0, false, OtaDownloadRules.ERR_FAILED, 0)}) {
                assertFalse(OtaScreen.show(OtaCheck.Kind.AVAILABLE, "1.3.0", 9, 5, s, d, true, false).buttons
                        .contains(OtaScreen.BUTTON_DOWNLOAD));
            }
        }
        // serial 0: nothing to install, Check now only
        OtaStatus zero = st("INSTALL_INCOMPLETE 0 none");
        assertFalse(OtaHelperRules.installAgain(zero));
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK),
                OtaScreen.show(null, null, 0, zero, NONE, false).buttons);
        // no loop: Install pressed, the same line written again (new serial runs: nothing changes): Check now only
        OtaStatus s = st("INSTALL_INCOMPLETE 7 system");
        assertTrue(OtaHelperRules.installRefusedAgain(s, 2000, s.line(), 1000));
        OtaScreen.View again = OtaScreen.show(null, null, 0, 0, s, NONE, false, true);
        assertEquals("error_install_failed", again.statusKey);
        assertFalse(again.warning);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), again.buttons);
        // an INSTALL_INCOMPLETE is no refusal to clear before a download, and no STAGED to drop
        assertFalse(OtaHelperRules.clearBeforeDownload(s, null));
        assertFalse(OtaHelperRules.clearStaged(s, OtaCheck.Kind.AVAILABLE, 9));
        // stage is quiet under it: READY not shown (as under INSTALLED)
        assertFalse(OtaHelperRules.readyShown(s));
    }

    @Test
    public void refusedRestartShowsFailedWithInstallAgain() {
        // helper fix wave I4: chroma_fail set at apply; staged/ kept, apply accepted again (after a restart)
        OtaStatus s = st("REFUSED 7 restart");
        assertTrue(OtaHelperRules.installAgain(s));
        OtaScreen.View v = OtaScreen.show(null, null, 0, s, NONE, false);
        assertEquals("error_restart_first", v.statusKey);         // user-approved text 2026-12-17
        assertTrue(OtaScreen.STATUS_KEYS.contains("error_restart_first"));
        assertTrue(v.warning);
        assertEquals(Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK), v.buttons);
        // pressed without a restart: the same line again: Check now only
        OtaScreen.View again = OtaScreen.show(null, null, 0, 0, s, NONE, false, true);
        assertEquals("error_install_failed", again.statusKey);
        assertFalse(again.warning);
        assertEquals(Collections.singletonList(OtaScreen.BUTTON_CHECK), again.buttons);
        assertFalse(OtaHelperRules.installAgain(st("REFUSED 0 restart")));
        assertEquals("error_install_failed", OtaScreen.show(null, null, 0, st("REFUSED 0 restart"), NONE, false).statusKey);
        // the other new refusals: plain "Install failed" + Check now
        for (String w : new String[] {"boot_size", "fallback"}) {
            OtaStatus r = st("REFUSED 7 " + w);
            assertFalse(w, OtaHelperRules.installAgain(r));
            OtaScreen.View f = OtaScreen.show(null, null, 0, r, NONE, false);
            assertEquals(w, "error_install_failed", f.statusKey);
            assertEquals(w, Collections.singletonList(OtaScreen.BUTTON_CHECK), f.buttons);
        }
    }

    @Test
    public void fallbackFlagWordsOfTheHelper() {
        assertFalse(OtaHelperRules.fallbackRefuses("ok\n"));
        for (String w : new String[] {"check", "bootcmd", "bootok", "boot_size", "rollback_script", "env"}) {
            assertTrue(w, OtaHelperRules.fallbackRefuses(w + "\n"));
        }
    }

    @Test
    public void rollbackIncompleteShowsFailedAndCheckOnly() {
        // helper review I-2: the fallback's rollback stopped part way; Install and stage change nothing
        for (String m : new String[] {"start", "boot", "system"}) {
            OtaStatus s = st("ROLLBACK_INCOMPLETE 7 " + m);
            assertFalse(m, s.isResult());
            assertFalse(m, OtaHelperRules.installAgain(s));
            assertFalse(m, OtaHelperRules.readyShown(s));
            assertFalse(m, OtaHelperRules.clearBeforeDownload(s, null));
            for (OtaCheck.Kind k : new OtaCheck.Kind[] {null, OtaCheck.Kind.AVAILABLE, OtaCheck.Kind.UP_TO_DATE}) {
                for (boolean checking : new boolean[] {false, true}) {
                    OtaScreen.View v = OtaScreen.show(k, "1.3.0", 9, 5, s, NONE, checking, false);
                    assertEquals(m, "error_install_failed", v.statusKey);
                    assertFalse(m, v.warning);
                    assertEquals(m, Collections.singletonList(OtaScreen.BUTTON_CHECK), v.buttons);
                }
            }
        }
    }

    @Test
    public void keptDownloadIsRestagedOnceTheFallbackReadsOk() {
        // helper m2: a stage-time REFUSED fallback / boot_size keeps the files in incoming/; stage again once ok
        for (String w : new String[] {"fallback", "boot_size"}) {
            OtaStatus s = st("REFUSED 7 " + w);
            assertTrue(w, OtaHelperRules.restageKept(s, "ok\n"));
            assertTrue(w, OtaHelperRules.restageKept(s, "ok"));
            assertFalse(w, OtaHelperRules.restageKept(s, null));          // no flag: unknown, no ring
            assertFalse(w, OtaHelperRules.restageKept(s, ""));
            assertFalse(w, OtaHelperRules.restageKept(s, "bootcmd\n"));
            assertFalse(w, OtaHelperRules.restageKept(s, "boot_size\n"));
        }
        for (String l : new String[] {"REFUSED 7 rearm", "REFUSED 7 restart", "REFUSED 7 pending", "REFUSED 7",
                "VERIFY_FAILED 7", "STAGED 7 1.2.0", "IDLE", "INSTALL_INCOMPLETE 7 boot"}) {
            assertFalse(l, OtaHelperRules.restageKept(st(l), "ok\n"));
        }
        assertFalse(OtaHelperRules.restageKept(null, "ok\n"));
        assertTrue(OtaHelperRules.fallbackOk("ok\r\n"));
        assertFalse(OtaHelperRules.fallbackOk(null));
        assertFalse(OtaHelperRules.fallbackOk("okay"));
        // one ring per status line (per screen opening): the helper's same refusal, rewritten, never rings again
        assertEquals("REFUSED 7 fallback", OtaHelperRules.restageKey(st("REFUSED 7 fallback")));
    }

    @Test
    public void stagedAfterRestartForgetsTheInstallPress() {
        // helper I-3: REFUSED restart becomes STAGED at the next boot: a new line, the stored press does not hide Install
        OtaStatus staged = st("STAGED 7 1.2.0");
        assertFalse(OtaHelperRules.installRefusedAgain(staged, 5000, "REFUSED 7 restart", 1000));
        assertFalse(OtaHelperRules.installRefusedAgain(staged, 5000, staged.line(), 1000));
        for (boolean again : new boolean[] {false, true}) {
            OtaScreen.View v = OtaScreen.show(OtaCheck.Kind.AVAILABLE, "1.2.0", 7, 5, staged, NONE, false, again);
            assertEquals("status_ready", v.statusKey);
            assertEquals(Arrays.asList(OtaScreen.BUTTON_INSTALL, OtaScreen.BUTTON_CHECK), v.buttons);
        }
    }

    @Test
    public void installedStillHoldsTheRollbackCopy() {
        // helper I3: INSTALLED lasts until the second good start, rollback/ (old system) still on disk; the helper frees
        // it before it stages a new release, so a download then counts it as already there (no double count)
        assertEquals(OtaSpace.SYSTEM + OtaSpace.BOOT_MAX, OtaSpace.rollbackOnDisk(st("INSTALLED 7 1.2.0")));
        for (String l : new String[] {"IDLE", "STAGED 7 1.2.0", "REFUSED 7 rearm", "ROLLED_BACK 7",
                "INSTALL_FAILED 7", "INSTALL_INCOMPLETE 7 boot", "ROLLBACK_INCOMPLETE 7 boot"}) {
            assertEquals(l, 0, OtaSpace.rollbackOnDisk(st(l)));
        }
        assertEquals(0, OtaSpace.rollbackOnDisk(null));
        // a newer release found while INSTALLED: the result gives way (Download offered), as before I3
        OtaScreen.View v = OtaScreen.show(OtaCheck.Kind.AVAILABLE, "1.3.0", 9, 5, st("INSTALLED 7 1.2.0"), NONE, false);
        assertEquals("status_available", v.statusKey);
    }
}
