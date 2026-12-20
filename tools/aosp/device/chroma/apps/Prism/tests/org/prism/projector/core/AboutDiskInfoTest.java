package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AboutDiskInfoTest {
    @Test
    public void anglesAreWholeDegreesOfTheTotal() {
        AboutDiskInfo d = new AboutDiskInfo(25, 50, 25);
        assertEquals(90f, d.systemAngle, 0f);
        assertEquals(180f, d.usedAngle, 0f);
    }

    @Test
    public void emptyOrNegativeSizesDrawNothing() {
        assertFalse(new AboutDiskInfo(0, 0, 0).animates());
        assertFalse(new AboutDiskInfo(-1, 5, 5).animates());
    }

    @Test
    public void animationFillsSystemThenUsedInFiveDegreeSteps() {
        AboutDiskInfo d = new AboutDiskInfo(10, 20, 70);          // 36 and 72 degrees
        AboutDiskInfo.Frame f = new AboutDiskInfo.Frame();
        int steps = 0;
        boolean more = true;
        while (more) {
            more = d.step(f);
            steps++;
            assertTrue(steps < 100);
            if (f.system < d.systemAngle) {
                assertEquals(0f, f.used, 0f);          // the used wedge starts only after the system wedge is full
            }
        }
        assertEquals(36f, f.system, 0f);
        assertEquals(72f, f.used, 0f);
        assertEquals(22, steps);       // 7 steps to 35, the 8th clamps to 36 and starts the used wedge, whose 22nd clamps to 72
    }

    @Test
    public void usedWedgeStartsWhereTheSystemWedgeEnds() {
        assertEquals(300f, AboutDiskInfo.usedStart(0f), 0f);
        assertEquals(330f, AboutDiskInfo.usedStart(30f), 0f);
        assertEquals(0f, AboutDiskInfo.usedStart(60f), 0f);        // 60 + 300 = 360 -> 60 - 60
        assertEquals(100f, AboutDiskInfo.usedStart(160f), 0f);
    }
}
