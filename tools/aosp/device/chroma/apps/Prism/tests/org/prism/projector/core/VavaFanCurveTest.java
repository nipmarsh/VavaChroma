package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** VAVA's fan curve (MonitorService.switchFanSpeed) as Prism follows it, and FanHold's decisions on top of it. */
public class VavaFanCurveTest {

    /** {cw, dmd, red, green, blue, env}: a hot idle projector as seen on the device (2026-12 logs). */
    private static int[] idle() {
        return new int[] {65, 42, 34, 38, 59, 22};
    }

    private static int[] blue(int b) {
        int[] t = idle();
        t[4] = b;
        return t;
    }

    private static int[] dmd(int d) {
        int[] t = idle();
        t[1] = d;
        return t;
    }

    /** A curve fed {@code t} every 5 s, {@code n} times, starting at {@code ms}. */
    private static long feed(VavaFanCurve c, int[] t, int n, long ms) {
        for (int i = 0; i < n; i++) {
            c.onReading(t, ms);
            ms += 5_000;
        }
        return ms;
    }

    // ------------------------------------------------------------------------------------- tables from the smali

    @Test
    public void tablesAreVavasConstructorArrays() {
        // MonitorService.<init> fill-array-data, rows {exit, enter, fan2 %, fan4 %}, row = level
        assertArrayEquals(new int[] {-5, 92, 100, 100}, VavaFanCurve.CW[0]);       // :array_15a
        assertArrayEquals(new int[] {80, 95, 100, 100}, VavaFanCurve.CW[1]);       // :array_166
        assertArrayEquals(new int[] {-5, 55, 100, 100}, VavaFanCurve.DMD[0]);      // :array_172
        assertArrayEquals(new int[] {56, 61, 75, 75}, VavaFanCurve.DMD[3]);        // :array_196
        assertArrayEquals(new int[] {54, 63, 100, 100}, VavaFanCurve.DMD[6]);      // :array_1ba
        assertArrayEquals(new int[] {41, 45, 55, 55}, VavaFanCurve.RED[1]);        // :array_1d2
        assertArrayEquals(new int[] {43, 50, 100, 100}, VavaFanCurve.RED[6]);      // :array_20e
        assertArrayEquals(new int[] {45, 55, 100, 100}, VavaFanCurve.GREEN[1]);    // :array_226
        assertArrayEquals(new int[] {-5, 63, 100, 100}, VavaFanCurve.BLUE[0]);     // :array_232
        assertArrayEquals(new int[] {61, 66, 55, 55}, VavaFanCurve.BLUE[1]);       // :array_23e
        assertArrayEquals(new int[] {62, 67, 60, 60}, VavaFanCurve.BLUE[2]);       // :array_24a
        assertArrayEquals(new int[] {63, 68, 75, 75}, VavaFanCurve.BLUE[3]);       // :array_256
        assertArrayEquals(new int[] {64, 69, 90, 90}, VavaFanCurve.BLUE[4]);       // :array_262
        assertArrayEquals(new int[] {62, 70, 100, 100}, VavaFanCurve.BLUE[5]);     // :array_26e
        assertArrayEquals(new int[] {-5, 25, 50, 50}, VavaFanCurve.ENV[0]);        // :array_286
        assertArrayEquals(new int[] {32, 45, 100, 100}, VavaFanCurve.ENV[6]);      // :array_2ce
        assertEquals(7, VavaFanCurve.DMD.length);
        assertEquals(7, VavaFanCurve.RED.length);
        assertEquals(7, VavaFanCurve.BLUE.length);
        assertEquals(7, VavaFanCurve.ENV.length);
        assertEquals(2, VavaFanCurve.CW.length);
        assertEquals(2, VavaFanCurve.GREEN.length);
        // the fans' percent comes from the Env table only (switchFanSpeed l.356/357): 50 55 60 75 90 100 100
        int[] want = {50, 55, 60, 75, 90, 100, 100};
        for (int l = 0; l < want.length; l++) {
            assertEquals(want[l], VavaFanCurve.ENV[l][2]);
            assertEquals(want[l], VavaFanCurve.ENV[l][3]);
        }
    }

