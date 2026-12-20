package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class WifiKeyTest {
    private static final int PSK = NetworkWifiSession.SECURITY_PSK, WEP = NetworkWifiSession.SECURITY_WEP;

    private static String rep(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }

    @Test public void pskNeedsEight() {
        assertFalse(WifiKey.valid(PSK, "1234567"));
        assertTrue(WifiKey.valid(PSK, "12345678"));
        assertFalse(WifiKey.valid(PSK, ""));
        assertFalse(WifiKey.valid(PSK, null));
    }

    @Test public void pskMax63() {
        assertTrue(WifiKey.valid(PSK, rep('a', 63)));
        assertFalse(WifiKey.valid(PSK, rep('z', 64)));
        assertTrue(WifiKey.valid(PSK, rep('f', 64)));
        assertFalse(WifiKey.valid(PSK, rep('a', 65)));
    }

    @Test public void wepLengths() {
        assertTrue(WifiKey.valid(WEP, "abcde"));
        assertTrue(WifiKey.valid(WEP, rep('x', 13)));
        assertTrue(WifiKey.valid(WEP, "0123456789"));
        assertFalse(WifiKey.valid(WEP, "abcdef"));
        assertFalse(WifiKey.valid(WEP, "zzzzzzzzzz"));
    }

    @Test public void openNeedsNothing() {
        assertTrue(WifiKey.valid(NetworkWifiSession.SECURITY_NONE, ""));
        assertTrue(WifiKey.valid(NetworkWifiSession.SECURITY_NONE, null));
    }
}
