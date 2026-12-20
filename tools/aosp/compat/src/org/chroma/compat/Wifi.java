package org.chroma.compat;

import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;

/**
 * Android 9 Wi-Fi fields and methods that VAVA's settings pages read and Android 13 removed.
 * Field reads become calls: "info.txBadRate" turns into "Wifi.txBadRate(info)".
 */
public final class Wifi {
    private Wifi() {}

    // ScanResult: carrier Wi-Fi (Passpoint by operator) was dropped; no network is one.
    public static boolean isCarrierAp(ScanResult r) { return false; }
    public static int carrierApEapType(ScanResult r) { return -1; }
    public static String carrierName(ScanResult r) { return null; }

    // WifiInfo: Android 9 public rates, now behind getters with the same meaning.
    public static double txBadRate(WifiInfo i) { return i.getLostTxPacketsPerSecond(); }
    public static double txRetriesRate(WifiInfo i) { return i.getRetriedTxPacketsPerSecond(); }
    public static double txSuccessRate(WifiInfo i) { return i.getSuccessfulTxPacketsPerSecond(); }
    public static double rxSuccessRate(WifiInfo i) { return i.getSuccessfulRxPacketsPerSecond(); }

    // Network recommendation was removed with the network scorer; nothing is "not recommended".
    public static boolean isNotRecommended(WifiConfiguration.NetworkSelectionStatus s) { return false; }
}
