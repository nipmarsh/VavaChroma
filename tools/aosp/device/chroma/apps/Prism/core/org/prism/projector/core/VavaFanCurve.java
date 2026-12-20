package org.prism.projector.core;

/**
 * VAVA's fan curve: the percent MonitorService (VAVA's SmcService, com.smc.common.service.MonitorService) asks for on
 * fans 2 and 4, followed from the same {@code AT+Temperature?} readings it reads. Prism needs it because the fan
 * service cannot tell: IFanService.getFanSpeed answers the fan's RPM (device 2026-12-18: 1620 / 1530 at VAVA's 50 %)
 * while setFanSpeed takes a percent, and there is no percent read.
 *
 * <p>What VAVA does (decompiled stock SmcService.apk, smali under chroma-work/fan-research/smcs, file
 * com/smc/common/service/MonitorService.smali; "l." = line in that file, "src" = the .line numbers it keeps):
 * <ul>
 * <li>Tables, constructor {@code <init>} l.296-912: per sensor, rows {exit, enter, fan2 %, fan4 %}, the row index
 *     being VAVA's level ({@code tempOldLevel}, 0..6). Only the Env table's fan columns are ever written (src 356/357,
 *     l.3243-3268); the other tables' fan columns are unused.</li>
 * <li>decodeTemperature l.1169-1495 keeps the six values in {cw, dmd, red, green, blue, env} (the order of
 *     {@link TemperatureReply#parse}) and calls switchFanSpeed on each reply.</li>
 * <li>switchFanSpeed l.2519-3510: sums two replies (curIndex), then on the second works on their averages
 *     (integer division by 2, src 278-283):
 *   <ul>
 *   <li>up (src 286-291, l.2682-2738): env, dmd, red or blue {@code >=} enter of row[old] → level = old + 1 (one
 *       step per evaluation, at most 6);</li>
 *   <li>down (src 294-305, l.2740-2824): env, dmd, red and blue all {@code <=} exit of row[old] (at level 5 also
 *       cw {@code <=} CW[1] exit 80 and red {@code <=} GREEN[1] exit 45) → level = old - 1;</li>
 *   <li>override (src 310-316, l.2826-2870): cw {@code >=} 92 or red {@code >=} 54 → level 5; cw {@code >=} 95 or
 *       red {@code >=} 55 → level 6. VAVA's quirk, kept: the Green table is compared with the RED average; the
 *       green value is never read;</li>
 *   <li>error (src 327-347, l.2970-3225): any of cw, dmd, red, green, blue = -99 (the latest reply, not the
 *       average; env is not checked) → once, on entering: fans 2 and 4 at 100 (0x64). Leaving error mode writes
 *       nothing: the 100 stays until the level next changes;</li>
 *   <li>else, only when the level changed (src 353-357, l.3227-3268): fan 2 = ENV[level][2], fan 4 =
 *       ENV[level][3]; level 5 also shows the heat warning, level 6 powers off (src 363-370).</li>
 *   </ul></li>
 * <li>onCreate l.3846-3858 (src 597/598): fans 2 and 4 at 0x32 = 50 % (= ENV[0]), level 0.</li>
 * </ul>
 * So the fans, by level: 50 55 60 75 90 100 100. Blue laser alone: 63 → 55 %, 66 → 60 %, 67 → 75 %, 68 → 90 %,
 * 69 → 100 % + warning, 70 → power off. DMD alone: 55 / 58 / 60 / 61 / 62 / 63. Env alone: 25 / 30 / 33 / 36 / 38 /
 * 43. Red alone: 44 / 45 / 46 / 47 / 48 / 50 (and 54 / 55 through the Green override).
 *
 * <p>How Prism follows it (an approximation that aims to stay at or ABOVE VAVA's level, so that a decision taken on
 * it never lowers a fan VAVA raised):
 * <ul>
 * <li>Each single reading counts (VAVA: the average of two): going up, the level jumps straight to the steady level
 *     of the reading ({@link #up}: the enter thresholds walked up from 0; VAVA climbs one step per 10 s);</li>
 * <li>going down, one level only after {@link #DOWN_READINGS} readings in a row all at or under the exit thresholds
 *     of the current row (whatever VAVA's pairing of replies, it has then evaluated one such pair);</li>
 * <li>unknown history (first reading, or a gap over {@link #FRESH_MS}): VAVA may still be up from an earlier peak
 *     (its hysteresis), so the start is the highest level 0..4 VAVA could still hold at this reading
 *     ({@link #held}: one it would not step down from), or the steady level if higher. Levels 5 and 6 (warning,
 *     power off) are never assumed without a reading that enters them. At the device's hot idle (cw 65, dmd 42,
 *     red 34, blue 59, env 22) both give level 0 (50 %);</li>
 * <li>any reading with VAVA's error (-99) or a value Prism could not read: unknown ({@link #percent} -1) until the
 *     history is forgotten (a gap over {@link #FRESH_MS}), as VAVA's error 100 % may still stand.</li>
 * </ul>
 * Plain rules, no Android: HardwareGuard feeds every reading it receives.
 */
