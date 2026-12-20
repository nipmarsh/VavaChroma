package org.prism.projector.core;

/** Texts of About > Device Info that need a rule (MAC address forms), written as VAVA's AboutFragment does. */
public final class AboutDeviceInfo {
    private AboutDeviceInfo() {}

    /** Android's placeholder for a hidden MAC address. */
    public static final String HIDDEN_MAC = "02:00:00:00:00:00";

    /** A hardware address as VAVA writes the Ethernet one: lowercase hex pairs joined by ':' ("" when none). */
    public static String macText(byte[] address) {
        if (address == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < address.length; i++) {
            if (i > 0) {
                b.append(':');
            }
            String s = Integer.toHexString(address[i] & 0xff);
            if (s.length() == 1) {
                b.append('0');
            }
            b.append(s);
        }
        return b.toString();
    }

    /**
     * The Wi-Fi MAC line value: "Unavailable" when there is no address, "MAC is randomized" when randomization is on
     * and Android answered its placeholder, else the address.
     */
    public static String wifiMacText(String mac, int randomizationMode, String unavailable, String randomized) {
        if (mac == null || mac.isEmpty()) {
            return unavailable;
        }
        if (randomizationMode == 1 && HIDDEN_MAC.equals(mac)) {
            return randomized;
        }
        return mac;
    }
}
