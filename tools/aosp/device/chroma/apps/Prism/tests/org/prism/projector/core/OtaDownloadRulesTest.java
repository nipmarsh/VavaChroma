package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import org.prism.projector.core.OtaDownloadRules.Fault;
import org.prism.projector.core.OtaDownloadRules.Recheck;
import org.prism.projector.core.OtaDownloadRules.Reply;
import org.prism.projector.core.OtaDownloadRules.Step;
import org.prism.projector.core.OtaDownloadRules.UnpackAction;

public class OtaDownloadRulesTest {
    @Test
    public void runsOnlyWhenAllowed() {
        assertTrue(OtaDownloadRules.mayRun(true, false, true));
    }

    @Test
    public void pausedWhilePlaying() {
        assertFalse(OtaDownloadRules.mayRun(true, true, true));
    }

    @Test
    public void pausedInStandby() {
        assertFalse(OtaDownloadRules.mayRun(true, false, false));
        assertFalse(OtaDownloadRules.mayRun(true, true, false));
    }

    @Test
    public void pausedOnMobileOrNoNetwork() {
        assertFalse(OtaDownloadRules.mayRun(false, false, true));
        assertFalse(OtaDownloadRules.mayRun(false, true, false));
    }

    @Test
    public void stepOrderEndsReady() {
        Step[] want = {Step.DOWNLOAD_SYSTEM, Step.DOWNLOAD_BOOT, Step.DOWNLOAD_APPLY, Step.GUNZIP_SYSTEM,
            Step.GUNZIP_BOOT, Step.CHECK, Step.READY};
        Step s = Step.DOWNLOAD_SYSTEM;
        for (int i = 0; i < want.length; i++) {
            assertEquals(want[i], s);
            s = OtaDownloadRules.next(s);
        }
        assertEquals(Step.READY, s);
        assertEquals(Step.READY, OtaDownloadRules.next(Step.READY));
        assertEquals(want.length, Step.values().length);
    }

    private static final String OWN = "org.prism.projector", TV = "com.mediatek.wwtv.tvcenter";
    private static final String TV_TOP = TV + "/com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity";
    private static final Set<String> HOME = new HashSet<>(Arrays.asList(
            OWN + ".HomeActivity", OWN + ".BootHomeActivity", OWN + ".HomeAllAppsActivity"));

    private static boolean tv(String... tops) {
        return OtaDownloadRules.tvInUse(Arrays.asList(tops), OWN, HOME, TV);
    }

    @Test
    public void pausedWhileTvInputWatched() {
        // the TV app (HDMI picture) in front
        assertTrue(tv(TV_TOP, OWN + "/.HomeActivity"));
        // a Prism menu (overlay) over the picture, even several, and our own update screen
        assertTrue(tv(OWN + "/.ImageActivity", OWN + "/org.prism.projector.LightActivity", TV_TOP));
        assertTrue(tv(OWN + "/.AboutUpdateActivity", TV_TOP));
        // so the rule pauses: watching a TV input counts as a video playing
        assertFalse(OtaDownloadRules.mayRun(true, tv(TV_TOP), true));
    }

    @Test
    public void notTvWhenHomeOrOtherApp() {
        assertFalse(tv(OWN + "/.HomeActivity", TV_TOP));               // left the picture for Home
        assertFalse(tv(OWN + "/org.prism.projector.HomeAllAppsActivity", TV_TOP));
        assertFalse(tv(OWN + "/.AboutUpdateActivity", OWN + "/.HomeActivity", TV_TOP));
        assertFalse(tv("com.netflix.ninja/.MainActivity", TV_TOP));    // its playback is the audio check's
        assertFalse(tv());
        assertFalse(tv((String) null));
        // an unreadable task list counts as watched: the download waits rather than risk the picture
        assertTrue(OtaDownloadRules.tvInUse(null, OWN, HOME, TV));
        assertFalse(OtaDownloadRules.tvInUse(Collections.singletonList("com.mediatek.wwtv.tvcenterx/.A"),
                OWN, HOME, TV));
        assertTrue(OtaDownloadRules.mayRun(true, tv(OWN + "/.HomeActivity", TV_TOP), true));
    }

    @Test
    public void missingAssetRechecksManifest() {
        // a newer release became "latest": the old version-named asset answers 404/410, from 0 or resuming
        assertEquals(Reply.RECHECK, OtaDownloadRules.onResponse(404, 0, false));
        assertEquals(Reply.RECHECK, OtaDownloadRules.onResponse(410, 0, false));
        assertEquals(Reply.RECHECK, OtaDownloadRules.onResponse(404, 5_000_000, false));
        // changed asset while resuming
        assertEquals(Reply.RECHECK, OtaDownloadRules.onResponse(206, 5_000_000, true));
        assertEquals(Reply.RECHECK, OtaDownloadRules.onResponse(200, 5_000_000, false));
        // normal answers
        assertEquals(Reply.WRITE, OtaDownloadRules.onResponse(200, 0, false));
        assertEquals(Reply.WRITE, OtaDownloadRules.onResponse(206, 5_000_000, false));
        assertEquals(Reply.RESTART, OtaDownloadRules.onResponse(416, 5_000_000, false));
        assertEquals(Reply.RETRY, OtaDownloadRules.onResponse(503, 0, false));
        assertEquals(Reply.RETRY, OtaDownloadRules.onResponse(206, 0, false));
    }