    @Test
    public void levelGoingUpUsesTheEnterColumnOfTheCurrentRow() {
        // Blue: >=63 level 1 (55), >=66 level 2 (60), >=67 level 3 (75), >=68 level 4 (90), >=69 level 5 (100)
        assertEquals(0, VavaFanCurve.up(blue(62)));
        assertEquals(1, VavaFanCurve.up(blue(63)));
        assertEquals(1, VavaFanCurve.up(blue(65)));
        assertEquals(2, VavaFanCurve.up(blue(66)));
        assertEquals(3, VavaFanCurve.up(blue(67)));
        assertEquals(4, VavaFanCurve.up(blue(68)));
        assertEquals(5, VavaFanCurve.up(blue(69)));
        assertEquals(6, VavaFanCurve.up(blue(70)));
        // DMD: 55 / 58 / 60 / 61 / 62 / 63
        assertEquals(0, VavaFanCurve.up(dmd(54)));
        assertEquals(1, VavaFanCurve.up(dmd(55)));
        assertEquals(3, VavaFanCurve.up(dmd(60)));
        assertEquals(4, VavaFanCurve.up(dmd(61)));
        // Env: 25 -> 55 %
        int[] t = idle();
        t[5] = 25;
        assertEquals(1, VavaFanCurve.up(t));
        // CW only through the override: >=92 level 5, >=95 level 6
        t = idle();
        t[0] = 91;
        assertEquals(0, VavaFanCurve.up(t));
        t[0] = 92;
        assertEquals(5, VavaFanCurve.up(t));
        t[0] = 95;
        assertEquals(6, VavaFanCurve.up(t));
        // VAVA's quirk: the Green override reads the RED average; green itself is never read
        t = idle();
        t[3] = 80;
        assertEquals(0, VavaFanCurve.up(t));
        // Red: 44 / 45 / 46 / 47 / 48 / 50 (its own table reaches 6 before the override's 54 / 55)
        t = idle();
        t[2] = 48;
        assertEquals(5, VavaFanCurve.up(t));
        t[2] = 50;
        assertEquals(6, VavaFanCurve.up(t));
    }

    // ------------------------------------------------------------------------------------------- the tracker

    @Test
    public void noReadingYetIsUnknown() {
        VavaFanCurve c = new VavaFanCurve();
        assertEquals(-1, c.percent(2));
        assertEquals(-1, c.level());
    }

    @Test
    public void idleIsBase50() {
        VavaFanCurve c = new VavaFanCurve();
        c.onReading(idle(), 0);
        assertEquals(0, c.level());
        assertEquals(50, c.percent(2));
        assertEquals(50, c.percent(4));
    }

    @Test
    public void followsVavaUpAndDownWithItsHysteresis() {
        VavaFanCurve c = new VavaFanCurve();
        long ms = feed(c, idle(), 3, 0);
        ms = feed(c, blue(67), 1, ms);
        assertEquals(75, c.percent(2));                      // jumps straight up (VAVA climbs one step per 10 s)
        ms = feed(c, blue(64), 5, ms);
        assertEquals(75, c.percent(2));                      // 64 > exit 63 of level 3: VAVA stays at 75
        ms = feed(c, blue(63), 2, ms);
        assertEquals(75, c.percent(2));                      // two readings at the exit: not yet
        ms = feed(c, blue(63), 1, ms);
        assertEquals(60, c.percent(2));                      // three in a row: one level down
        ms = feed(c, blue(63), 6, ms);
        assertEquals(60, c.percent(2));                      // 63 > exit 62 of level 2
        ms = feed(c, blue(55), 3, ms);
        assertEquals(55, c.percent(2));                      // one level per three readings
        feed(c, blue(55), 3, ms);
        assertEquals(50, c.percent(2));
    }

    @Test
    public void unknownHistoryStartsAtTheHighestLevelVavaCouldStillHold() {
        // first reading blue 64: from cold VAVA would be at 55, but coming down from 68+ it may still be at 75
        VavaFanCurve c = new VavaFanCurve();
        c.onReading(blue(64), 0);
        assertEquals(75, c.percent(2));
        VavaFanCurve d = new VavaFanCurve();
        d.onReading(blue(62), 0);
        assertEquals(55, d.percent(2));                      // 62 > exit 61 of level 1 only
        VavaFanCurve e = new VavaFanCurve();
        e.onReading(idle(), 0);                               // the device's hot idle: nothing to hold up
        assertEquals(50, e.percent(2));
    }

    @Test
    public void aGapForgetsTheHistory() {
        VavaFanCurve c = new VavaFanCurve();
        long ms = feed(c, idle(), 3, 0);
        feed(c, blue(64), 1, ms);
        assertEquals(55, c.percent(2));                      // tracked from cold
        c.onReading(blue(64), ms + 5_000 + VavaFanCurve.FRESH_MS + 1);
        assertEquals(75, c.percent(2));                      // after a gap: unknown history again
    }

