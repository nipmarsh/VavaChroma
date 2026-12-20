package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * VAVA's network menu rules without Android: the main panel's row states (NetWorkFragment.getNetState), the Wi-Fi
 * switch (WiFiFragment), the access point list order and row state (settingslib AccessPoint, AccessPointAdapter
 * .updtaewifi), what a click on an access point does, and the password rules (WiFiPresent
 * .setWifiConfigurationPassword, InputPwdFragment).
 *
 * <p>Read on open: {@link #open} takes whether Wi-Fi is on. Nothing is written on open or Back. Writes happen only on
 * the user's own OK, as in VAVA: the switch (Wi-Fi on/off), connect, forget. {@link #undo} answers the Wi-Fi state
 * read on open, to put it back.
 */
public final class NetworkWifiSession {

    // ---------------------------------------------------------------------------------------------------------
    // Main panel
    // ---------------------------------------------------------------------------------------------------------

    /** The active network's type as VAVA reads it (ConnectivityManager.getActiveNetworkInfo). */
    public enum Active { NONE, WIFI, ETHERNET, OTHER }

    /** One row of the main panel: selectable, whether the green point and Connected/Disconnected are shown. */
    public static final class RowState {
        public final boolean selectable;
        /** null: no value text (VAVA sets ""). */
        public final Boolean connected;
        public final boolean point;

        RowState(boolean selectable, Boolean connected, boolean point) {
            this.selectable = selectable;
            this.connected = connected;
            this.point = point;
        }
    }

    /** VAVA's three flags (getNetState): {wifiEnable, wifiConnected, ethConnected}. */
    public static boolean[] netState(Active a) {
        switch (a) {
            case WIFI: return new boolean[] {true, true, false};
            case ETHERNET: return new boolean[] {false, false, true};
            case OTHER: return new boolean[] {true, false, false};
            default: return new boolean[] {true, false, false};
        }
    }

    /** The Wi-Fi row (NetWorkFragment.initData row 0). */
    public static RowState wifiRow(Active a) {
        boolean[] s = netState(a);
        if (s[2]) return new RowState(false, false, false);          // wired in use: "Disconnected", not selectable
        if (s[0]) return new RowState(true, s[1], true);
        return new RowState(false, null, false);
    }

    /** The wired row (row 1). */
    public static RowState wiredRow(Active a) {
        boolean[] s = netState(a);
        if (s[0]) return new RowState(false, null, false);
        return new RowState(true, s[2], true);
    }

    /** The row focused when the panel opens: Wi-Fi when it is usable, else wired. */
    public static int firstFocus(Active a) {
        return netState(a)[0] ? 0 : 1;
    }

    /**
     * VAVA NetListenActivity: a screen opened on one type closes when the active network becomes the other kind
     * (Wi-Fi screen when Ethernet takes over, wired screen when something else does). NONE closes nothing.
     */
    public static boolean closeOnChange(Active openedOn, Active now) {
        if (now == Active.NONE) return false;
        if (openedOn == Active.WIFI && now == Active.ETHERNET) return true;
        return openedOn == Active.ETHERNET && now != Active.ETHERNET;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Wi-Fi switch (read on open, undo)
    // ---------------------------------------------------------------------------------------------------------

    private Boolean openedEnabled;
    private boolean enabled;
    private boolean written;

    public void open(boolean wifiEnabled) {
        openedEnabled = wifiEnabled;
        enabled = wifiEnabled;
        written = false;
    }

    public boolean isEnabled() { return enabled; }

    /** OK on the switch: the new state to write (VAVA: onOpened setWifiEnabled(true), onClosed false). */
    public boolean toggle() {
        enabled = !enabled;
        written = true;
        return enabled;
    }

    /** The state read on open when something was written since, else null (nothing to undo). */
    public Boolean undo() {
        if (!written || openedEnabled == null || openedEnabled == enabled) return null;
        enabled = openedEnabled;
        written = false;
        return openedEnabled;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Access points
    // ---------------------------------------------------------------------------------------------------------

    /** settingslib AccessPoint security (the values VAVA compares with). */
    public static final int SECURITY_NONE = 0, SECURITY_WEP = 1, SECURITY_PSK = 2, SECURITY_EAP = 3,
            SECURITY_OWE = 4, SECURITY_SAE = 5;

    /** Security from a scan result's capabilities string, as settingslib reads it. */
    public static int security(String caps) {
        if (caps == null) return SECURITY_NONE;
        if (caps.contains("WEP")) return SECURITY_WEP;
        if (caps.contains("SAE")) return SECURITY_SAE;
        if (caps.contains("PSK")) return SECURITY_PSK;
        if (caps.contains("EAP")) return SECURITY_EAP;
        if (caps.contains("OWE")) return SECURITY_OWE;
        return SECURITY_NONE;
    }

    /** VAVA's open icon (no padlock): the last scan's capabilities are exactly "[ESS]". No scan: padlock. */
    public static boolean openIcon(String caps) {
        return caps != null && caps.trim().equals("[ESS]");
    }

    /** The row's state text and icon (AccessPointAdapter.updtaewifi). */
    public enum ApState { CONNECTED, CONNECTING, SAVED, NONE, CONNECT_FAILED, CONNECTION_EXCEPTION }

    /** Why a saved network is disabled, as far as VAVA tells them apart. */
    public enum Disabled { NO, WRONG_PASSWORD, AUTHENTICATION, OTHER }

    /**
     * {@code active}: this is the network Wi-Fi is on or joining; {@code connected}: and the active network is
     * Wi-Fi and its SSID equals this one; {@code saved}: a configuration exists.
     */
    public static ApState apState(boolean active, boolean connected, boolean saved, Disabled disabled) {
        ApState s;
        if (active) s = connected ? ApState.CONNECTED : ApState.CONNECTING;
        else s = saved ? ApState.SAVED : ApState.NONE;
        if (saved && disabled == Disabled.WRONG_PASSWORD) return ApState.CONNECT_FAILED;
        if (saved && disabled == Disabled.AUTHENTICATION) return ApState.CONNECTION_EXCEPTION;
        return s;
    }

    /** What OK on an access point does (WiFiFragment.onItemClick). */
    public enum Click { DETAILS, CONFIRM_SAVED, CONNECT_OPEN, PASSWORD }

    public static Click click(boolean active, boolean saved, int security) {
        if (active) return Click.DETAILS;
        if (saved) return Click.CONFIRM_SAVED;
        if (security == SECURITY_NONE) return Click.CONNECT_OPEN;
        return Click.PASSWORD;
    }

    /** One access point for the list order. */
    public static final class Ap {
        public final String ssid;
        public final int level;
        public final boolean active, saved;

        public Ap(String ssid, int level, boolean active, boolean saved) {
            this.ssid = ssid;
            this.level = level;
            this.active = active;
            this.saved = saved;
        }
    }

    /**
     * settingslib AccessPoint.compareTo: active first, then saved, then the stronger signal, then the
     * name (case-insensitive). VAVA then lists only those with a level above 0.
     */
    public static List<Ap> order(List<Ap> in) {
        List<Ap> out = new ArrayList<>();
        for (Ap a : in) if (a.level > 0 && a.ssid != null && !a.ssid.isEmpty()) out.add(a);
        Collections.sort(out, new Comparator<Ap>() {
            @Override
            public int compare(Ap a, Ap b) {
                if (a.active != b.active) return a.active ? -1 : 1;
                if (a.saved != b.saved) return a.saved ? -1 : 1;
                if (a.level != b.level) return b.level - a.level;
                int c = a.ssid.compareToIgnoreCase(b.ssid);
                return c != 0 ? c : a.ssid.compareTo(b.ssid);
            }
        });
        return out;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Password
    // ---------------------------------------------------------------------------------------------------------

    /** VAVA InputPwdFragment: Confirm (or IME Next/Done) does something only with more than 5 characters. */
    public static boolean confirmAccepts(String pwd) {
        return pwd != null && pwd.length() > 5;
    }

    /** Where the password goes in the configuration. */
    public enum Field { WEP_KEY0, PRE_SHARED_KEY }

    public static final class Key {
        public final Field field;
        public final String value;

        Key(Field f, String v) {
            field = f;
            value = v;
        }
    }

    private static final Pattern HEX = Pattern.compile("[0-9A-Fa-f]*");
    private static final Pattern HEX64 = Pattern.compile("[0-9A-Fa-f]{64}");

    /**
     * VAVA WiFiPresent.setWifiConfigurationPassword. WEP: 10/26/32/58 hex digits raw, 5/13/16/29 characters quoted,
     * else no key. Others: PSK shorter than 8 gives no key; 64 hex digits raw; else quoted. Null: no key set (the
     * connection cannot work: VAVA tries and fails, ours reports the same failure without trying).
     */
    public static Key key(int security, String pwd) {
        if (pwd == null) return null;
        int n = pwd.length();
        if (security == SECURITY_WEP) {
            if ((n == 10 || n == 26 || n == 32 || n == 58) && HEX.matcher(pwd).matches()) return new Key(Field.WEP_KEY0, pwd);
            if (n == 5 || n == 13 || n == 16 || n == 29) return new Key(Field.WEP_KEY0, '"' + pwd + '"');
            return null;
        }
        if (security == SECURITY_PSK && n < 8) return null;
        if (HEX64.matcher(pwd).matches()) return new Key(Field.PRE_SHARED_KEY, pwd);
        return new Key(Field.PRE_SHARED_KEY, '"' + pwd + '"');
    }

    /** WifiInfo / WifiConfiguration SSIDs are quoted; settingslib compares them without the quotes. */
    public static String unquote(String ssid) {
        if (ssid == null) return null;
        if (ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) return ssid.substring(1, ssid.length() - 1);
        return ssid;
    }
}
