package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The projector's own second restart after an update: once per install, and the notice at the start after it. */
public class OtaFinishTest {
    private static OtaStatus st(String line) {
        return OtaStatus.parse(line);
    }

    @Test
    public void installedIsDueOnce() {
        OtaStatus s = st("INSTALLED 7 2.0.2");
        assertTrue(OtaFinish.due(s, 100, null, true));
        assertFalse(OtaFinish.due(s, 100, OtaFinish.key(s, 100), true));      // never a restart loop
        assertTrue(OtaFinish.due(s, 200, OtaFinish.key(s, 100), true));       // installed again later
        assertTrue(OtaFinish.due(st("INSTALLED 8 2.0.3"), 100, OtaFinish.key(s, 100), true));
    }

    @Test
    public void notInStandby() {
        assertFalse(OtaFinish.due(st("INSTALLED 7 2.0.2"), 100, null, false));
    }

    @Test
    public void nothingElseIsDue() {
        assertFalse(OtaFinish.due(null, 0, null, true));
        for (String l : new String[] {"IDLE", "STAGED 7 2.0.2", "STAGING 7", "APPLYING 7 2.0.2", "ROLLED_BACK 7",
                "INSTALL_FAILED 7", "INSTALL_INCOMPLETE 7 system", "ROLLBACK_INCOMPLETE 7 boot", "REFUSED 7 pending"}) {
            assertFalse(l, OtaFinish.due(st(l), 100, null, true));
        }
    }

    @Test
    public void noticeAtTheStartAfterIt() {
        assertEquals("2.0.2", OtaFinish.updatedTo(st("IDLE"), "2.0.2", "2.0.2"));
        assertNull(OtaFinish.updatedTo(st("IDLE"), null, "2.0.2"));
        assertNull(OtaFinish.updatedTo(st("IDLE"), "2.0.2", "2.0.1"));               // gone back meanwhile
        assertNull(OtaFinish.updatedTo(st("ROLLED_BACK 7"), "2.0.2", "2.0.2"));
        assertNull(OtaFinish.updatedTo(st("INSTALLED 7 2.0.2"), "2.0.2", "2.0.2"));  // not the second start yet
    }
}
