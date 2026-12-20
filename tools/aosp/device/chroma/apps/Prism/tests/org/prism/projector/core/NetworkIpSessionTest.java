package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class NetworkIpSessionTest {
    private static Map<String, String> live() {
        Map<String, String> m = new HashMap<>();
        m.put(NetworkIpSession.IP, "192.168.1.23");
        m.put(NetworkIpSession.MASK, "255.255.255.0");
        m.put(NetworkIpSession.DNS, "192.168.1.1");
        m.put(NetworkIpSession.GATEWAY, "192.168.1.1");
        return m;
    }

    @Test
    public void openReadsAndWritesNothing() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        assertFalse(s.isSwitchOn());
        assertFalse(s.canSave());
        assertEquals("192.168.1.23", s.value(NetworkIpSession.IP));
        assertEquals(NetworkIpSession.Write.NONE, s.save().write);
        assertEquals(NetworkIpSession.Write.NONE, s.undo(false));
    }

    @Test
    public void openClampsMissingAndBadValues() {
        Map<String, String> m = live();
        m.put(NetworkIpSession.DNS, "fe80::1");
        m.remove(NetworkIpSession.GATEWAY);
        NetworkIpSession s = new NetworkIpSession();
        s.open(true, m);
        assertTrue(s.isSwitchOn());
        assertEquals("0.0.0.0", s.value(NetworkIpSession.DNS));
        assertEquals("0.0.0.0", s.value(NetworkIpSession.GATEWAY));
    }

    @Test
    public void switchOnOnlyStages() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        assertTrue(s.isSwitchOn());
        assertTrue(s.isWaiting());
        assertFalse(s.canSave());
        assertEquals(NetworkIpSession.Write.NONE, s.save().write);
    }

    @Test
    public void switchOffSavesDhcpAtOnce() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(true, live());
        assertEquals(NetworkIpSession.Write.DHCP, s.switchOff());
        assertFalse(s.isSwitchOn());
        assertFalse(s.canSave());
    }

    @Test
    public void changedStepEnablesSaveUnchangedDisables() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        s.finishSteps();
        assertFalse(s.canSave());
        s.put(NetworkIpSession.IP, "192.168.1.50");
        s.finishSteps();
        assertTrue(s.canSave());
        assertTrue(s.isConfigFinish());
        // VAVA's own rule: a second pass with no change turns Save off again (the saved state moved on)
        s.finishSteps();
        assertFalse(s.canSave());
    }

    @Test
    public void saveBuildsStaticWithMaskPrefix() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        s.put(NetworkIpSession.IP, "10.0.0.7");
        s.put(NetworkIpSession.MASK, "255.255.0.0");
        s.put(NetworkIpSession.GATEWAY, "10.0.0.1");
        s.put(NetworkIpSession.DNS, "8.8.8.8");
        s.finishSteps();
        NetworkIpSession.SaveResult r = s.save();
        assertEquals(NetworkIpSession.Write.STATIC, r.write);
        assertEquals("10.0.0.7", r.ip);
        assertEquals(16, r.prefix);
        assertEquals("10.0.0.1", r.gateway);
        assertEquals("8.8.8.8", r.dns);
    }

    /** A session with the live values staged, then {@code key = value} changed and the steps finished. */
    private static NetworkIpSession.SaveResult saveWith(String... kv) {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        for (int i = 0; i < kv.length; i += 2) s.put(kv[i], kv[i + 1]);
        s.finishSteps();
        return s.save();
    }

    private static void rejected(NetworkIpSession.Error e, String... kv) {
        NetworkIpSession.SaveResult r = saveWith(kv);
        assertEquals(java.util.Arrays.toString(kv), NetworkIpSession.Write.NONE, r.write);
        assertEquals(java.util.Arrays.toString(kv), e, r.error);
        assertNull(r.ip);
    }

    @Test
    public void nonContiguousMaskIsRejectedNoFallback() {
        rejected(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.MASK, "255.0.255.0");
        rejected(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.MASK, "255.255.255.1");
    }

    @Test
    public void zeroAndHostMasksAreRejected() {
        rejected(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.MASK, "0.0.0.0");
        rejected(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.MASK, "255.255.255.255");
        rejected(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.MASK, "255.255.255.254");
        assertEquals(30, saveWith(NetworkIpSession.MASK, "255.255.255.252",
                NetworkIpSession.IP, "192.168.1.2").prefix);
        assertEquals(8, saveWith(NetworkIpSession.MASK, "255.0.0.0").prefix);
    }

    @Test
    public void gatewayMustBeInsideTheSubnet() {
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "192.168.2.1");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "10.0.0.1");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "192.168.1.23");   // the IP itself
        // inside once the mask is wider
        assertEquals(NetworkIpSession.Write.STATIC, saveWith(NetworkIpSession.MASK, "255.255.0.0",
                NetworkIpSession.GATEWAY, "192.168.2.1").write);
    }

    @Test
    public void ipRejectsZeroMulticastBroadcastAndNetworkAddress() {
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "0.0.0.0");
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "224.0.0.1");
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "239.255.255.250");
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "255.255.255.255");
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "127.0.0.1");
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "192.168.1.255");   // subnet broadcast
        rejected(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.IP, "192.168.1.0");     // network address
    }

    @Test
    public void gatewayRejectsZeroMulticastBroadcastAndNetworkAddress() {
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "0.0.0.0");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "224.0.0.1");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "255.255.255.255");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "192.168.1.255");
        rejected(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.GATEWAY, "192.168.1.0");
    }

    @Test
    public void dnsMustBeUnicast() {
        rejected(NetworkIpSession.Error.INVALID_DNS, NetworkIpSession.DNS, "0.0.0.0");
        rejected(NetworkIpSession.Error.INVALID_DNS, NetworkIpSession.DNS, "224.0.0.251");
        rejected(NetworkIpSession.Error.INVALID_DNS, NetworkIpSession.DNS, "255.255.255.255");
        // any unicast DNS is fine, also outside the subnet
        assertEquals("1.1.1.1", saveWith(NetworkIpSession.DNS, "1.1.1.1").dns);
    }

    @Test
    public void untouchedEmptyFieldNeverSavesAsZero() {
        // open with no gateway / DNS (VAVA shows 0.0.0.0), change only the IP: Save must not write 0.0.0.0
        java.util.Map<String, String> m = live();
        m.remove(NetworkIpSession.GATEWAY);
        m.remove(NetworkIpSession.DNS);
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, m);
        s.switchOn();
        s.put(NetworkIpSession.IP, "192.168.1.60");
        s.finishSteps();
        NetworkIpSession.SaveResult r = s.save();
        assertEquals(NetworkIpSession.Write.NONE, r.write);
        assertEquals(NetworkIpSession.Error.INVALID_GATEWAY, r.error);
        s.put(NetworkIpSession.GATEWAY, "192.168.1.1");
        s.finishSteps();
        r = s.save();
        assertEquals(NetworkIpSession.Write.NONE, r.write);
        assertEquals(NetworkIpSession.Error.INVALID_DNS, r.error);
        // and no mask read (0.0.0.0): rejected, not saved as /24
        m = live();
        m.remove(NetworkIpSession.MASK);
        s.open(false, m);
        s.switchOn();
        s.put(NetworkIpSession.IP, "192.168.1.60");
        s.finishSteps();
        assertEquals(NetworkIpSession.Error.INVALID_MASK, s.save().error);
    }

    @Test
    public void stepCheckRejectsNonHostValues() {
        assertEquals(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.check(NetworkIpSession.IP, "0.0.0.0"));
        assertEquals(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.check(NetworkIpSession.IP, "230.1.1.1"));
        assertEquals(NetworkIpSession.Error.INVALID_GATEWAY,
                NetworkIpSession.check(NetworkIpSession.GATEWAY, "255.255.255.255"));
        assertEquals(NetworkIpSession.Error.INVALID_DNS, NetworkIpSession.check(NetworkIpSession.DNS, "0.0.0.0"));
        assertEquals(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.check(NetworkIpSession.MASK, "255.0.255.0"));
        assertEquals(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.check(NetworkIpSession.MASK, "0.0.0.0"));
        assertNull(NetworkIpSession.check(NetworkIpSession.MASK, "255.255.255.0"));
    }

    @Test
    public void saveRejectsBadValuesInVavasOrder() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        s.put(NetworkIpSession.GATEWAY, "300.1.1.1");
        s.put(NetworkIpSession.DNS, "999.1.1.1");
        s.finishSteps();
        NetworkIpSession.SaveResult r = s.save();
        assertEquals(NetworkIpSession.Write.NONE, r.write);
        assertEquals(NetworkIpSession.Error.INVALID_GATEWAY, r.error);
    }

    @Test
    public void savedThenUndoAnswersOpenedAssignment() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        s.switchOn();
        s.put(NetworkIpSession.IP, "192.168.1.60");
        s.finishSteps();
        assertEquals(NetworkIpSession.Write.DHCP, s.undo(true));
        NetworkIpSession t = new NetworkIpSession();
        t.open(true, live());
        assertEquals(NetworkIpSession.Write.STATIC, t.undo(true));
        assertEquals("192.168.1.23", t.openedValue(NetworkIpSession.IP));
    }

    @Test
    public void refreshFollowsNetworkOnlyWhenNothingStaged() {
        NetworkIpSession s = new NetworkIpSession();
        s.open(false, live());
        Map<String, String> m = live();
        m.put(NetworkIpSession.IP, "192.168.1.99");
        s.refresh(m);
        assertEquals("192.168.1.99", s.value(NetworkIpSession.IP));
        s.switchOn();
        m.put(NetworkIpSession.IP, "192.168.1.100");
        s.refresh(m);
        assertEquals("192.168.1.99", s.value(NetworkIpSession.IP));
    }

    @Test
    public void queuePutsClickedFirst() {
        assertEquals(Arrays.asList("dns", "ip", "mask", "gateway"), NetworkIpSession.queue(NetworkIpSession.DNS));
        assertEquals(Arrays.asList("ip", "mask", "dns", "gateway"), NetworkIpSession.queue(NetworkIpSession.IP));
    }

    @Test
    public void stepCheckFormat() {
        assertEquals(NetworkIpSession.Error.INVALID_MASK, NetworkIpSession.check(NetworkIpSession.MASK, "299.0.0.0"));
        assertEquals(NetworkIpSession.Error.INVALID_IP, NetworkIpSession.check(NetworkIpSession.IP, "256.1.1.1"));
        assertEquals(NetworkIpSession.Error.INVALID_DNS, NetworkIpSession.check(NetworkIpSession.DNS, "1.1.1.300"));
        assertEquals(NetworkIpSession.Error.INVALID_GATEWAY, NetworkIpSession.check(NetworkIpSession.GATEWAY, "1.1.1"));
        assertNull(NetworkIpSession.check(NetworkIpSession.IP, "10.1.2.3"));
    }

    @Test
    public void digitsFormatAndJoin() {
        assertArrayEquals(new int[] {1, 9, 2, 1, 6, 8, 0, 0, 1, 0, 1, 0}, NetworkIpSession.digits("192.168.1.10"));
        assertArrayEquals(new int[12], NetworkIpSession.digits("garbage"));
        assertEquals("192.168.1.10", NetworkIpSession.join(NetworkIpSession.digits("192.168.001.010")));
    }

    @Test
    public void digitsWrapAtVavasLimits() {
        assertEquals(2, NetworkIpSession.max(0));
        assertEquals(9, NetworkIpSession.max(1));
        assertEquals(2, NetworkIpSession.max(9));
        assertEquals(0, NetworkIpSession.up(0, 2));
        assertEquals(2, NetworkIpSession.down(0, 0));
        assertEquals(0, NetworkIpSession.up(4, 9));
        assertEquals(9, NetworkIpSession.down(4, 0));
        assertEquals(5, NetworkIpSession.up(4, 4));
    }

    @Test
    public void masks() {
        assertEquals("255.255.255.0", NetworkIpSession.prefixToMask(24));
        assertEquals("255.255.240.0", NetworkIpSession.prefixToMask(20));
        assertEquals("0.0.0.0", NetworkIpSession.prefixToMask(0));
        assertEquals("255.255.255.255", NetworkIpSession.prefixToMask(40));
        assertEquals(20, NetworkIpSession.maskToPrefix("255.255.240.0"));
        assertEquals(-1, NetworkIpSession.maskToPrefix("255.0.255.0"));
        assertFalse(NetworkIpSession.isIpv4("1.2.3.4.5"));
        assertFalse(NetworkIpSession.isIpv4("1.2.-3.4"));
    }
}
