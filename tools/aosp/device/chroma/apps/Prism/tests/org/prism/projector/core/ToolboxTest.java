package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ToolboxTest {
    @Test
    public void requestHoldsTheWordAndOneLineFeed() {
        assertArrayEquals("netadb-on\n".getBytes(StandardCharsets.US_ASCII), Toolbox.content(Toolbox.NETADB_ON));
        assertArrayEquals("netadb-off\n".getBytes(StandardCharsets.US_ASCII), Toolbox.content(Toolbox.NETADB_OFF));
        assertTrue(Toolbox.content(Toolbox.NETADB_OFF).length <= 16);     // the helper refuses more than 16 bytes
    }

    @Test
    public void otherWordsAreNoRequest() {
        for (String w : new String[] {null, "", "idle", "netadb on", "netadb-on\n", "NETADB-ON", "report", "stage"}) {
            assertFalse(w, Toolbox.valid(w));
            assertNull(w, Toolbox.content(w));
        }
    }

    @Test
    public void doorbellAndFolderMatchTheHelper() {
        // chroma-probe.rc: on property:sys.chroma.tool=netadb-on / netadb-off; chroma-probe.sh TOOL=/data/chroma/tool
        assertEquals("sys.chroma.tool", Toolbox.PROP);
        assertEquals("/data/chroma/tool/in", Toolbox.DIR);
        assertEquals("REQUEST", Toolbox.FILE);
        assertEquals("service.adb.tcp.port", Toolbox.PORT_PROP);
        assertFalse(Toolbox.PORT_PROP.startsWith("persist."));
    }

    @Test
    public void testBuildsAreAlwaysOn() {
        assertEquals(Toolbox.Net.TEST, Toolbox.net(true, "", "stopped"));
        assertEquals(Toolbox.Net.TEST, Toolbox.net(true, "5555", "running"));
    }

    @Test
    public void releaseOnOnlyWithOurPortAndARunningDaemon() {
        assertEquals(Toolbox.Net.ON, Toolbox.net(false, "5555", "running"));
        assertEquals(Toolbox.Net.ON, Toolbox.net(false, " 5555\n", "running\n"));
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, "", "running"));        // daemon on USB only (or default)
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, null, null));
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, "5555", "stopped"));
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, "5555", "restarting"));
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, "5556", "running"));
        assertEquals(Toolbox.Net.OFF, Toolbox.net(false, "-1", "running"));
    }

    @Test
    public void networkRowClicks() {
        assertEquals(Toolbox.NetAction.NOTHING, Toolbox.netClick(Toolbox.Net.TEST, false));
        assertEquals(Toolbox.NetAction.CONFIRM_ON, Toolbox.netClick(Toolbox.Net.OFF, false));
        assertEquals(Toolbox.NetAction.TURN_OFF, Toolbox.netClick(Toolbox.Net.ON, false));
        assertEquals(Toolbox.NetAction.NOTHING, Toolbox.netClick(Toolbox.Net.OFF, true));
        assertEquals(Toolbox.NetAction.NOTHING, Toolbox.netClick(Toolbox.Net.ON, true));
    }

    @Test
    public void developerRowClicks() {
        assertEquals(Toolbox.DevAction.CONFIRM, Toolbox.devClick(false));
        assertEquals(Toolbox.DevAction.OPEN, Toolbox.devClick(true));
        assertTrue(Toolbox.devOn(1));
        assertFalse(Toolbox.devOn(0));
        assertFalse(Toolbox.devOn(2));
        assertFalse(Toolbox.devOn(-1));
    }

    @Test
    public void waitAfterTurnOn() {
        assertEquals(Toolbox.Wait.ON, Toolbox.afterOn(Toolbox.Net.ON, 0));
        assertEquals(Toolbox.Wait.ON, Toolbox.afterOn(Toolbox.Net.ON, 60000));
        assertEquals(Toolbox.Wait.WAIT, Toolbox.afterOn(Toolbox.Net.OFF, 0));
        assertEquals(Toolbox.Wait.WAIT, Toolbox.afterOn(Toolbox.Net.OFF, Toolbox.LIMIT_MS - 1));
        assertEquals(Toolbox.Wait.FAILED, Toolbox.afterOn(Toolbox.Net.OFF, Toolbox.LIMIT_MS));
        assertEquals(2000, Toolbox.POLL_MS);
        assertEquals(10000, Toolbox.LIMIT_MS);
    }

    private static List<String[]> ifs(String... pairs) {
        List<String[]> l = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) l.add(new String[] {pairs[i], pairs[i + 1]});
        return l;
    }

    @Test
    public void addressEthernetFirstThenWifi() {
        assertEquals("192.168.1.20", Toolbox.pickAddress(ifs("lo", "127.0.0.1", "wlan0", "192.168.1.30",
                "eth0", "192.168.1.20")));
        assertEquals("192.168.1.30", Toolbox.pickAddress(ifs("lo", "127.0.0.1", "wlan0", "192.168.1.30")));
        assertEquals("10.0.0.5", Toolbox.pickAddress(ifs("lo", "127.0.0.1", "p2p0", "10.0.0.5")));
    }

    @Test
    public void noUsableAddress() {
        assertNull(Toolbox.pickAddress(ifs()));
        assertNull(Toolbox.pickAddress(ifs("lo", "127.0.0.1", "eth0", "169.254.3.4", "wlan0", "0.0.0.0")));
        assertNull(Toolbox.pickAddress(ifs("eth0", "fe80::1", "wlan0", "999.1.1.1", "x", null)));
        assertNull(Toolbox.pickAddress(Arrays.asList(null, new String[] {"eth0"})));
    }

    @Test
    public void addressText() {
        assertEquals("192.168.1.20:5555", Toolbox.address("192.168.1.20"));
        assertNull(Toolbox.address(null));
        assertNull(Toolbox.address("127.0.0.1"));
    }

    @Test
    public void ipRowText() {
        assertEquals("192.168.1.176", Toolbox.shownIp("192.168.1.176"));    // no port: the row is the address
        assertNull(Toolbox.shownIp(null));                                  // "Not connected"
        assertNull(Toolbox.shownIp("127.0.0.1"));
        assertNull(Toolbox.shownIp("0.0.0.0"));
    }
}
