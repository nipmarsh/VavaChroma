package org.prism.projector.core;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Settings &gt; Toolbox (spec docs/superpowers/specs/2026-12-17-prism-toolbox-design.md, release 1.0.0 slice: the rows
 * Developer options and Network debugging). Plain Java: the request file, the switch's state and what OK does are
 * unit-tested here; ToolboxActivity only reads Android's values and draws.
 *
 * <p>Network debugging on a release build ({@code ro.debuggable=0}) is a switch, off by default and off after every
 * restart. Prism has no root: it writes Global {@code adb_enabled=1} itself (WRITE_SECURE_SETTINGS), then the request
 * file {@code /data/chroma/tool/in/REQUEST} holding exactly the word and one line feed, then rings
 * {@code sys.chroma.tool}; init starts {@code chroma-probe.sh netadb on|off}, which checks the file (Prism's uid, 0600,
 * one link, small, fresh, exact text) and sets the non-persistent TCP port. A computer must still be accepted on the
 * projector's screen ({@code ro.adb.secure=1} is never changed). Test builds: always on, the row only shows it.
 */
public final class Toolbox {
    private Toolbox() {
    }

    /** Global settings Prism writes (both are Android's own keys). */
    public static final String DEV_KEY = "development_settings_enabled", ADB_KEY = "adb_enabled";

    /** The doorbell property and its values (chroma-probe.rc starts the matching service). */
    public static final String PROP = "sys.chroma.tool", IDLE = "idle", NETADB_ON = "netadb-on", NETADB_OFF = "netadb-off";

    /** Prism's request folder (owned by Prism, 0700, made by chroma-probe.sh at each start) and its files. */
    public static final String DIR = "/data/chroma/tool/in", FILE = "REQUEST", TMP = "REQUEST.tmp";

    /** What the helper sets, read back by Prism: the TCP port (never persist.*) and init's state of the daemon. */
    public static final String PORT_PROP = "service.adb.tcp.port", DAEMON_PROP = "init.svc.adbd", PORT = "5555";

    /** After "Turn on": the state is read every 2 s, for at most 10 s, then the switch goes back to off. */
    public static final long POLL_MS = 2000, LIMIT_MS = 10000;

    /** The words the helper takes. */
    public static boolean valid(String word) {
        return NETADB_ON.equals(word) || NETADB_OFF.equals(word);
    }

    /** The request file's bytes: the word and one line feed ({@code "netadb-on\n"}); null if not a valid word. */
    public static byte[] content(String word) {
        return valid(word) ? (word + "\n").getBytes(StandardCharsets.US_ASCII) : null;
    }

    /** Network debugging as the row shows it. */
    public enum Net { TEST, ON, OFF }

    /**
     * Test builds: {@link Net#TEST} (always on). Release: on only while the port is ours and the daemon runs;
     * anything else (no port, another port, daemon stopped or restarting) is off.
     */
    public static Net net(boolean debuggable, String port, String daemon) {
        if (debuggable) return Net.TEST;
        return PORT.equals(trim(port)) && "running".equals(trim(daemon)) ? Net.ON : Net.OFF;
    }

    /** What OK on the Network debugging row does. */
    public enum NetAction { NOTHING, CONFIRM_ON, TURN_OFF }

    /** Test builds and a switch still turning on: nothing. Off: the warning first. On: off at once (the safe way). */
    public static NetAction netClick(Net n, boolean busy) {
        if (n == Net.TEST || busy) return NetAction.NOTHING;
        return n == Net.ON ? NetAction.TURN_OFF : NetAction.CONFIRM_ON;
    }

    /** What OK on the Developer options row does. */
    public enum DevAction { CONFIRM, OPEN }

    /** Off: the confirmation, then on and open. On: open Android's screen. */
    public static DevAction devClick(boolean on) {
        return on ? DevAction.OPEN : DevAction.CONFIRM;
    }

    /** Global {@code development_settings_enabled} as Android reads it: on only for 1. */
    public static boolean devOn(int value) {
        return value == 1;
    }

    /** While waiting after "Turn on". */
    public enum Wait { WAIT, ON, FAILED }

    /** On as soon as the state reads on; failed once {@link #LIMIT_MS} are gone without it. */
    public static Wait afterOn(Net now, long elapsedMs) {
        if (now == Net.ON) return Wait.ON;
        return elapsedMs >= LIMIT_MS ? Wait.FAILED : Wait.WAIT;
    }

    /**
     * The projector's address for the row: from {name, IPv4} pairs of the interfaces that are up, Ethernet first
     * ({@code eth*}), then Wi-Fi ({@code wlan*}), then any other; loopback and link-local (169.254) left out.
     * Null when there is none.
     */
    public static String pickAddress(List<String[]> interfaces) {
        String[] prefixes = {"eth", "wlan", ""};
        for (String p : prefixes) {
            for (String[] i : interfaces) {
                if (i == null || i.length < 2 || i[0] == null || !i[0].startsWith(p)) continue;
                if (usable(i[1])) return i[1];
            }
        }
        return null;
    }

    /** The row's address text, {@code 192.168.1.20:5555}; null without an address. */
    public static String address(String ipv4) {
        return usable(ipv4) ? ipv4 + ":" + PORT : null;
    }

    /** The address to show on the IP address row: {@code ipv4} when usable, else null (not connected). */
    public static String shownIp(String ipv4) {
        return usable(ipv4) ? ipv4 : null;
    }

    private static boolean usable(String ip) {
        if (ip == null || !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        for (String p : ip.split("\\.")) if (Integer.parseInt(p) > 255) return false;
        return !ip.startsWith("127.") && !ip.startsWith("169.254.") && !ip.equals("0.0.0.0");
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
