package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The "Manually configure IP" screens of VAVA's network menu (Wi-Fi details NetStateFragment, wired
 * WiredStateFragment, the digit screen AddressConfigFragment, VAVA's singleton StaticIPState), without Android.
 *
 * <p>Read on open: {@link #open} takes the assignment in use (static or DHCP) and the four values the screen shows.
 * Nothing is written on open or on Back (VAVA's screens write nothing then either). The only writes are VAVA's:
 * <ul>
 *   <li>switch off while static was on: VAVA saves DHCP at once and goes back ({@link #switchOff} answers
 *       {@link Write#DHCP});</li>
 *   <li>Save, only when the switch is on and a value was changed ({@link #canSave}): static with the staged values
 *       ({@link #save} answers {@link Write#STATIC} or the error to show).</li>
 * </ul>
 * Switching on only stages static locally (VAVA: setStaticIp(true) touches no configuration until Save).
 * {@link #undo} gives the opened assignment and values back (what to write to return to the opened state).
 */
public final class NetworkIpSession {
    public static final String IP = "ip", MASK = "mask", DNS = "dns", GATEWAY = "gateway";
    /** VAVA's queue order (StateConfig): the clicked item first, then the others in this order. */
    public static final List<String> KEYS = Arrays.asList(IP, MASK, DNS, GATEWAY);
    /** VAVA's empty value (StatePresent: no address / route / DNS of IPv4). */
    public static final String NONE = "0.0.0.0";

    public enum Write { NONE, DHCP, STATIC }

    /** What Save should do: {@code write} STATIC with the values below, or NONE with {@code error} (VAVA's toast). */
    public static final class SaveResult {
        public final Write write;
        public final Error error;
        public final String ip, gateway, dns;
        public final int prefix;

        SaveResult(Write w, Error e, String ip, int prefix, String gateway, String dns) {
            write = w; error = e; this.ip = ip; this.prefix = prefix; this.gateway = gateway; this.dns = dns;
        }
    }

    /**
     * VAVA's messages: str_wifi_ip_settings_invalid_ip_address / _gateway / _dns. VAVA has no mask message:
     * INVALID_MASK is shown with the IP address one (the nearest of VAVA's strings).
     */
    public enum Error { INVALID_IP, INVALID_MASK, INVALID_GATEWAY, INVALID_DNS }

    private boolean opened;
    private boolean staticOpened;
    private final Map<String, String> openedValues = new HashMap<>();
    private final Map<String, String> values = new HashMap<>();
    private final Map<String, String> savedState = new HashMap<>();
    private boolean switchOn;
    private boolean changed;          // StaticIPState.staticIpChanged
    private boolean waiting;          // StaticIPState.waitingConfigFinish
    private boolean configFinish;     // StaticIPState.configFinish

    /** Read on open. Missing or bad values become VAVA's "0.0.0.0". Clears every staged change. */
    public void open(boolean staticInUse, Map<String, String> current) {
        opened = true;
        staticOpened = staticInUse;
        openedValues.clear();
        values.clear();
        for (String k : KEYS) {
            String v = current == null ? null : current.get(k);
            v = clamp(v);
            openedValues.put(k, v);
            values.put(k, v);
        }
        savedState.clear();
        savedState.putAll(values);
        switchOn = staticInUse;
        changed = false;
        waiting = false;
        configFinish = false;
    }

    public boolean isOpened() { return opened; }

    /** Live values (the network changed) while nothing is staged: VAVA's screen follows the network then. */
    public void refresh(Map<String, String> current) {
        if (waiting || changed) return;
        for (String k : KEYS) values.put(k, clamp(current == null ? null : current.get(k)));
    }

    private static String clamp(String v) {
        return v != null && isIpv4(v) ? v : NONE;
    }

    public boolean isSwitchOn() { return switchOn; }

    public boolean isStaticOpened() { return staticOpened; }

    public String value(String key) { return values.get(key); }

    public Map<String, String> values() { return new HashMap<>(values); }

    /** VAVA setStaticIp(true): stages static, nothing written. */
    public void switchOn() {
        switchOn = true;
        changed = false;
        waiting = true;
        configFinish = false;
        savedState.clear();
        savedState.putAll(values);
    }

    /**
     * VAVA setStaticIp(false): DHCP is saved at once and the screen goes back. Answers DHCP always (VAVA writes
     * it even when DHCP was already in use: the switch can only be turned off after it was on).
     */
    public Write switchOff() {
        switchOn = false;
        changed = false;
        waiting = false;
        return Write.DHCP;
    }

    /** The IP step queue for a click on {@code key}: the clicked item first, then the others in VAVA's order. */
    public static List<String> queue(String key) {
        List<String> q = new ArrayList<>(KEYS);
        if (q.remove(key)) q.add(0, key);
        return q;
    }

    /**
     * The error to show for the value entered on a step screen, null when valid. The IP and the gateway must be a
     * host address (unicast, not 0.0.0.0), the DNS a unicast address, the mask contiguous with a prefix of 1..30.
     * The checks that need two values (inside the subnet, not its network or broadcast address) run on Save.
     */
    public static Error check(String key, String value) {
        if (MASK.equals(key)) return prefixOk(maskToPrefix(value)) ? null : Error.INVALID_MASK;
        if (isUnicast(value)) return null;
        if (GATEWAY.equals(key)) return Error.INVALID_GATEWAY;
        if (DNS.equals(key)) return Error.INVALID_DNS;
        return Error.INVALID_IP;
    }

    /** A valid step value: stored in the staged values (VAVA StaticIPState.put). */
    public void put(String key, String value) {
        if (KEYS.contains(key)) values.put(key, value);
    }

    /**
     * The last step screen closed with OK (VAVA AddressConfigFragment): changed against the saved state turns the
     * Save button on (and becomes the new saved state); unchanged turns it off (VAVA's own rule, kept as is).
     */
    public void finishSteps() {
        if (!values.equals(savedState)) {
            savedState.clear();
            savedState.putAll(values);
            changed = true;
        } else {
            changed = false;
        }
        configFinish = true;
    }

    public boolean isChanged() { return changed; }

    public boolean isWaiting() { return waiting; }

    public boolean isConfigFinish() { return configFinish; }

    /** VAVA: the Save button is focusable only while the switch is on and a value changed. */
    public boolean canSave() { return switchOn && changed; }

    /**
     * VAVA StatePresent.saveConfig / isConfigValid, stricter: nothing is written unless every value is good, so an
     * untouched "0.0.0.0" never saves. Checked in this order: IP, mask (contiguous, prefix 1..30, no /24
     * fallback), IP inside the subnet (not its network or broadcast address), gateway (host, same subnet, not the
     * IP), DNS (unicast).
     */
    public SaveResult save() {
        if (!canSave()) return new SaveResult(Write.NONE, null, null, 0, null, null);
        String ip = values.get(IP), gw = values.get(GATEWAY), dns = values.get(DNS);
        if (!isUnicast(ip)) return fail(Error.INVALID_IP);
        int prefix = maskToPrefix(values.get(MASK));
        if (!prefixOk(prefix)) return fail(Error.INVALID_MASK);
        if (!isHost(toLong(ip), prefix)) return fail(Error.INVALID_IP);
        if (!isUnicast(gw) || !isHost(toLong(gw), prefix) || gw.equals(ip)
                || network(toLong(gw), prefix) != network(toLong(ip), prefix)) return fail(Error.INVALID_GATEWAY);
        if (!isUnicast(dns)) return fail(Error.INVALID_DNS);
        return new SaveResult(Write.STATIC, null, ip, prefix, gw, dns);
    }

    private static SaveResult fail(Error e) {
        return new SaveResult(Write.NONE, e, null, 0, null, null);
    }

    /** A usable subnet: /31 and /32 leave no host besides the address itself, /0 is no subnet. */
    private static boolean prefixOk(int prefix) {
        return prefix >= 1 && prefix <= 30;
    }

    private static long maskOf(int prefix) {
        return (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
    }

    private static long network(long a, int prefix) {
        return a & maskOf(prefix);
    }

    /** Not the network address and not the broadcast address of its subnet. */
    private static boolean isHost(long a, int prefix) {
        long host = a & ~maskOf(prefix) & 0xFFFFFFFFL;
        return host != 0 && host != (~maskOf(prefix) & 0xFFFFFFFFL);
    }

    private static long toLong(String s) {
        long m = 0;
        for (String x : s.split("\\.")) m = (m << 8) | Integer.parseInt(x);
        return m;
    }

    /**
     * A unicast IPv4 address: numeric, not 0.0.0.0/8 (this network), not 127/8 (loopback), not 224.0.0.0 and up
     * (multicast, reserved, 255.255.255.255 broadcast).
     */
    public static boolean isUnicast(String s) {
        if (!isIpv4(s)) return false;
        int first = (int) (toLong(s) >>> 24);
        return first != 0 && first != 127 && first < 224;
    }

    /** The write succeeded (VAVA onSuccess: the change is no longer pending, waiting ends). */
    public void saved() {
        changed = false;
        waiting = false;
        staticOpened = switchOn;
        openedValues.clear();
        openedValues.putAll(values);
    }

    /**
     * What to write to return to the state read on open: NONE when nothing was written since, else DHCP or STATIC
     * with the opened values.
     */
    public Write undo(boolean writtenSinceOpen) {
        if (!writtenSinceOpen) return Write.NONE;
        return staticOpened ? Write.STATIC : Write.DHCP;
    }

    public String openedValue(String key) { return openedValues.get(key); }

    // -------------------------------------------------------------------------------------------------------
    // The digit editor (VAVA IPConfigView): 12 digits, three per octet, dots between
    // -------------------------------------------------------------------------------------------------------

    /** VAVA formats each octet with %03d; a bad value shows as 000.000.000.000. */
    public static int[] digits(String value) {
        int[] d = new int[12];
        String[] p = value == null ? new String[0] : value.split("\\.", -1);
        if (p.length != 4) return d;
        for (int i = 0; i < 4; i++) {
            int o;
            try {
                o = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                return new int[12];
            }
            if (o < 0 || o > 999) return new int[12];
            d[i * 3] = o / 100;
            d[i * 3 + 1] = o / 10 % 10;
            d[i * 3 + 2] = o % 10;
        }
        return d;
    }

    /** The largest digit at {@code index}: 2 for the first digit of an octet, else 9 (VAVA's per-digit max). */
    public static int max(int index) {
        return index % 3 == 0 ? 2 : 9;
    }

    /** Up: +1, past the max back to 0. */
    public static int up(int index, int digit) {
        return digit >= max(index) ? 0 : digit + 1;
    }

    /** Down: -1, below 0 to the max. */
    public static int down(int index, int digit) {
        return digit <= 0 ? max(index) : digit - 1;
    }

    /** VAVA on OK: each octet parsed (leading zeros dropped) and joined with dots, e.g. 192.168.001.010 -> 192.168.1.10. */
    public static String join(int[] d) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) s.append('.');
            s.append(d[i * 3] * 100 + d[i * 3 + 1] * 10 + d[i * 3 + 2]);
        }
        return s.toString();
    }

    /** A numeric IPv4 address: four decimal octets 0..255 (what VAVA's numericToInetAddress accepts from its editor). */
    public static boolean isIpv4(String s) {
        if (s == null) return false;
        String[] p = s.split("\\.", -1);
        if (p.length != 4) return false;
        for (String x : p) {
            if (x.isEmpty() || x.length() > 3) return false;
            for (int i = 0; i < x.length(); i++) if (x.charAt(i) < '0' || x.charAt(i) > '9') return false;
            if (Integer.parseInt(x) > 255) return false;
        }
        return true;
    }

    /** VAVA StatePresent.netPrefixToString: a prefix length as a dotted mask (24 -> 255.255.255.0). */
    public static String prefixToMask(int prefix) {
        if (prefix < 0) prefix = 0;
        if (prefix > 32) prefix = 32;
        long m = prefix == 0 ? 0 : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        return ((m >> 24) & 255) + "." + ((m >> 16) & 255) + "." + ((m >> 8) & 255) + "." + (m & 255);
    }

    /** A contiguous dotted mask as its prefix length, -1 when not a mask. */
    public static int maskToPrefix(String mask) {
        if (!isIpv4(mask)) return -1;
        long m = toLong(mask);
        int n = Long.bitCount(m);
        long want = n == 0 ? 0 : (0xFFFFFFFFL << (32 - n)) & 0xFFFFFFFFL;
        return m == want ? n : -1;
    }
}
