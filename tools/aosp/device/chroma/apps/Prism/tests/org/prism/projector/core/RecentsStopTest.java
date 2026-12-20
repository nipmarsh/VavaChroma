package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.Arrays;

import org.junit.Test;

/** Recents never force-stops protected apps: task removal only. */
public class RecentsStopTest {
    @Test public void ordinaryUserAppIsStopped() {
        assertTrue(RecentsStop.mayForceStop("com.netflix.ninja", true, false, 10057));
        assertTrue(RecentsStop.mayForceStop("com.spocky.projengmenu", true, false, 10100));
    }

    @Test public void persistentNeverStopped() {
        assertFalse(RecentsStop.mayForceStop("com.example.app", true, true, 10057));
    }

    @Test public void systemUidNeverStopped() {
        assertFalse(RecentsStop.mayForceStop("com.example.app", true, false, 1000));
        assertFalse(RecentsStop.mayForceStop("com.example.app", true, false, 9999));
        assertTrue(RecentsStop.mayForceStop("com.example.app", true, false, 10000));
    }

    @Test public void unknownNeverStopped() {
        assertFalse(RecentsStop.mayForceStop("com.example.app", false, false, 10057));
        assertFalse(RecentsStop.mayForceStop(null, true, false, 10057));
        assertFalse(RecentsStop.mayForceStop("", true, false, 10057));
    }

    @Test public void denyListNeverStopped() {
        for (String p : new String[] {"com.mediatek.wwtv.tvcenter", "com.smc.gf.bootwizard", "com.smc.anything",
                "com.zeasn.avsself", "com.zeasn.avstv", "com.mediatek.tvinputservice", "com.ecloud.eshare.server",
                "com.ecloud.eairplay", "org.prism.projector"}) {
            assertFalse(p, RecentsStop.mayForceStop(p, true, false, 10057));
            assertTrue(p, RecentsStop.isProtected(p));
        }
    }

    @Test public void prefixesAreWholeSegments() {
        assertFalse(RecentsStop.isProtected("com.smcx.app"));
        assertFalse(RecentsStop.isProtected("com.ecloudy.app"));
        assertFalse(RecentsStop.isProtected("org.prism.projector.other"));
    }

    @Test public void denyListPinned() {
        assertEquals(Arrays.asList("com.mediatek.wwtv.tvcenter", "com.smc.", "com.zeasn.", "com.mediatek.", "com.ecloud."),
                Arrays.asList(RecentsStop.PROTECTED));
        assertEquals(10000, RecentsStop.FIRST_APPLICATION_UID);
    }
}
