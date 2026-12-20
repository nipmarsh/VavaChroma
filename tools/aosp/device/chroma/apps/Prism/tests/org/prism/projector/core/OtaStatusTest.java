package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public class OtaStatusTest {
    @Test
    public void parsesEachState() {
        OtaStatus s = OtaStatus.parse("STAGED 3 1.2.0\n");
        assertEquals(OtaStatus.State.STAGED, s.state);
        assertEquals(3, s.serial);
        assertEquals("1.2.0", s.detail);
        assertEquals(OtaStatus.State.APPLYING, OtaStatus.parse("APPLYING 3 1.2.0").state);
        assertEquals(OtaStatus.State.INSTALLED, OtaStatus.parse("INSTALLED 3 1.2.0").state);
        assertEquals("1.2.0", OtaStatus.parse("INSTALLED 3 1.2.0").detail);
        assertEquals(OtaStatus.State.STAGING, OtaStatus.parse("STAGING 3").state);
        assertEquals("", OtaStatus.parse("STAGING 3").detail);
        assertEquals(OtaStatus.State.ROLLED_BACK, OtaStatus.parse("ROLLED_BACK 3").state);
        assertEquals(OtaStatus.State.INSTALL_FAILED, OtaStatus.parse("INSTALL_FAILED 3").state);
        assertEquals(OtaStatus.State.VERIFY_FAILED, OtaStatus.parse("VERIFY_FAILED 3").state);
        assertEquals(OtaStatus.State.NOT_NEWER, OtaStatus.parse("NOT_NEWER 2").state);
        assertEquals(OtaStatus.State.NO_SPACE, OtaStatus.parse("NO_SPACE 3 1024").state);
        OtaStatus r = OtaStatus.parse("REFUSED 3 fallback\r\n");
        assertEquals(OtaStatus.State.REFUSED, r.state);
        assertEquals("fallback", r.detail);
        assertEquals(OtaStatus.State.IDLE, OtaStatus.parse("IDLE").state);
        assertEquals(OtaStatus.State.IDLE, OtaStatus.parse("IDLE 0").state);
        assertEquals("STAGED 3 1.2.0", OtaStatus.parse("STAGED 3 1.2.0").line());
        for (OtaStatus.State st : OtaStatus.State.values()) {
            String line = st.name() + " 7" + (st == OtaStatus.State.NO_SPACE ? " 5" : "");
            assertEquals(line, st, OtaStatus.parse(line).state);
        }
    }

    @Test
    public void garbageIsIdle() {
        assertSame(OtaStatus.IDLE, OtaStatus.parse(null));
        assertSame(OtaStatus.IDLE, OtaStatus.parse(""));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("\n"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("staged 3 1.2.0"));       // states are upper case
        assertSame(OtaStatus.IDLE, OtaStatus.parse("BOOM 3"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("INSTALL_DONE 3 1.2.0"));   // a word this build does not know
        assertSame(OtaStatus.IDLE, OtaStatus.parse("STAGED"));               // a non-idle state needs its serial
        assertSame(OtaStatus.IDLE, OtaStatus.parse("STAGED x 1.2.0"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("STAGED -3 1.2.0"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse(" STAGED 3 1.2.0"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("STAGED  3 1.2.0"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("STAGED 99999999999 1.2.0"));
        StringBuilder b = new StringBuilder("STAGED 3 ");
        while (b.length() <= OtaStatus.LINE_MAX) b.append('9');
        assertSame(OtaStatus.IDLE, OtaStatus.parse(b.toString()));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("\u0000\u0001"));
    }

    @Test
    public void noSpaceDetailIsBytes() {
        OtaStatus s = OtaStatus.parse("NO_SPACE 3 2171715469");
        assertEquals(OtaStatus.State.NO_SPACE, s.state);
        assertEquals(2_171_715_469L, s.missingBytes());
        assertEquals(-1, OtaStatus.parse("STAGED 3 1.2.0").missingBytes());
        // without a byte count the screen could not say how much to free: read as IDLE
        assertSame(OtaStatus.IDLE, OtaStatus.parse("NO_SPACE 3"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("NO_SPACE 3 lots"));
        assertSame(OtaStatus.IDLE, OtaStatus.parse("NO_SPACE 3 -5"));
    }

    @Test
    public void installIncompleteIsRead() {
        // helper fix wave (review I2): the apply script stopped part way; marker start|boot|system|none
        OtaStatus s = OtaStatus.parse("INSTALL_INCOMPLETE 7 boot\n");
        assertEquals(OtaStatus.State.INSTALL_INCOMPLETE, s.state);
        assertEquals(7, s.serial);
        assertEquals("boot", s.detail);
        assertEquals("INSTALL_INCOMPLETE 7 boot", s.line());
        assertSame(OtaStatus.IDLE, OtaStatus.parse("INSTALL_INCOMPLETE"));
    }

    @Test
    public void rollbackIncompleteIsRead() {
        OtaStatus s = OtaStatus.parse("ROLLBACK_INCOMPLETE 7 system\n");
        assertEquals(OtaStatus.State.ROLLBACK_INCOMPLETE, s.state);
        assertEquals(7, s.serial);
        assertEquals("system", s.detail);
    }

    @Test
    public void resultsAreTheFinishedStates() {
        for (OtaStatus.State st : OtaStatus.State.values()) {
            OtaStatus s = OtaStatus.parse(st.name() + " 3" + (st == OtaStatus.State.NO_SPACE ? " 9" : ""));
            boolean result = st != OtaStatus.State.IDLE && st != OtaStatus.State.STAGING
                    && st != OtaStatus.State.STAGED && st != OtaStatus.State.APPLYING
                    && st != OtaStatus.State.INSTALL_INCOMPLETE && st != OtaStatus.State.ROLLBACK_INCOMPLETE;   // arming kept: never hidden as "seen"
            org.junit.Assert.assertEquals(st.name(), result, s.isResult());
        }
    }

    @Test
    public void serialCoversTheManifestRange() {
        // final review M9: the helper's range, 1..999999999 (0 = nothing staged); the stricter bound wins
        org.junit.Assert.assertEquals(999_999_999, OtaStatus.parse("STAGED 999999999 9.0").serial);
        org.junit.Assert.assertEquals(OtaStatus.State.STAGED, OtaStatus.parse("STAGED 999999999 9.0").state);
        org.junit.Assert.assertEquals(0, OtaStatus.parse("REFUSED 0 pending").serial);
        org.junit.Assert.assertEquals(OtaStatus.IDLE, OtaStatus.parse("STAGED 1000000000 9.0"));
        org.junit.Assert.assertEquals(OtaStatus.IDLE, OtaStatus.parse("INSTALLED 2147483647 9.9"));
        org.junit.Assert.assertEquals(OtaStatus.IDLE, OtaStatus.parse("INSTALLED 2147483648 9.9"));
        org.junit.Assert.assertEquals(OtaStatus.IDLE, OtaStatus.parse("INSTALLED 99999999999 9.9"));
        org.junit.Assert.assertEquals(OtaStatus.IDLE, OtaStatus.parse("INSTALLED -1 9.9"));
    }
}
