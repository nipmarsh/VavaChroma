package org.prism.projector.core;

/**
 * Holding one of MonitorService's fans at {@link CoolDown#FAN_PERCENT} during the cool-down, and giving it back.
 * <p>Decided from VAVA's own fan curve ({@link VavaFanCurve#percent}, followed from the temperatures), never from the
 * fan service's read: IFanService.getFanSpeed answers RPM (about 1500-1600 at VAVA's 50 %) while setFanSpeed takes
 * a percent, so a read compared with the hold value always looked "faster" and nothing was ever written (device 2026-12-18).
 * MonitorService writes a fan only when its level changes (or once on a sensor error: 100 %), so a value written
 * through the same IFanService.setFanSpeed stays until then; the hold writes again on each pass.
 * <ul>
 * <li>{@link #hold}: VAVA's percent known and below the hold value (100 since 2026-12-19: also over VAVA's 75 and
 *     90) → write the hold value (every pass); VAVA asks as much (100), or unknown (no reading yet, a sensor error: VAVA's error mode is 100) →
 *     nothing written, VAVA's own value stands, a fan is never lowered;</li>
 * <li>{@link #release} (the cool-down ended without a restart): VAVA's percent for the latest readings, only if the
 *     hold wrote at least once and that percent is known (never on a sensor error: VAVA's 100 is left alone).</li>
 * </ul>
 */
public final class FanHold {
    public final int fan;
    private boolean wrote;

    public FanHold(int fan) {
        this.fan = fan;
    }

    /** The value to write now when VAVA's curve asks {@code vava} percent on this fan (-1: unknown); -1 for none. */
    public int hold(int vava) {
        if (vava < 0 || vava >= CoolDown.FAN_PERCENT) return -1;
        wrote = true;
        return CoolDown.FAN_PERCENT;
    }

    /** The value to write when the cool-down ends without a restart, VAVA asking {@code vava} (-1: unknown). */
    public int release(int vava) {
        if (!wrote || vava < 1 || vava > 100) return -1;
        return vava;
    }

    /** A hold value was written at least once. */
    public boolean wrote() {
        return wrote;
    }
}
