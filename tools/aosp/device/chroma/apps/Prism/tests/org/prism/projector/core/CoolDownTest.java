package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CoolDownTest {
    /** A reading in TemperatureReply's order {cw, dmd, red, green, blue, env}. */
    private static int[] t(int cw, int blue) {
        return new int[] {cw, 40, 34, 38, blue, 22};
    }

    private static int[] reply(String s) {
        return TemperatureReply.parse(s);
    }

    @Test
    public void valuesAreTheUsersDecision() {
        assertEquals(100, CoolDown.FAN_PERCENT);
        assertEquals(58, CoolDown.BLUE_MAX);
        assertEquals(62, CoolDown.CW_MAX);
        assertEquals(3, CoolDown.READINGS);
        assertEquals(300_000, CoolDown.MAX_MS);
        assertEquals(2, CoolDown.FANS.length);
        assertEquals(2, CoolDown.FANS[0]);
        assertEquals(4, CoolDown.FANS[1]);
    }

    @Test
    public void coolNeedsBothSensorsAtOrUnderTheirLimit() {
        assertTrue(CoolDown.cool(t(62, 58)));
        assertTrue(CoolDown.cool(t(40, 30)));
        assertFalse(CoolDown.cool(t(63, 58)));
        assertFalse(CoolDown.cool(t(62, 59)));
        assertFalse(CoolDown.cool(t(-99, 50)));             // VAVA's sensor error
        assertFalse(CoolDown.cool(t(50, -99)));
        assertFalse(CoolDown.cool(t(TemperatureReply.INVALID, 50)));
        assertFalse(CoolDown.cool(null));
        assertFalse(CoolDown.cool(new int[] {50}));
        assertTrue(CoolDown.cool(reply("AT+Temperature#NtcCw1:59,NtcBlueLaser1:52,NtcRedLaser1:34")));
        assertFalse(CoolDown.cool(reply("AT+Temperature#NtcCw1:59")));     // Blue missing
    }

    @Test
    public void alreadyCoolOnThreeRecentReadingsGoesAtOnceWithNoScreen() {
        CoolDown c = new CoolDown(20_000);
        assertEquals(CoolDown.Step.DECIDING, c.onReading(t(59, 52), 6_000));   // taken while the screen was open
        assertEquals(CoolDown.Step.DECIDING, c.onReading(t(59, 52), 11_000));
        assertEquals(CoolDown.Step.DECIDING, c.onReading(t(59, 52), 16_000));
        assertEquals(CoolDown.Step.GO_NOW, c.tick(20_000));
        assertTrue(c.finished());
    }

    @Test
    public void threeOldReadingsAreNotFresh() {
        CoolDown c = new CoolDown(60_000);
        c.onReading(t(59, 52), 1_000);
        c.onReading(t(59, 52), 6_000);
        c.onReading(t(59, 52), 11_000);
        assertEquals(CoolDown.Step.DECIDING, c.tick(60_000));
        assertEquals(CoolDown.Step.DECIDING, c.onReading(t(59, 52), 61_000));   // gap: the count starts again
        c.onReading(t(59, 52), 66_000);
        assertEquals(CoolDown.Step.GO_NOW, c.onReading(t(59, 52), 71_000));
    }

    @Test
    public void aHotReadingShowsTheScreenAtOnce() {
        CoolDown c = new CoolDown(10_000);
        assertEquals(CoolDown.Step.COOLING, c.onReading(t(64, 60), 12_000));
        CoolDown d = new CoolDown(10_000);
        d.onReading(t(64, 60), 8_000);         // hot a moment before the press
        assertEquals(CoolDown.Step.COOLING, d.tick(10_000));
    }

    @Test
    public void noReadingShowsTheScreenAfterTheDecisionTime() {
        CoolDown c = new CoolDown(0);
        assertEquals(CoolDown.Step.DECIDING, c.tick(CoolDown.DECIDE_MS - 1));
        assertEquals(CoolDown.Step.COOLING, c.tick(CoolDown.DECIDE_MS));
    }

    @Test
    public void coolingEndsOnThreeCoolReadingsInARow() {
        CoolDown c = new CoolDown(0);
        assertEquals(CoolDown.Step.COOLING, c.onReading(t(66, 63), 5_000));
        c.onReading(t(62, 58), 10_000);
        c.onReading(t(61, 57), 15_000);
        assertEquals(CoolDown.Step.COOLING, c.onReading(t(63, 57), 20_000));   // Cw back over: count again
        c.onReading(t(62, 58), 25_000);
        c.onReading(t(62, 58), 30_000);
        assertEquals(CoolDown.Step.COOLING, c.onReading(t(62, -99), 35_000));  // sensor error breaks the row
        c.onReading(t(62, 58), 40_000);
        c.onReading(t(62, 58), 45_000);
        assertEquals(CoolDown.Step.GO, c.onReading(t(62, 58), 50_000));
        assertEquals(100, c.percent(t(62, 58), 50_000));
    }

    @Test
    public void aGapInTheReadingsStartsTheCountAgain() {
        CoolDown c = new CoolDown(0);
        c.onReading(t(66, 63), 1_000);
        c.onReading(t(60, 55), 5_000);
        c.onReading(t(60, 55), 10_000);
        assertEquals(CoolDown.Step.COOLING, c.onReading(t(60, 55), 10_000 + CoolDown.FRESH_MS + 1));
        c.onReading(t(60, 55), 30_000);
        assertEquals(CoolDown.Step.GO, c.onReading(t(60, 55), 35_000));
    }

    @Test
    public void afterFiveMinutesItGoesAnyway() {
        CoolDown c = new CoolDown(1_000);
        c.onReading(t(70, 66), 2_000);
        assertEquals(CoolDown.Step.COOLING, c.tick(1_000 + CoolDown.MAX_MS - 1));
        assertEquals(CoolDown.Step.TIMEOUT, c.tick(1_000 + CoolDown.MAX_MS));
        assertEquals(CoolDown.Step.TIMEOUT, c.onReading(t(50, 50), 1_000 + CoolDown.MAX_MS + 5_000));   // stays
        assertEquals(100, c.percent(null, 1_000 + CoolDown.MAX_MS));
    }

    @Test
    public void aDecidedStepNeverChanges() {
        CoolDown c = new CoolDown(0);
        c.onReading(t(50, 50), 1_000);
        c.onReading(t(50, 50), 6_000);
        assertEquals(CoolDown.Step.GO_NOW, c.onReading(t(50, 50), 11_000));
        assertEquals(CoolDown.Step.GO_NOW, c.onReading(t(80, 80), 16_000));
        assertEquals(CoolDown.Step.GO_NOW, c.tick(CoolDown.MAX_MS * 2));
    }

    @Test
    public void barFollowsTheWorseSensorAndNeverGoesBack() {
        CoolDown c = new CoolDown(0);
        c.onReading(t(66, 68), 1_000);                       // from: Blue 68 (10 over), Cw 66 (4 over)
        assertEquals(0, c.percent(t(66, 68), 1_000));
        // Blue 63: half way (5 of 10); Cw 64: half way (2 of 4)
        c.onReading(t(64, 63), 6_000);
        assertEquals(50, c.percent(t(64, 63), 6_000));
        // Cw now at its limit (100), Blue 61: 70 -> the worse is 70
        assertEquals(70, c.percent(t(62, 61), 11_000));
        // warmer again: the bar stays
        assertEquals(70, c.percent(t(66, 68), 16_000));
        // never 100 before the end
        assertEquals(99, c.percent(t(50, 50), 21_000));
    }

    @Test
    public void shownIsTheSensorFurthestFromItsLimit() {
        assertArrayEquals(new int[] {68, 58}, CoolDown.shown(t(66, 68)));     // Blue 10 over, Cw 4 over
        assertArrayEquals(new int[] {69, 62}, CoolDown.shown(t(69, 60)));     // Cw 7 over, Blue 2 over
        assertArrayEquals(new int[] {59, 58}, CoolDown.shown(t(63, 59)));     // a tie: Blue
        assertArrayEquals(new int[] {57, 58}, CoolDown.shown(t(60, 57)));     // both cool, still counting
        assertNull(CoolDown.shown(t(66, -99)));
        assertNull(CoolDown.shown(null));
    }

    @Test
    public void barUsesTheTimeWhenThatIsFurther() {
        CoolDown c = new CoolDown(0);
        c.onReading(t(70, 69), 1_000);
        assertEquals(50, c.percent(t(70, 69), CoolDown.MAX_MS / 2));
        assertEquals(99, c.percent(t(70, 69), CoolDown.MAX_MS - 1));
        assertEquals(10, new CoolDown(0).percent(null, CoolDown.MAX_MS / 10));
    }

    @Test
    public void barCountsFromTheHottestValueSinceTheStart() {
        CoolDown c = new CoolDown(0);
        c.onReading(t(60, 62), 1_000);
        c.onReading(t(60, 66), 6_000);                       // warmer after the start: the bar counts from 66
        assertEquals(50, c.percent(t(60, 62), 11_000));
        assertEquals(0, CoolDown.towards(Integer.MIN_VALUE, 66, 58));
        assertEquals(100, CoolDown.towards(66, 58, 58));
        assertEquals(0, CoolDown.towards(60, 62, 58));
    }

    // FanHold and VAVA's fan curve: VavaFanCurveTest.
}
