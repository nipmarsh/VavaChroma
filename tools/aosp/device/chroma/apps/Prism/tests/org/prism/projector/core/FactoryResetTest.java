package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class FactoryResetTest {
    @Test
    public void releaseBuildsOnlyEverAskForTheRealErase() {
        assertEquals("erase", FactoryReset.word(false, true, true));
        assertEquals("erase", FactoryReset.word(false, false, false));
        assertEquals("erase-dry", FactoryReset.word(true, true, true));
        assertEquals("erase-bare", FactoryReset.word(true, false, true));
        assertEquals("erase", FactoryReset.word(true, false, false));
    }

    @Test
    public void requestContentIsExactlyTheWord() {
        for (String w : new String[] {"erase", "erase-dry", "erase-bare"})
            assertArrayEquals(w, (w + "\n").getBytes(StandardCharsets.US_ASCII), FactoryReset.content(w));
        for (String w : new String[] {null, "", "Erase", "erase\n", "stage", "erase-now", "erase "})
            assertNull(String.valueOf(w), FactoryReset.content(w));
    }

    @Test
    public void anUpdateInProgressShowsTheRefusalCard() {
        for (String line : new String[] {"STAGING 5", "APPLYING 5 1.2.0", "INSTALLED 5 1.2.0",
                "INSTALL_INCOMPLETE 5 boot", "ROLLBACK_INCOMPLETE 5 system"}) {
            assertEquals(line, FactoryReset.Card.REFUSED_UPDATE,
                    FactoryReset.before(OtaStatus.parse(line), false, false, false));
        }
        OtaStatus idle = OtaStatus.parse("IDLE");
        assertEquals(FactoryReset.Card.REFUSED_UPDATE, FactoryReset.before(idle, true, false, false));
        assertEquals(FactoryReset.Card.REFUSED_UPDATE, FactoryReset.before(idle, false, true, false));
        assertEquals(FactoryReset.Card.REFUSED_UPDATE, FactoryReset.before(idle, false, false, true));
    }

    @Test
    public void idleOrFinishedOrDownloadedDoesNotBlock() {
        for (String line : new String[] {null, "", "IDLE", "STAGED 5 1.2.0", "ROLLED_BACK 5", "INSTALL_FAILED 5",
                "REFUSED 5 pending", "VERIFY_FAILED 5", "NOT_NEWER 5", "NO_SPACE 5 1000", "SOMETHING_NEW 5"}) {
            assertEquals(String.valueOf(line), FactoryReset.Card.CONFIRM,
                    FactoryReset.before(OtaStatus.parse(line), false, false, false));
        }
        assertEquals(FactoryReset.Card.CONFIRM, FactoryReset.before(null, false, false, false));
    }

    @Test
    public void parsesTheHelpersLines() {
        FactoryReset.Line l = FactoryReset.parse("ERASE_FAILED 1766000000 template-hash\n");
        assertNotNull(l);
        assertEquals("ERASE_FAILED", l.word);
        assertEquals(1766000000L, l.time);
        assertEquals("template-hash", l.reason);
        assertEquals("ERASE_FAILED 1766000000 template-hash", l.line());
        l = FactoryReset.parse("ERASE_ARMED 1766000000");
        assertEquals("", l.reason);
        for (String bad : new String[] {null, "", "ERASE_ARMED", "ERASE_ARMED x", "IDLE 5", "erase_armed 1",
                "ERASE_ARMED -1", "ERASE_ARMED 1234567890123", repeat('A', 200)}) {
            assertNull(String.valueOf(bad), FactoryReset.parse(bad));
        }
    }

    @Test
    public void progressCardOutcomes() {
        long t = 1766000000L;
        assertEquals(FactoryReset.Wait.WAIT, FactoryReset.during(null, t, 0));
        assertEquals(FactoryReset.Wait.FAILED, FactoryReset.during(null, t, 30_000));
        assertEquals(FactoryReset.Wait.RESTARTING, FactoryReset.during(FactoryReset.parse("ERASE_ARMED " + t), t, 1000));
        // armed: the request is on cache, the next start erases: never "nothing was changed", even after the wait
        assertEquals(FactoryReset.Wait.RESTARTING,
                FactoryReset.during(FactoryReset.parse("ERASE_ARMED " + (t + 2)), t, 90_000));
        assertEquals(FactoryReset.Wait.REFUSED_UPDATE,
                FactoryReset.during(FactoryReset.parse("ERASE_REFUSED_UPDATE " + t), t, 1000));
        for (String w : new String[] {"ERASE_REFUSED_BOOT", "ERASE_REFUSED_CACHE", "ERASE_REFUSED_ENV",
                "ERASE_REFUSED_REQUEST", "ERASE_REFUSED_TESTKIT", "ERASE_FAILED"}) {
            assertEquals(w, FactoryReset.Wait.FAILED, FactoryReset.during(FactoryReset.parse(w + " " + t), t, 1000));
        }
        // a line from an earlier try is no answer
        assertEquals(FactoryReset.Wait.WAIT,
                FactoryReset.during(FactoryReset.parse("ERASE_REFUSED_UPDATE " + (t - 60)), t, 1000));
        assertEquals(FactoryReset.Wait.WAIT,
                FactoryReset.during(FactoryReset.parse("ERASE_ARMED " + (t - 60)), t, 1000));
        // an unknown word from a newer helper: waited for, then failed
        assertEquals(FactoryReset.Wait.WAIT, FactoryReset.during(FactoryReset.parse("ERASE_NEW " + t), t, 1000));
    }

    @Test
    public void failedNoticeShownOncePerLine() {
        FactoryReset.Line l = FactoryReset.parse("ERASE_FAILED 1766000000 not-handled");
        assertTrue(FactoryReset.failedNoticeDue(l, 5L, null));
        String k = FactoryReset.shownKey(l, 5L);
        assertFalse(FactoryReset.failedNoticeDue(l, 5L, k));
        assertTrue(FactoryReset.failedNoticeDue(l, 6L, k));
        assertFalse(FactoryReset.failedNoticeDue(FactoryReset.parse("ERASE_ARMED 1766000000"), 5L, null));
        assertFalse(FactoryReset.failedNoticeDue(FactoryReset.parse("ERASE_REFUSED_UPDATE 1766000000"), 5L, null));
        assertFalse(FactoryReset.failedNoticeDue(null, 5L, null));
    }

    @Test
    public void afterTheRestartArmedMeansTheHelperHasNotLookedYet() {
        assertTrue(FactoryReset.waitForHelper(FactoryReset.parse("ERASE_ARMED 1766000000")));
        assertFalse(FactoryReset.waitForHelper(FactoryReset.parse("ERASE_FAILED 1766000000 x")));
        assertFalse(FactoryReset.waitForHelper(null));
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(c);
        return "ERASE_X " + b;
    }
}
