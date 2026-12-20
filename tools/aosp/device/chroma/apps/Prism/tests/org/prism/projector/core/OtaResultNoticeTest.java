package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The one-time notice after the restart of an install: from the helper's status once {@code chroma-ota booted} ran. */
public class OtaResultNoticeTest {
    private static OtaStatus st(String line) {
        return OtaStatus.parse(line);
    }

    @Test
    public void installedShowsTheNewVersion() {
        OtaResultNotice.Notice n = OtaResultNotice.of(st("INSTALLED 5 1.2.0"), "1.2.0");
        assertEquals("status_installed", n.key);
        assertArrayEquals(new Object[] {"1.2.0"}, n.args);
    }

    @Test
    public void installedWithoutVersionUsesTheRunningOne() {
        assertArrayEquals(new Object[] {"1.2.0"}, OtaResultNotice.of(st("INSTALLED 5"), "1.2.0").args);
    }

    @Test
    public void rolledBackOrFailedShowsTheKeptVersion() {
        for (String l : new String[] {"ROLLED_BACK 5", "INSTALL_FAILED 5"}) {
            OtaResultNotice.Notice n = OtaResultNotice.of(st(l), "1.0.0");
            assertEquals(l, "notice_update_kept", n.key);
            assertArrayEquals(new Object[] {"1.0.0"}, n.args);
        }
    }

    @Test
    public void nothingElseIsANotice() {
        for (String l : new String[] {"IDLE", "STAGED 5 1.2.0", "STAGING 5", "APPLYING 5 1.2.0", "REFUSED 5 rearm",
                "VERIFY_FAILED 5", "NO_SPACE 5 100", "NOT_NEWER 5", "INSTALL_INCOMPLETE 5 system",
                "ROLLBACK_INCOMPLETE 5 boot", "garbage"}) {
            assertNull(l, OtaResultNotice.of(st(l), "1.0.0"));
        }
        assertNull(OtaResultNotice.of(null, "1.0.0"));
    }

    @Test
    public void onceForEachWrittenLine() {
        OtaStatus s = st("ROLLED_BACK 5");
        String k = OtaResultNotice.shownKey(s, 1000);
        assertTrue(OtaResultNotice.due(s, 1000, null));
        assertFalse(OtaResultNotice.due(s, 1000, k));            // the next start: not again
        assertTrue(OtaResultNotice.due(s, 2000, k));             // the same line written again (a second try)
        assertFalse(OtaResultNotice.due(st("IDLE"), 3000, null));
    }

    @Test
    public void waitsWhileTheBootStepHasNotRun() {
        // chroma-ota booted runs at boot_completed, beside Prism's boot receiver: APPLYING is still the line before it
        assertTrue(OtaResultNotice.waitForHelper(st("APPLYING 5 1.2.0")));
        assertFalse(OtaResultNotice.waitForHelper(st("ROLLED_BACK 5")));
        assertFalse(OtaResultNotice.waitForHelper(st("IDLE")));
    }
}
