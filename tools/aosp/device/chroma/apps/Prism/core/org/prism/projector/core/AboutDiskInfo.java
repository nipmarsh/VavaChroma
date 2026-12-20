package org.prism.projector.core;

/**
 * The disk graphic of About > Diskinfo (VAVA's SectorView): the two angles of the pie and the steps of its fill
 * animation. The white wedge is the system's share, the teal wedge follows it and is the used share; the rest of the
 * disc is the free space.
 */
public final class AboutDiskInfo {
    /** Where the pie starts, in degrees as Canvas.drawArc counts them (0 = 3 o'clock, clockwise): 300 is 1 o'clock. */
    public static final float START = 300f;
    /** Degrees added every 10 ms by the animation. */
    public static final float STEP = 5f;
    public static final long STEP_MS = 10;

    /** End angle of the system wedge and of the used wedge, as whole degrees (VAVA casts to int). */
    public final float systemAngle;
    public final float usedAngle;

    public AboutDiskInfo(long system, long used, long free) {
        long total = system + used + free;
        if (total <= 0 || system < 0 || used < 0 || free < 0) {
            systemAngle = 0f;
            usedAngle = 0f;
        } else {
            systemAngle = (int) ((float) system / (float) total * 360f);
            usedAngle = (int) ((float) used / (float) total * 360f);
        }
    }

    /** The animation state: the angles drawn so far. */
    public static final class Frame {
        public float system;
        public float used;
    }

    /** One 10 ms step of VAVA's animation; returns true while more steps are needed. */
    public boolean step(Frame f) {
        f.system += STEP;
        if (f.system > systemAngle) {
            f.system = systemAngle;
            f.used += STEP;
            if (f.used > usedAngle) {
                f.used = usedAngle;
            }
        }
        return !(f.system == systemAngle && f.used == usedAngle);
    }

    /** Start angle of the used wedge: it begins where the system wedge ends. */
    public static float usedStart(float systemDrawn) {
        return systemDrawn + START >= 360f ? systemDrawn - 60f : systemDrawn + START;
    }

    /** The animation does nothing when the system wedge is empty (VAVA returns at once). */
    public boolean animates() {
        return systemAngle != 0f;
    }
}
