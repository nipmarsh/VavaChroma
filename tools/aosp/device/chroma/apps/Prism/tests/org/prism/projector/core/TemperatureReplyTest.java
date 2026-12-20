package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The AT+Temperature? reply as SmcService sends it to every event client (event what=0, a BinderString), e.g.
 * {@code AT+Temperature#NtcCw1:65,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:42}
 * (logcat of the projector, 2026-12-13). Fields in any order; parse gives VAVA's order
 * {cw, dmd, red, green, blue, env} (MonitorService.decodeTemperature). Missing or unparsable: negative.
 */
public class TemperatureReplyTest {
    private static final int X = TemperatureReply.INVALID;

    @Test
    public void normalReplyInVavaOrder() {
        assertArrayEquals(new int[] {65, 42, 34, 38, 59, 22}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:65,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:42"));
    }

    @Test
    public void lineEndAndSpacesIgnored() {
        assertArrayEquals(new int[] {65, 42, 34, 38, 59, 22}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:65, NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:42\r\n"));
    }

    @Test
    public void sensorErrorStaysMinus99() {
        assertArrayEquals(new int[] {-99, -99, 34, 38, 59, 22}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:-99,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:-99"));
    }

    @Test
    public void dmdKeepsAllDigits() {
        // VAVA keeps only 2 characters of NtcDmd1 (100 -> "10"); we keep the true value, which can only lock sooner.
        assertArrayEquals(new int[] {65, 100, 34, 38, 59, 22}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:65,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:100"));
    }

    @Test
    public void decimalsAreCutToWholeDegrees() {
        assertArrayEquals(new int[] {65, 42, 34, 38, 59, 22}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:65.7,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22.0,NtcDmd1:42.5"));
    }

    @Test
    public void missingFieldIsNegative() {
        int[] t = TemperatureReply.parse(
                "AT+Temperature#NtcCw1:65,NtcBlueLaser1:59,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:42");
        assertArrayEquals(new int[] {65, 42, X, 38, 59, 22}, t);
        assertTrue(t[2] < 0);
    }

    @Test
    public void emptyBodyIsAllNegative() {
        assertArrayEquals(new int[] {X, X, X, X, X, X}, TemperatureReply.parse("AT+Temperature#"));
        assertArrayEquals(new int[] {X, X, X, X, X, X}, TemperatureReply.parse("AT+Temperature"));
    }

    @Test
    public void garbageValuesAreNegative() {
        assertArrayEquals(new int[] {X, X, X, X, X, X}, TemperatureReply.parse(
                "AT+Temperature#NtcCw1:abc,NtcBlueLaser1:,NtcRedLaser1:3x4,NtcGreenLaser1:--3,NtcEnv1,NtcDmd1:+"));
        assertArrayEquals(new int[] {X, X, X, X, X, 22}, TemperatureReply.parse(
                "AT+Temperature#%%%,,::,NtcEnv1:22,NtcCw1:99999999999"));
    }

    @Test
    public void invalidIsNegative() {
        assertTrue(TemperatureReply.INVALID < 0);
    }

    @Test
    public void otherRepliesAreNotTemperatures() {
        assertNull(TemperatureReply.parse(null));
        assertNull(TemperatureReply.parse(""));
        assertNull(TemperatureReply.parse("garbage"));
        assertNull(TemperatureReply.parse("AT+Version#V1.0.3"));
        assertNull(TemperatureReply.parse("AT+TemperatureX#NtcCw1:65"));
        assertFalse(TemperatureReply.isTemperatureReply("AT+GetCurrent#R:340"));
        assertTrue(TemperatureReply.isTemperatureReply("AT+Temperature#NtcCw1:65"));
    }
}
