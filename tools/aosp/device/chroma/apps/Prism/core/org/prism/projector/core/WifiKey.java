package org.prism.projector.core;

import java.util.regex.Pattern;

/** Whether a typed Wi-Fi password can be confirmed for a network of the given security. */
public final class WifiKey {
    private static final Pattern HEX = Pattern.compile("[0-9A-Fa-f]+");

    private WifiKey() {
    }

    public static boolean valid(int security, String password) {
        switch (security) {
            case NetworkWifiSession.SECURITY_NONE:
            case NetworkWifiSession.SECURITY_OWE:
                return true;
            case NetworkWifiSession.SECURITY_WEP: {
                if (password == null) return false;
                int n = password.length();
                if (n == 5 || n == 13 || n == 16 || n == 29) return true;
                return (n == 10 || n == 26 || n == 32 || n == 58) && HEX.matcher(password).matches();
            }
            case NetworkWifiSession.SECURITY_PSK:
            case NetworkWifiSession.SECURITY_SAE: {
                if (password == null) return false;
                int n = password.length();
                if (n >= 8 && n <= 63) return true;
                return n == 64 && HEX.matcher(password).matches();
            }
            default:
                return false;
        }
    }
}