    @Test
    public void lastFailureRechecksManifest() {
        for (int i = 0; i < OtaDownloadRules.MAX_RETRIES; i++) {
            assertEquals(Reply.RETRY, OtaDownloadRules.afterFailures(i));
        }
        assertEquals(Reply.RECHECK, OtaDownloadRules.afterFailures(OtaDownloadRules.MAX_RETRIES));
    }

    @Test
    public void recheckOutcomes() {
        // another release: start on it, never retry the old name
        assertEquals(Recheck.NEW_RELEASE, OtaDownloadRules.afterRecheck(OtaCheck.Kind.AVAILABLE, false, true));
        assertEquals(Recheck.NEW_RELEASE, OtaDownloadRules.afterRecheck(OtaCheck.Kind.AVAILABLE, false, false));
        // same manifest: a changed asset starts again; a missing asset / last failure ends
        assertEquals(Recheck.GO_ON, OtaDownloadRules.afterRecheck(OtaCheck.Kind.AVAILABLE, true, false));
        assertEquals(Recheck.FAILED, OtaDownloadRules.afterRecheck(OtaCheck.Kind.AVAILABLE, true, true));
        // the release was pulled or is not newer any more
        assertEquals(Recheck.GONE, OtaDownloadRules.afterRecheck(OtaCheck.Kind.UP_TO_DATE, false, true));
        // NONE (no ota.json in the channel, maybe while it is replaced): the parts are kept, the job ends failed
        for (OtaCheck.Kind k : new OtaCheck.Kind[] {OtaCheck.Kind.FAILED, OtaCheck.Kind.RATE_LIMITED,
            OtaCheck.Kind.UNCHANGED, OtaCheck.Kind.NONE}) {
            assertEquals(Recheck.FAILED, OtaDownloadRules.afterRecheck(k, false, true));
        }
    }

    @Test
    public void writeErrorKeepsGzAndCountsSpace() {
        assertEquals(UnpackAction.KEEP_GZ_CHECK_SPACE, OtaDownloadRules.onUnpackFault(Fault.WRITE));
        assertEquals(UnpackAction.KEEP_GZ, OtaDownloadRules.onUnpackFault(Fault.READ));
        assertEquals(UnpackAction.DELETE_GZ, OtaDownloadRules.onUnpackFault(Fault.CORRUPT_INPUT));
        assertEquals("error_no_space", OtaDownloadRules.afterWriteError(1));
        assertEquals("download_failed", OtaDownloadRules.afterWriteError(0));
    }

    @Test
    public void endCodesAreFixed() {
        assertEquals("error_no_space", OtaDownloadRules.ERR_NO_SPACE);
        assertEquals("error_verify_failed", OtaDownloadRules.ERR_VERIFY);
        assertEquals("download_failed", OtaDownloadRules.ERR_FAILED);
        assertEquals("manifest_changed", OtaDownloadRules.ERR_CHANGED);
        assertEquals("stopped", OtaDownloadRules.ERR_STOPPED);
    }

    @Test
    public void rateLimitIsNeverRetried() {
        for (int code : new int[] {403, 429}) {
            for (long from : new long[] {0, 5_000_000}) {
                for (boolean changed : new boolean[] {false, true}) {
                    assertEquals(Reply.RATE_LIMITED, OtaDownloadRules.onResponse(code, from, changed));
                }
            }
        }
    }

    /** A fake request counting what is sent. */
    private static final class Fake implements OtaDownloadRules.Request {
        final int code;
        final String etag;
        int sent;

        Fake(int code, String etag) {
            this.code = code;
            this.etag = etag;
        }

        @Override public int send() {
            sent++;
            return code;
        }

        @Override public String etag() {
            return etag;
        }
    }

    @Test
    public void insideRateLimitDaySendsNothing() throws Exception {
        long day = OtaSchedule.DAY, limited = 1_000_000_000_000L;
        // a run inside the day: every asset request is held, zero requests sent
        Fake f = new Fake(200, null);
        for (long now : new long[] {limited, limited + 1, limited + day - 1}) {
            assertEquals(Reply.RATE_LIMITED, OtaDownloadRules.request(now, limited, 0, null, f));
            assertEquals(Reply.RATE_LIMITED, OtaDownloadRules.request(now, limited, 5_000_000, "\"e\"", f));
        }
        assertEquals(0, f.sent);
        // a full day later, or never limited: sent once each, answer read
        assertEquals(Reply.WRITE, OtaDownloadRules.request(limited + day, limited, 0, null, f));
        assertEquals(Reply.WRITE, OtaDownloadRules.request(limited, 0, 0, null, f));
        assertEquals(2, f.sent);
        // a 403/429 answer itself: RATE_LIMITED (the caller records the day and stops)
        Fake g = new Fake(429, null);
        assertEquals(Reply.RATE_LIMITED, OtaDownloadRules.request(limited, 0, 0, null, g));
        assertEquals(1, g.sent);
        // the ETag of the answer is compared with the saved one when resuming
        Fake h = new Fake(206, "\"new\"");
        assertEquals(Reply.RECHECK, OtaDownloadRules.request(limited, 0, 5_000_000, "\"old\"", h));
        assertEquals(Reply.WRITE, OtaDownloadRules.request(limited, 0, 5_000_000, "\"new\"", h));
    }
}
