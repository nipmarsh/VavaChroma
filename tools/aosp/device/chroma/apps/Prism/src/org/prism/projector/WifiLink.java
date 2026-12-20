package org.prism.projector;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.text.TextUtils;

import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.NetworkWifiSession.Active;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Prism's Wi-Fi plumbing, shared by the Network screens and the first-setup Network step: the scan, the access point
 * list, the writes (connect, forget) and the connection state. Every write is the caller's decision; nothing here
 * writes on its own.
 */
final class WifiLink {
    /** One access point as the lists show it (VAVA WiFiBean / settingslib AccessPoint). */
    static final class Ap {
        String ssid;
        String caps;
        int rssi = Integer.MIN_VALUE;
        int level;
        int security;
        WifiConfiguration config;
        boolean active, connected;
    }

    private final Context c;
    private final WifiManager wm;

    WifiLink(Context c) {
        this.c = c;
        this.wm = c.getSystemService(WifiManager.class);
    }

    WifiManager manager() {
        return wm;
    }

    boolean isEnabled() {
        return wm.isWifiEnabled();
    }

    boolean setEnabled(boolean on) {
        return wm.setWifiEnabled(on);
    }

    void startScan() {
        wm.startScan();
    }

    /** The scan results grouped by name (strongest first seen), with the saved configuration and the active flags. */
    List<Ap> scan() {
        Map<String, Ap> by = new HashMap<>();
        List<ScanResult> results = wm.getScanResults();
        if (results != null) {
            for (ScanResult r : results) {
                String ssid = r.SSID;
                if (TextUtils.isEmpty(ssid)) continue;
                Ap a = by.get(ssid);
                if (a == null) {
                    a = new Ap();
                    a.ssid = ssid;
                    by.put(ssid, a);
                }
                if (r.level > a.rssi) {
                    a.rssi = r.level;
                    a.caps = r.capabilities;
                }
            }
        }
        Map<String, WifiConfiguration> saved = new HashMap<>();
        List<WifiConfiguration> configs = wm.getConfiguredNetworks();
        if (configs != null) for (WifiConfiguration cf : configs) saved.put(NetworkWifiSession.unquote(cf.SSID), cf);
        WifiInfo info = wm.getConnectionInfo();
        int activeId = info == null ? -1 : info.getNetworkId();
        String activeSsid = info == null ? null : NetworkWifiSession.unquote(info.getSSID());
        boolean wifiActive = NetworkActivity.active(c) == Active.WIFI;
        int max = Math.max(1, wm.getMaxSignalLevel());
        List<Ap> out = new ArrayList<>();
        for (Ap a : by.values()) {
            a.level = Math.round(wm.calculateSignalLevel(a.rssi) * 4f / max);
            a.security = NetworkWifiSession.security(a.caps);
            a.config = saved.get(a.ssid);
            a.active = a.config != null && activeId != -1 && a.config.networkId == activeId;
            a.connected = a.active && wifiActive && a.ssid.equals(activeSsid);
            out.add(a);
        }
        return out;
    }

    /** The list order (active, saved, signal, name) of only the networks with a signal level above 0. */
    static List<Ap> ordered(List<Ap> all) {
        List<NetworkWifiSession.Ap> keys = new ArrayList<>();
        Map<NetworkWifiSession.Ap, Ap> back = new HashMap<>();
        for (Ap a : all) {
            NetworkWifiSession.Ap k = new NetworkWifiSession.Ap(a.ssid, a.level, a.active, a.config != null);
            keys.add(k);
            back.put(k, a);
        }
        List<Ap> out = new ArrayList<>();
        for (NetworkWifiSession.Ap k : NetworkWifiSession.order(keys)) out.add(back.get(k));
        return out;
    }

    static NetworkWifiSession.Disabled disabled(WifiConfiguration cf) {
        if (cf == null) return NetworkWifiSession.Disabled.NO;
        WifiConfiguration.NetworkSelectionStatus st = cf.getNetworkSelectionStatus();
        if (st == null || st.getNetworkSelectionDisableReason() == WifiConfiguration.NetworkSelectionStatus.DISABLED_NONE) return NetworkWifiSession.Disabled.NO;
        int r = st.getNetworkSelectionDisableReason();
        if (r == WifiConfiguration.NetworkSelectionStatus.DISABLED_BY_WRONG_PASSWORD) return NetworkWifiSession.Disabled.WRONG_PASSWORD;
        if (r == WifiConfiguration.NetworkSelectionStatus.DISABLED_AUTHENTICATION_FAILURE) return NetworkWifiSession.Disabled.AUTHENTICATION;
        return NetworkWifiSession.Disabled.OTHER;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Writes (the caller logs them; never called on open or Back)
    // ---------------------------------------------------------------------------------------------------------

    void connectSaved(WifiConfiguration saved, WifiManager.ActionListener l) {
        wm.connect(saved, l);
    }

    void forget(int networkId, WifiManager.ActionListener l) {
        wm.forget(networkId, l);
    }

    /** VAVA connectNoPwd: an open network joined by name. */
    void connectOpen(String ssid, WifiManager.ActionListener l) {
        WifiConfiguration cf = new WifiConfiguration();
        cf.SSID = '"' + ssid + '"';
        cf.setSecurityParams(WifiConfiguration.SECURITY_TYPE_OPEN);
        wm.connect(cf, l);
    }

    /** A new secured network with VAVA's key rules; null key = refused (the caller shows the failure). */
    void connectNew(String ssid, int security, NetworkWifiSession.Key key, WifiManager.ActionListener l) {
        WifiConfiguration cf = new WifiConfiguration();
        cf.SSID = '"' + ssid + '"';
        switch (security) {
            case NetworkWifiSession.SECURITY_WEP:
                cf.setSecurityParams(WifiConfiguration.SECURITY_TYPE_WEP);
                cf.wepKeys[0] = key.value;
                cf.wepTxKeyIndex = 0;
                break;
            case NetworkWifiSession.SECURITY_SAE:
                cf.setSecurityParams(WifiConfiguration.SECURITY_TYPE_SAE);
                cf.preSharedKey = key.value;
                break;
            case NetworkWifiSession.SECURITY_EAP:
                // VAVA has no enterprise settings: it sends the password as a PSK, which cannot join; kept as is
                cf.setSecurityParams(WifiConfiguration.SECURITY_TYPE_EAP);
                break;
            default:
                cf.setSecurityParams(WifiConfiguration.SECURITY_TYPE_PSK);
                cf.preSharedKey = key.value;
                break;
        }
        wm.connect(cf, l);
    }

    // ---------------------------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------------------------

    /** "Connected" = the default network is up (Wi-Fi or Ethernet) with an IPv4 address. */
    boolean connected() {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        Network n = cm.getActiveNetwork();
        return hasIpv4(cm, n);
    }

    /** The Ethernet link: a network with the Ethernet transport and an IPv4 address. */
    boolean ethernetConnected() {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && hasIpv4(cm, n)) return true;
        }
        return false;
    }

    private static boolean hasIpv4(ConnectivityManager cm, Network n) {
        if (n == null) return false;
        LinkProperties lp = cm.getLinkProperties(n);
        if (lp == null) return false;
        for (LinkAddress a : lp.getLinkAddresses()) if (a.getAddress() instanceof Inet4Address) return true;
        return false;
    }
}
