package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import org.prism.projector.core.NetworkWifiSession.Active;
import org.prism.projector.core.NetworkWifiSession.ApState;
import org.prism.projector.core.NetworkWifiSession.Click;
import org.prism.projector.core.NetworkWifiSession.Disabled;
import org.prism.projector.core.NetworkWifiSession.Field;
import org.prism.projector.core.NetworkWifiSession.RowState;

public class NetworkWifiSessionTest {
    @Test
    public void panelOnWifi() {
        RowState w = NetworkWifiSession.wifiRow(Active.WIFI), e = NetworkWifiSession.wiredRow(Active.WIFI);
        assertTrue(w.selectable);
        assertEquals(Boolean.TRUE, w.connected);
        assertTrue(w.point);
        assertFalse(e.selectable);
        assertNull(e.connected);
        assertEquals(0, NetworkWifiSession.firstFocus(Active.WIFI));
    }

    @Test
    public void panelOnEthernet() {
        RowState w = NetworkWifiSession.wifiRow(Active.ETHERNET), e = NetworkWifiSession.wiredRow(Active.ETHERNET);
        assertFalse(w.selectable);
        assertEquals(Boolean.FALSE, w.connected);
        assertFalse(w.point);
        assertTrue(e.selectable);
        assertEquals(Boolean.TRUE, e.connected);
        assertEquals(1, NetworkWifiSession.firstFocus(Active.ETHERNET));
    }

    @Test
    public void panelWithoutNetwork() {
        RowState w = NetworkWifiSession.wifiRow(Active.NONE);
        assertTrue(w.selectable);
        assertEquals(Boolean.FALSE, w.connected);
        assertFalse(NetworkWifiSession.wiredRow(Active.NONE).selectable);
        assertEquals(Boolean.FALSE, NetworkWifiSession.wifiRow(Active.OTHER).connected);
    }

    @Test
    public void screensCloseWhenTheOtherKindTakesOver() {
        assertTrue(NetworkWifiSession.closeOnChange(Active.WIFI, Active.ETHERNET));
        assertFalse(NetworkWifiSession.closeOnChange(Active.WIFI, Active.NONE));
        assertFalse(NetworkWifiSession.closeOnChange(Active.WIFI, Active.WIFI));
        assertTrue(NetworkWifiSession.closeOnChange(Active.ETHERNET, Active.WIFI));
        assertFalse(NetworkWifiSession.closeOnChange(Active.ETHERNET, Active.ETHERNET));
        assertFalse(NetworkWifiSession.closeOnChange(Active.ETHERNET, Active.NONE));
    }

    @Test
    public void switchReadsOnOpenAndUndoes() {
        NetworkWifiSession s = new NetworkWifiSession();
        s.open(true);
        assertNull(s.undo());
        assertFalse(s.toggle());
        assertEquals(Boolean.TRUE, s.undo());
        assertTrue(s.isEnabled());
        assertNull(s.undo());
        s.toggle();
        s.toggle();
        assertNull(s.undo());          // back where it was opened: nothing to write
    }

    @Test
    public void securityAndIcon() {
        assertEquals(NetworkWifiSession.SECURITY_PSK, NetworkWifiSession.security("[WPA2-PSK-CCMP][ESS]"));
        assertEquals(NetworkWifiSession.SECURITY_SAE, NetworkWifiSession.security("[RSN-SAE-CCMP][ESS]"));
        assertEquals(NetworkWifiSession.SECURITY_WEP, NetworkWifiSession.security("[WEP][ESS]"));
        assertEquals(NetworkWifiSession.SECURITY_EAP, NetworkWifiSession.security("[WPA2-EAP-CCMP][ESS]"));
        assertEquals(NetworkWifiSession.SECURITY_NONE, NetworkWifiSession.security("[ESS]"));
        assertTrue(NetworkWifiSession.openIcon(" [ESS] "));
        assertFalse(NetworkWifiSession.openIcon("[ESS][WPS]"));
        assertFalse(NetworkWifiSession.openIcon(null));
    }

