package org.prism.projector;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.EthernetManager;
import android.net.EthernetNetworkManagementException;
import android.net.EthernetNetworkUpdateRequest;
import android.net.IpConfiguration;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.OutcomeReceiver;
import android.util.Log;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.prism.projector.core.NetworkIpSession;

/**
 * Prism's IP configuration plumbing, shared by the Network details screen and the first-setup Network step: the
 * network in use (Wi-Fi network by id, or Ethernet), the values it shows, DHCP or static, and the write. Nothing here
 * writes on its own: {@link #write} is called only from the user's Save or switch.
 */
final class IpConfigLink {
    private static final String TAG = NetworkActivity.TAG;

    private final Context c;
    private final boolean wired;
    int networkId;
    private final WifiManager wm;
    private final ConnectivityManager cm;
    private final Handler handler = new Handler(Looper.getMainLooper());

    IpConfigLink(Context c, boolean wired, int networkId) {
        this.c = c;
        this.wired = wired;
        this.networkId = networkId;
        this.wm = c.getSystemService(WifiManager.class);
        this.cm = c.getSystemService(ConnectivityManager.class);
    }

    boolean isWired() {
        return wired;
    }

    WifiConfiguration currentConfig() {
        List<WifiConfiguration> all = wm.getConfiguredNetworks();
        if (all == null) return null;
        int id = networkId;
        if (id < 0 && wm.getConnectionInfo() != null) id = wm.getConnectionInfo().getNetworkId();
        for (WifiConfiguration c : all) if (c.networkId == id) return c;
        return null;
    }