public final class VavaFanCurve {
    // MonitorService.<init>: {exit, enter, fan2 %, fan4 %} per level
    /** tempLevelCW, l.413-425 (:array_15a l.657, :array_166 l.665); used only by the override and level 5's exit. */
    static final int[][] CW = {{-5, 92, 100, 100}, {80, 95, 100, 100}};
    /** tempLevelDMD, l.434-478 (:array_172 .. :array_1ba, l.673-727). */
    static final int[][] DMD = {
        {-5, 55, 100, 100}, {52, 58, 55, 55}, {54, 60, 60, 60}, {56, 61, 75, 75}, {57, 62, 90, 90},
        {54, 63, 100, 100}, {54, 63, 100, 100}};
    /** tempLevelR, l.485-525 (:array_1c6 .. :array_20e, l.729-783). */
    static final int[][] RED = {
        {-5, 44, 100, 100}, {41, 45, 55, 55}, {42, 46, 60, 60}, {43, 47, 75, 75}, {44, 48, 90, 90},
        {43, 50, 100, 100}, {43, 50, 100, 100}};
    /** tempLevelG, l.532-542 (:array_21a l.785, :array_226 l.793); compared with the red value (VAVA's quirk). */
    static final int[][] GREEN = {{-5, 54, 100, 100}, {45, 55, 100, 100}};
    /** tempLevelB, l.549-589 (:array_232 .. :array_27a, l.801-855). */
    static final int[][] BLUE = {
        {-5, 63, 100, 100}, {61, 66, 55, 55}, {62, 67, 60, 60}, {63, 68, 75, 75}, {64, 69, 90, 90},
        {62, 70, 100, 100}, {62, 70, 100, 100}};
    /** tempLevelEnv, l.596-636 (:array_286 .. :array_2ce, l.857-911): the only fan columns VAVA writes. */
    static final int[][] ENV = {
        {-5, 25, 50, 50}, {23, 30, 55, 55}, {28, 33, 60, 60}, {31, 36, 75, 75}, {34, 38, 90, 90},
        {32, 43, 100, 100}, {32, 45, 100, 100}};

    /** FAN_LEVEL_MAX (constructor): power off. */
    static final int MAX_LEVEL = 6;
    /** The highest level assumed from a reading that does not enter it (5: warning, 6: power off). */
    static final int MAX_HELD = 4;
    /** Readings in a row at or under the exits before one level down (VAVA evaluates every second reply). */
    static final int DOWN_READINGS = 3;
    /** Readings further apart than this (MonitorService: one every 5 s) forget the history. */
    public static final long FRESH_MS = HeatLock.STALE_MS;
    /** VAVA's sensor error value. */
    static final int SENSOR_ERROR = -99;
    static final int CWI = 0, DMDI = 1, REDI = 2, GREENI = 3, BLUEI = 4, ENVI = 5;

    private int level = -1;          // -1: unknown (no reading, or after an error)
    private boolean error;
    private int down;                // readings in a row at or under the exits of row[level]
    private long lastMs;
    private boolean any;

    /** One reading ({@link TemperatureReply#parse} order) taken at {@code nowMs} (monotonic ms), each one once. */
    public void onReading(int[] t, long nowMs) {
        if (any && nowMs - lastMs > FRESH_MS) {
            level = -1;
            error = false;
        }
        any = true;
        lastMs = nowMs;
        if (!readable(t)) {
            level = -1;
            error = true;
            return;
        }
        if (error) return;
        int up = up(t);
        if (level < 0) {
            level = Math.max(up, held(t));
            down = 0;
        } else if (up > level) {
            level = up;
            down = 0;
        } else if (stepsDown(t, level)) {
            if (++down >= DOWN_READINGS) {
                level--;
                down = 0;
            }
        } else {
            down = 0;
        }
    }

    /** VAVA's percent on {@code fan} (2 or 4) now, or -1 when unknown (no reading yet, sensor error). */
    public int percent(int fan) {
        if (level < 0 || error) return -1;
        return ENV[level][fan == 4 ? 3 : 2];
    }

    /** The level followed (0..6), -1 when unknown. */
    public int level() {
        return error ? -1 : level;
    }

    /** A reading with a sensor error (or unreadable) was seen and the history not yet forgotten. */
    public boolean error() {
        return error;
    }

    /** All six values are temperatures (not VAVA's -99, not {@link TemperatureReply#INVALID}). */
    static boolean readable(int[] t) {
        if (t == null || t.length <= ENVI) return false;
        for (int i = 0; i <= ENVI; i++) {
            if (t[i] == SENSOR_ERROR || !CoolDown.valid(t[i])) return false;
        }
        return true;
    }

    /** The level VAVA settles at for this reading coming up from 0 (its up rule and override, src 286-316). */
    static int up(int[] t) {
        int l = 0;
        while (l < MAX_LEVEL && (t[ENVI] >= ENV[l][1] || t[DMDI] >= DMD[l][1] || t[REDI] >= RED[l][1]
                || t[BLUEI] >= BLUE[l][1])) {
            l++;
        }
        if (t[CWI] >= CW[0][1] || t[REDI] >= GREEN[0][1]) l = Math.max(l, 5);
        if (t[CWI] >= CW[1][1] || t[REDI] >= GREEN[1][1]) l = MAX_LEVEL;
        return l;
    }

    /** VAVA, at {@code l}, would step down on this reading (src 294-305). */
    static boolean stepsDown(int[] t, int l) {
        if (l <= 0) return false;
        boolean all = t[ENVI] <= ENV[l][0] && t[DMDI] <= DMD[l][0] && t[REDI] <= RED[l][0]
                && t[BLUEI] <= BLUE[l][0];
        if (l == 5) all = all && t[CWI] <= CW[1][0] && t[REDI] <= GREEN[1][0];
        return all;
    }

    /** The highest level 0..{@link #MAX_HELD} VAVA could still be held at by this reading (its hysteresis). */
    static int held(int[] t) {
        for (int l = MAX_HELD; l > 0; l--) {
            if (!stepsDown(t, l)) return l;
        }
        return 0;
    }
}
