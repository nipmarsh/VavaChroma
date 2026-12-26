package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BootCoolTest {
    /** A reading in TemperatureReply's order {cw, dmd, red, green, blue, env}. */
    private static int[] t(int cw, int blue) {
        return new int[] {cw, 40, 34, 38, blue, 22};
    }

    private static OtaStatus st(String line) {
        return OtaStatus.parse(line);
    }

    @Test
    public void limitsComeFromTheCoolDownAndStayUnderTheJobLimit() {
        assertTrue(BootCool.MAX_MS <= 600_000);         // the user's "max ~10 min"
        assertTrue(BootCool.MAX_MS < 600_000);          // and under JobScheduler's 10 min, so the job ends itself
        assertTrue(BootCool.MAX_MS >= 540_000);
    }

    // ---- which start follows an MBOOT run -------------------------------------------------------------------

    @Test
    public void dueAfterEveryStateThatFollowsAnMbootRun() {
        for (String l : new String[] {"APPLYING 7 1.4", "INSTALLED 7 1.4", "ROLLED_BACK 7 1.3", "INSTALL_FAILED 7",
                "INSTALL_INCOMPLETE 7 system", "ROLLBACK_INCOMPLETE 7 boot"}) {
            assertTrue(l, BootCool.due(st(l), 1000L, null));
        }
    }

    @Test
    public void notDueWithoutAnMbootRun() {
        for (String l : new String[] {"IDLE", "", "STAGING 7 1.4", "STAGED 7 1.4", "NOT_NEWER 7 1.4", "NO_SPACE 7 100",
                "REFUSED 7 restart", "VERIFY_FAILED 7"}) {
            assertFalse(l, BootCool.due(st(l), 1000L, null));
        }
        assertFalse(BootCool.due(null, 1000L, null));
    }

    @Test
    public void aLineAlreadyCooledForIsNotDueAgain() {
        OtaStatus s = st("INSTALLED 7 1.4");
        String k = BootCool.key(s, 1000L);
        assertFalse(BootCool.due(s, 1000L, k));
        assertTrue(BootCool.due(s, 2000L, k));          // the same line written again by a later install
        assertTrue(BootCool.due(st("INSTALLED 8 1.5"), 1000L, k));
    }

    // ---- once per start, across a restart of Prism's process ------------------------------------------------

    @Test
    public void aNewStartBegins() {
        assertEquals(BootCool.Resume.START, BootCool.resume(-1, 0, false, 12, 30_000));     // nothing stored
        assertEquals(BootCool.Resume.START, BootCool.resume(11, 20_000, true, 12, 30_000)); // stored: another start
        assertEquals(BootCool.Resume.START, BootCool.resume(11, 20_000, false, 12, 30_000));
    }

    @Test
    public void theSameStartResumesUntilDoneThenSkips() {
        assertEquals(BootCool.Resume.RESUME, BootCool.resume(12, 20_000, false, 12, 90_000));
        assertEquals(BootCool.Resume.SKIP, BootCool.resume(12, 20_000, true, 12, 90_000));
    }

    @Test
    public void severalAsksAtOneStartLookOnce() {
        // 2026-12-19: the job is asked at LOCKED_BOOT_COMPLETED, by BootHomeActivity and at BOOT_COMPLETED. The first
        // run keeps (boot, its time, done) also when nothing was due; every later ask at that start skips ...
        assertEquals(BootCool.Resume.START, BootCool.resume(11, 400_000, true, 12, 2_000));  // first ask, new start
        assertEquals(BootCool.Resume.SKIP, BootCool.resume(12, 2_000, true, 12, 3_500));      // BOOT_COMPLETED
        assertEquals(BootCool.Resume.SKIP, BootCool.resume(12, 2_000, true, 12, 900_000));    // a Home press later
        // ... a hold still running when a later ask's job comes (process restarted) goes on, not again from zero
        assertEquals(BootCool.Resume.RESUME, BootCool.resume(12, 2_000, false, 12, 3_500));
        // and the next start looks again
        assertEquals(BootCool.Resume.START, BootCool.resume(12, 2_000, true, 13, 1_500));
    }

    @Test
    public void noBootCountOrAClockBehindTheStartIsANewStart() {
        // without Settings.Global boot_count nothing can tell two starts apart: begin again (harmless: a cool
        // projector gets no fan write)
        assertEquals(BootCool.Resume.START, BootCool.resume(-1, 20_000, true, -1, 90_000));
        // the stored start lies after now on this start's clock: it was another start
        assertEquals(BootCool.Resume.START, BootCool.resume(12, 90_000, false, 12, 30_000));
    }

    // ---- the hold -----------------------------------------------------------------------------------------

    @Test
    public void aHotFirstReadingHoldsAtOnce() {
        BootCool b = new BootCool(0);
        assertEquals(BootCool.Step.WAITING, b.tick(1000));
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(70, 66), 5000));
        assertTrue(b.holding());
    }

    @Test
    public void threeCoolReadingsInARowRelease() {
        BootCool b = new BootCool(0);
        b.onReading(t(70, 66), 5000);
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(62, 58), 10_000));
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(61, 57), 15_000));
        assertEquals(BootCool.Step.COOL, b.onReading(t(60, 56), 20_000));
        assertTrue(b.finished());
        assertFalse(b.holding());
    }

    @Test
    public void aHotReadingOrAGapStartsTheCountAgain() {
        BootCool b = new BootCool(0);
        b.onReading(t(70, 66), 5000);
        b.onReading(t(60, 56), 10_000);
        b.onReading(t(60, 56), 15_000);
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(63, 56), 20_000));     // Cw 63 > 62
        b.onReading(t(60, 56), 25_000);
        b.onReading(t(60, 56), 30_000);
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(60, 56), 30_000 + CoolDown.FRESH_MS + 1));   // a gap
        b.onReading(t(60, 56), 30_000 + CoolDown.FRESH_MS + 5001);
        assertEquals(BootCool.Step.COOL, b.onReading(t(60, 56), 30_000 + CoolDown.FRESH_MS + 10_001));
    }

    @Test
    public void sensorErrorsAreNotCool() {
        BootCool b = new BootCool(0);
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(-99, 50), 5000));
        b.onReading(t(60, 56), 10_000);
        b.onReading(t(60, -99), 15_000);
        b.onReading(t(60, 56), 20_000);
        assertEquals(BootCool.Step.HOLDING, b.onReading(t(60, 56), 25_000));
        assertEquals(BootCool.Step.COOL, b.onReading(t(60, 56), 30_000));
    }

    @Test
    public void alreadyCoolNeverHolds() {
        BootCool b = new BootCool(0);
        assertEquals(BootCool.Step.WAITING, b.onReading(t(55, 50), 5000));
        assertFalse(b.holding());
        b.onReading(t(55, 50), 10_000);
        assertEquals(BootCool.Step.COOL, b.onReading(t(55, 50), 15_000));
        assertFalse(b.held());
    }

    @Test
    public void timeLimitEndsTheHoldFromTheFirstStart() {
        BootCool b = new BootCool(100_000);                    // resumed: the start stored before Prism restarted
        b.onReading(t(70, 66), 105_000);
        assertEquals(BootCool.Step.HOLDING, b.tick(100_000 + BootCool.MAX_MS - 1));
        assertEquals(BootCool.Step.TIMEOUT, b.tick(100_000 + BootCool.MAX_MS));
        assertFalse(b.holding());
        assertTrue(b.held());
        assertTrue(b.finished());
        // nothing moves once finished
        assertEquals(BootCool.Step.TIMEOUT, b.onReading(t(60, 56), 100_000 + BootCool.MAX_MS + 5000));
    }

    @Test
    public void noReadingsAtAllEndsAtTheLimitWithoutAHold() {
        BootCool b = new BootCool(0);
        assertEquals(BootCool.Step.WAITING, b.tick(BootCool.MAX_MS - 1));
        assertEquals(BootCool.Step.TIMEOUT, b.tick(BootCool.MAX_MS));
        assertFalse(b.held());
    }

    @Test
    public void theEndStepsAreNamedForTheLog() {
        assertEquals("cool", BootCool.Step.COOL.name().toLowerCase(java.util.Locale.ROOT));
        assertEquals("timeout", BootCool.Step.TIMEOUT.name().toLowerCase(java.util.Locale.ROOT));
    }

    @Test
    public void theCardsBarFollowsTheHeatThenTheTimeAndNeverGoesBack() {
        BootCool c = new BootCool(0);
        c.onReading(t(72, 68), 0);
        assertEquals(0, c.percent(t(72, 68), 0));
        c.onReading(t(67, 63), 5_000);
        assertEquals(50, c.percent(t(67, 63), 5_000));
        c.onReading(t(70, 66), 10_000);
        assertEquals(50, c.percent(t(70, 66), 10_000));
        assertEquals(80, c.percent(null, BootCool.MAX_MS * 8 / 10));
        c.tick(BootCool.MAX_MS);
        assertEquals(100, c.percent(null, BootCool.MAX_MS));
    }
}