    Network network() {
        int transport = wired ? NetworkCapabilities.TRANSPORT_ETHERNET : NetworkCapabilities.TRANSPORT_WIFI;
        Network active = cm.getActiveNetwork();
        NetworkCapabilities nc = active == null ? null : cm.getNetworkCapabilities(active);
        if (nc != null && nc.hasTransport(transport)) return active;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(transport)) return n;
        }
        return null;
    }

    /** VAVA StatePresent.update: the IPv4 address, its mask, the IPv4 default gateway and DNS, else 0.0.0.0. */
    Map<String, String> read() {
        Map<String, String> m = new HashMap<>();
        Network n = network();
        LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
        if (lp == null) return m;
        for (LinkAddress a : lp.getLinkAddresses()) {
            if (a.getAddress() instanceof Inet4Address) {
                m.put(NetworkIpSession.IP, a.getAddress().getHostAddress());
                m.put(NetworkIpSession.MASK, NetworkIpSession.prefixToMask(a.getPrefixLength()));
                break;
            }
        }
        for (RouteInfo r : lp.getRoutes()) {
            if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) {
                m.put(NetworkIpSession.GATEWAY, r.getGateway().getHostAddress());
                break;
            }
        }
        for (InetAddress d : lp.getDnsServers()) {
            if (d instanceof Inet4Address) {
                m.put(NetworkIpSession.DNS, d.getHostAddress());
                break;
            }
        }
        return m;
    }

    boolean ipv6Only() {
        Network n = network();
        LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
        if (lp == null) return false;
        boolean v4 = false, v6 = false;
        for (LinkAddress a : lp.getLinkAddresses()) {
            if (a.getAddress() instanceof Inet4Address) v4 = true;
            else if (a.getAddress() instanceof Inet6Address && !a.getAddress().isLinkLocalAddress()) v6 = true;
        }
        return v6 && !v4;
    }

    IpConfiguration ipConfiguration() {
        if (wired) return null;                     // Android 13: no read of the Ethernet IpConfiguration (see Ethernet)
        WifiConfiguration c = currentConfig();
        return c == null ? null : c.getIpConfiguration();
    }

    boolean isStatic() {
        if (wired) {
            Network n = network();
            return Ethernet.isStatic(n == null ? null : cm.getLinkProperties(n));
        }
        IpConfiguration c = ipConfiguration();
        return c != null && c.getIpAssignment() == IpConfiguration.IpAssignment.STATIC;
    }

    interface Done {
        void done(boolean ok);
    }

    /** Applies {@code ipc} to the network in use (Ethernet or the saved Wi-Fi network); only from the user's Save/switch. */
    void write(IpConfiguration ipc, String what, Done done) {
        if (wired) {
            Ethernet.set(c, ipc, ok -> {
                Log.i(TAG, "network write " + what + " wired result=" + (ok ? "ok" : "failed"));
                done.done(ok);
            });
            return;
        }
        WifiConfiguration c = currentConfig();
        if (c == null) {
            Log.w(TAG, "network write " + what + " wifi result=failed: no configuration");
            done.done(false);
            return;
        }
        c.setIpConfiguration(ipc);
        wm.save(c, new WifiManager.ActionListener() {
            @Override
            public void onSuccess() {
                Log.i(TAG, "network write " + what + " wifi result=ok");
                handler.post(() -> done.done(true));
            }

            @Override
            public void onFailure(int reason) {
                Log.w(TAG, "network write " + what + " wifi result=failed " + reason);
                handler.post(() -> done.done(false));
            }
        });
    }

    IpConfiguration base() {
        IpConfiguration c = ipConfiguration();      // a copy for Wi-Fi; wired starts from a fresh one (proxy: none)
        return c != null ? c : new IpConfiguration.Builder().build();
    }


    // ---------------------------------------------------------------------------------------------------------
    // Ethernet (VAVA EthernetConfig): the first interface's IpConfiguration. Android 13: getInterfaceList and
    // updateConfiguration are system APIs of EthernetManager (updateConfiguration needs NETWORK_STACK on a non-car
    // device); getConfiguration is hidden in the module (not in the build stubs), so the wired state is read from LinkProperties. No reflection (tools/tests rule).
    // ---------------------------------------------------------------------------------------------------------

    static final class Ethernet {
        static String iface(Context c) {
            EthernetManager m = c.getSystemService(EthernetManager.class);
            if (m == null) return null;
            try {
                List<String> l = m.getInterfaceList();
                return l == null || l.isEmpty() ? null : l.get(0);
            } catch (RuntimeException e) {
                Log.w(TAG, "network ethernet interfaces: " + e);
                return null;
            }
        }

        /**
         * Android 13 has no public or system read of the Ethernet IpConfiguration (getConfiguration is hidden
         * in the connectivity module). The wired screen therefore reads the live link instead: an address
         * handed out by DHCP carries the DHCP server's address; a static one does not.
         */
        static boolean isStatic(LinkProperties lp) {
            return lp != null && !lp.getLinkAddresses().isEmpty() && lp.getDhcpServerAddress() == null;
        }

        /** VAVA EthernetConfig.save: the new configuration for the first interface; {@code done} on the main thread. */
        static void set(Context c, IpConfiguration ipc, Done done) {
            EthernetManager m = c.getSystemService(EthernetManager.class);
            String i = iface(c);
            Handler h = new Handler(Looper.getMainLooper());
            if (m == null || i == null) {
                Log.w(TAG, "network ethernet updateConfiguration: no ethernet interface");
                h.post(() -> done.done(false));
                return;
            }
            EthernetNetworkUpdateRequest req = new EthernetNetworkUpdateRequest.Builder().setIpConfiguration(ipc).build();
            try {
                m.updateConfiguration(i, req, h::post, new OutcomeReceiver<String, EthernetNetworkManagementException>() {
                    @Override
                    public void onResult(String iface) {
                        done.done(true);
                    }

                    @Override
                    public void onError(EthernetNetworkManagementException e) {
                        Log.w(TAG, "network ethernet updateConfiguration: " + e);
                        done.done(false);
                    }
                });
            } catch (RuntimeException e) {
                Log.w(TAG, "network ethernet updateConfiguration: " + e);
                h.post(() -> done.done(false));
            }
        }
    }
}