    @Test
    public void apStates() {
        assertEquals(ApState.CONNECTED, NetworkWifiSession.apState(true, true, true, Disabled.NO));
        assertEquals(ApState.CONNECTING, NetworkWifiSession.apState(true, false, true, Disabled.NO));
        assertEquals(ApState.SAVED, NetworkWifiSession.apState(false, false, true, Disabled.NO));
        assertEquals(ApState.NONE, NetworkWifiSession.apState(false, false, false, Disabled.NO));
        assertEquals(ApState.CONNECT_FAILED, NetworkWifiSession.apState(false, false, true, Disabled.WRONG_PASSWORD));
        assertEquals(ApState.CONNECTION_EXCEPTION, NetworkWifiSession.apState(false, false, true, Disabled.AUTHENTICATION));
        assertEquals(ApState.SAVED, NetworkWifiSession.apState(false, false, true, Disabled.OTHER));
    }

    @Test
    public void clicks() {
        assertEquals(Click.DETAILS, NetworkWifiSession.click(true, true, NetworkWifiSession.SECURITY_PSK));
        assertEquals(Click.CONFIRM_SAVED, NetworkWifiSession.click(false, true, NetworkWifiSession.SECURITY_PSK));
        assertEquals(Click.CONNECT_OPEN, NetworkWifiSession.click(false, false, NetworkWifiSession.SECURITY_NONE));
        assertEquals(Click.PASSWORD, NetworkWifiSession.click(false, false, NetworkWifiSession.SECURITY_WEP));
    }

    @Test
    public void orderAndFilter() {
        List<NetworkWifiSession.Ap> o = NetworkWifiSession.order(Arrays.asList(
                new NetworkWifiSession.Ap("b", 3, false, false),
                new NetworkWifiSession.Ap("a", 3, false, false),
                new NetworkWifiSession.Ap("weak", 0, false, true),
                new NetworkWifiSession.Ap("", 4, false, false),
                new NetworkWifiSession.Ap("saved", 1, false, true),
                new NetworkWifiSession.Ap("strong", 4, false, false),
                new NetworkWifiSession.Ap("home", 2, true, true)));
        StringBuilder s = new StringBuilder();
        for (NetworkWifiSession.Ap a : o) s.append(a.ssid).append(',');
        assertEquals("home,saved,strong,a,b,", s.toString());
    }

    @Test
    public void passwordRules() {
        assertFalse(NetworkWifiSession.confirmAccepts("12345"));
        assertTrue(NetworkWifiSession.confirmAccepts("123456"));
        assertNull(NetworkWifiSession.key(NetworkWifiSession.SECURITY_PSK, "1234567"));
        assertEquals("\"12345678\"", NetworkWifiSession.key(NetworkWifiSession.SECURITY_PSK, "12345678").value);
        String hex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assertEquals(hex, NetworkWifiSession.key(NetworkWifiSession.SECURITY_PSK, hex).value);
        assertEquals(Field.PRE_SHARED_KEY, NetworkWifiSession.key(NetworkWifiSession.SECURITY_SAE, "1234567").field);
        assertEquals("0123456789", NetworkWifiSession.key(NetworkWifiSession.SECURITY_WEP, "0123456789").value);
        assertEquals(Field.WEP_KEY0, NetworkWifiSession.key(NetworkWifiSession.SECURITY_WEP, "0123456789").field);
        assertEquals("\"abcde\"", NetworkWifiSession.key(NetworkWifiSession.SECURITY_WEP, "abcde").value);
        assertNull(NetworkWifiSession.key(NetworkWifiSession.SECURITY_WEP, "abcdefghij"));
        assertNull(NetworkWifiSession.key(NetworkWifiSession.SECURITY_WEP, "abcdefg"));
    }

    @Test
    public void unquote() {
        assertEquals("home", NetworkWifiSession.unquote("\"home\""));
        assertEquals("<unknown ssid>", NetworkWifiSession.unquote("<unknown ssid>"));
        assertNull(NetworkWifiSession.unquote(null));
    }
}