    @Test
    public void sensorErrorIsUnknownUntilTheHistoryIsForgotten() {
        VavaFanCurve c = new VavaFanCurve();
        long ms = feed(c, idle(), 3, 0);
        int[] t = idle();
        t[4] = -99;                                           // VAVA's error mode: both fans 100 until its level changes
        c.onReading(t, ms);
        assertTrue(c.error());
        assertEquals(-1, c.percent(2));
        ms = feed(c, idle(), 5, ms + 5_000);
        assertTrue(c.error());                                // still latched: VAVA's 100 may still stand
        assertEquals(-1, c.percent(4));
        c.onReading(idle(), ms + VavaFanCurve.FRESH_MS + 1);
        assertFalse(c.error());
        assertEquals(50, c.percent(2));
        // a missing field (Prism's INVALID) is unknown too
        VavaFanCurve d = new VavaFanCurve();
        t = idle();
        t[5] = TemperatureReply.INVALID;
        d.onReading(t, 0);
        assertEquals(-1, d.percent(2));
        d.onReading(null, 5_000);
        assertEquals(-1, d.percent(2));
    }

    // ------------------------------------------------------------------------------------- FanHold on the curve

    private static VavaFanCurve at(int[] t) {
        VavaFanCurve c = new VavaFanCurve();
        long ms = feed(c, idle(), 3, 0);
        c.onReading(t, ms);
        return c;
    }

    @Test
    public void holdWritesTheHoldValueWhatEverTheFanReads() {
        // the device bug: getFanSpeed answered RPM (1620 / 1530) and was compared with 75; now it plays no part
        FanHold f = new FanHold(2);
        VavaFanCurve c = at(idle());
        assertEquals(100, f.hold(c.percent(f.fan)));
        assertTrue(f.wrote());
        assertEquals(100, f.hold(c.percent(f.fan)));         // rewritten each pass (VAVA writes only on a change)
    }

    @Test
    public void holdRaisesVavasLevelsBelowFullSpeed() {
        // user 2026-12-19: full speed during the cool-down, over VAVA's 75 and 90 too
        for (int[] t : new int[][] {blue(67), blue(68), dmd(61)}) {
            FanHold f = new FanHold(4);
            assertEquals(100, f.hold(at(t).percent(f.fan)));
            assertTrue(f.wrote());
        }
    }

    @Test
    public void holdNeverWritesOverVavasOwnFullSpeed() {
        FanHold f = new FanHold(4);
        assertEquals(-1, f.hold(at(blue(69)).percent(f.fan)));
        assertFalse(f.wrote());
        assertEquals(-1, f.release(at(blue(69)).percent(f.fan)));
        assertEquals(75, at(blue(67)).percent(2));
        assertEquals(90, at(blue(68)).percent(2));
        assertEquals(100, at(blue(69)).percent(2));
        assertEquals(90, at(dmd(61)).percent(2));
    }

    @Test
    public void holdAndReleaseWriteNothingOnSensorErrorOrBeforeTheFirstReading() {
        FanHold f = new FanHold(2);
        assertEquals(-1, f.hold(new VavaFanCurve().percent(2)));
        int[] t = idle();
        t[0] = -99;
        assertEquals(-1, f.hold(at(t).percent(2)));
        assertFalse(f.wrote());
        FanHold g = new FanHold(2);
        assertEquals(100, g.hold(at(idle()).percent(2)));
        assertEquals(-1, g.release(at(t).percent(2)));       // error: VAVA's error mode (100) is left alone
    }

    @Test
    public void releaseGivesVavasCurveValueBack() {
        FanHold f = new FanHold(2);
        assertEquals(100, f.hold(at(idle()).percent(2)));
        assertEquals(50, f.release(at(idle()).percent(2)));
        FanHold g = new FanHold(4);
        assertEquals(100, g.hold(at(blue(64)).percent(4)));  // tracked from cold: VAVA at 55
        assertEquals(55, g.release(at(blue(64)).percent(4)));
        FanHold h = new FanHold(2);
        h.hold(at(idle()).percent(2));
        assertEquals(90, h.release(at(blue(68)).percent(2)));   // VAVA's level rose meanwhile: its value
    }

    @Test
    public void releaseWithoutAWriteDoesNothing() {
        FanHold f = new FanHold(2);
        assertEquals(-1, f.release(at(idle()).percent(2)));
        assertEquals(-1, f.release(-1));
    }
}
