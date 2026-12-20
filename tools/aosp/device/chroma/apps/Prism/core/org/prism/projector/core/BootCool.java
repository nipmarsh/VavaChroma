package org.prism.projector.core;

/**
 * The fans at the first start after MBOOT ran an update or a rollback (2026-12-19): MBOOT writes boot + system for
 * minutes with the light on and its own low fans, so the projector comes back at about Cw 70 / Blue 64-67
 * (.superpowers/sdd/release-prep/mboot-heat-research.md, 4b). At that start Prism holds MonitorService's fans at
 * {@link CoolDown#FAN_PERCENT} through the cool-down's own path ({@link FanHold}, HardwareGuard.holdFansAsync) from
 * the first hot reading until the projector is cool by {@link CoolDown}'s rule ({@link CoolDown#cool} on
 * {@link CoolDown#READINGS} fresh readings in a row) or {@link #MAX_MS} passed, then gives VAVA's curve back. No light
 * call, nothing on screen (the update's result notice is the only text at that start).
 * <ul>
 * <li>Which start: the root helper's status ({@code /data/chroma/ota/status}) says a state that only follows an MBOOT
 *     run ({@link #due}): {@code APPLYING} (the helper's boot step has not run yet), {@code INSTALLED},
 *     {@code ROLLED_BACK}, {@code INSTALL_FAILED}, {@code INSTALL_INCOMPLETE} or {@code ROLLBACK_INCOMPLETE}, and
 *     that line (with its file time, {@link #key}) has not been cooled for yet.</li>
 * <li>Once per start ({@link #resume}): the start's number (Settings.Global boot_count) and the hold's start time
 *     (elapsedRealtime) are kept, so a restart of Prism's process resumes the same hold with the same time limit,
 *     and a finished hold is not begun again at that start.</li>
 * <li>Already cool (three cool readings before any hot one): no fan write at all, as the cool-down.</li>
 * </ul>
 */
public final class BootCool {
    /** At most this long from the hold's first start (the user's "about 10 minutes"), kept under JobScheduler's
     *  10 minute limit for a job so the hold ends itself and gives the fans back. */
    public static final long MAX_MS = 570_000;

    public enum Step {
        /** No hot reading yet: fans untouched. */
        WAITING,
        /** Fans held at {@link CoolDown#FAN_PERCENT} (written again after each reading). */
        HOLDING,
        /** Cool: VAVA's curve back. */
        COOL,
        /** {@link #MAX_MS} passed: VAVA's curve back. */
        TIMEOUT
    }

    /** What to do at a start, from what was kept. */
    public enum Resume {
        /** A new start: begin (when {@link #due}). */
        START,
        /** The same start, hold not finished (Prism's process restarted): go on from the kept start time. */
        RESUME,
        /** The same start, hold finished: nothing. */
        SKIP
    }

    private final long startMs;
    private Step step = Step.WAITING;
    private boolean held;
    private int streak;
    private long lastReadingMs = Long.MIN_VALUE;

    public BootCool(long startMs) {
        this.startMs = startMs;
    }

    /** The status line {@code s} (file time {@code mtime}) follows an MBOOT run and was not cooled for yet
     *  ({@code cooled}: the last {@link #key} kept, or null). */
    public static boolean due(OtaStatus s, long mtime, String cooled) {
        if (s == null) return false;
        switch (s.state) {
            case APPLYING: case INSTALLED: case ROLLED_BACK: case INSTALL_FAILED: case INSTALL_INCOMPLETE:
            case ROLLBACK_INCOMPLETE:
                return !key(s, mtime).equals(cooled);
            default:
                return false;
        }
    }

    public static String key(OtaStatus s, long mtime) {
        return s.line() + "@" + mtime;
    }

    /**
     * {@code keptBoot}/{@code keptStartMs}/{@code keptDone}: what the last hold kept (-1 boot: nothing);
     * {@code boot}: this start's number (-1: unknown, then always a new start); {@code nowMs}: elapsedRealtime.
     */
    public static Resume resume(int keptBoot, long keptStartMs, boolean keptDone, int boot, long nowMs) {
        if (boot < 0 || keptBoot != boot || keptStartMs > nowMs) return Resume.START;
        return keptDone ? Resume.SKIP : Resume.RESUME;
    }

    /** One SmcService reading ({@link TemperatureReply#parse} order) at {@code nowMs}; the step after it. */
    public Step onReading(int[] t, long nowMs) {
        if (finished()) return step;
        boolean inRow = lastReadingMs != Long.MIN_VALUE && nowMs - lastReadingMs <= CoolDown.FRESH_MS;
        lastReadingMs = nowMs;
        if (CoolDown.cool(t)) {
            streak = inRow ? streak + 1 : 1;
        } else {
            streak = 0;
            if (step == Step.WAITING) {
                step = Step.HOLDING;
                held = true;
            }
        }
        return tick(nowMs);
    }

    /** The step now (also on a timer: the time limit moves without readings). */
    public Step tick(long nowMs) {
        if (finished()) return step;
        if (streak >= CoolDown.READINGS && nowMs - lastReadingMs <= CoolDown.FRESH_MS) {
            step = Step.COOL;
        } else if (nowMs - startMs >= MAX_MS) {
            step = Step.TIMEOUT;
        }
        return step;
    }

    public Step step() {
        return step;
    }

    public boolean finished() {
        return step == Step.COOL || step == Step.TIMEOUT;
    }

    /** The fans are to be held now. */
    public boolean holding() {
        return step == Step.HOLDING;
    }

    /** A hold was asked at least once (the fans are to be given back at the end). */
    public boolean held() {
        return held;
    }
}
