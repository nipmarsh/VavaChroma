package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** The helper's progress file ({@code /data/chroma/ota/progress}: "<stage|apply> <bytes checked> <bytes in all>"). */
public class OtaProgressTest {
    @Test
    public void parsesBothPhases() {
        OtaProgress p = OtaProgress.parse("apply 50 200\n");
        assertEquals("apply", p.phase);
        assertEquals(50, p.done);
        assertEquals(200, p.total);
        assertEquals(25, p.percent());
        assertEquals(1, OtaProgress.parse("stage 1 100").percent());
        assertEquals(0, OtaProgress.parse("stage 0 5717205504").percent());
        assertEquals(70, OtaProgress.parse("stage 4002043904 5717205504").percent());
    }

    @Test
    public void neverShowsAHundredBeforeTheHelperEnds() {
        assertEquals(99, OtaProgress.parse("apply 200 200").percent());
        assertEquals(99, OtaProgress.parse("apply 199 200").percent());
    }

    @Test
    public void anythingElseIsNoProgress() {
        for (String s : new String[] {null, "", "\n", "apply", "apply 1", "apply 1 2 3", "copy 1 2", "apply -1 2",
                "apply 3 2", "apply 1 0", "apply 0 0", "apply x 2", "apply 1 1234567890123456789", "Apply 1 2",
                "apply  1 2", "apply 1 2\napply 1 2\n"}) {
            assertNull(s, OtaProgress.parse(s));
        }
    }

    @Test
    public void percentOfOnePhaseOnly() {
        OtaProgress p = OtaProgress.parse("stage 30 100");
        assertEquals(30, OtaProgress.percent(p, "stage"));
        assertEquals(0, OtaProgress.percent(p, "apply"));     // a stale stage line while apply starts: from 0
        assertEquals(0, OtaProgress.percent(null, "apply"));
    }
}
