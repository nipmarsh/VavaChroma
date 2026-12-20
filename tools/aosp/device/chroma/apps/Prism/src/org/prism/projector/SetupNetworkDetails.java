package org.prism.projector;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.NetworkIpSession;
import org.prism.projector.core.NetworkWifiSession;

import java.util.HashMap;
import java.util.Map;

/**
 * The details of the network in use (mockup 07): its name and state, "Ignore this network?" (Wi-Fi only), "Manually
 * configure IP" with its switch, and the four addresses. OK on the switch or an address opens IP Settings (mockup 08).
 * Reading only; nothing is written from here but "Ignore", after its own confirmation.
 */
final class SetupNetworkDetails implements SetupNetworkStep.Sub {
    private static final String TAG = HardwareGuard.TAG;

    private final SetupNetworkStep step;
    private final Context c;
    private final boolean wired;
    private final String ssid;
    private final IpConfigLink ip;
    private final FrameLayout page;
    private final Map<String, String> values;
    private final boolean isStatic;
    private View first;

    SetupNetworkDetails(SetupNetworkStep step, boolean wired, String ssid, int networkId) {
        this.step = step;
        this.c = step.ctx();
        this.wired = wired;
        this.ssid = ssid;
        ip = new IpConfigLink(c, wired, networkId);
        if (step.isSample()) {
            values = new HashMap<>();
            values.put(NetworkIpSession.IP, "192.168.1.42");
            values.put(NetworkIpSession.MASK, "255.255.255.0");
            values.put(NetworkIpSession.DNS, "192.168.1.1");
            values.put(NetworkIpSession.GATEWAY, "192.168.1.1");
            isStatic = false;
        } else {
            values = ip.read();
            isStatic = ip.isStatic();
        }
        page = new FrameLayout(c);
        Ui.noClip(page);
        boolean up = !wired || !values.isEmpty();
        SetupUi.place(c, page, SetupUi.title(c, wired ? c.getText(R.string.setup_ethernet) : ssid), 96, 176, -1, -1);
        LinearLayout sub = new LinearLayout(c);
        sub.setOrientation(LinearLayout.HORIZONTAL);
        sub.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if (up) {
            sub.addView(SetupNetworkUi.dot(c, Ui.GREEN, 12), new LinearLayout.LayoutParams(Ui.px(c, 12), Ui.px(c, 12)));
        }
        TextView st = HomeUi.label(c, up ? c.getText(R.string.network_connected) : c.getText(R.string.setup_not_connected),
                28, 500, up ? Ui.GREEN : Ui.INK_DIM);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        if (up) sp.leftMargin = Ui.px(c, 14);
        sub.addView(st, sp);
        SetupUi.place(c, page, sub, 96, 256, -1, -1);

        LinearLayout panel = SetupNetworkUi.panel(c);
        boolean firstRow = true;
        if (!wired) {
            SetupNetworkUi.Row ig = new SetupNetworkUi.Row(c, null, c.getText(R.string.network_ignore_network));
            ig.add(new SetupNetworkUi.Chevron(c), 22, 22);
            ig.setOnClickListener(v -> ignore());
            panel.addView(ig);
            panel.addView(SetupNetworkUi.sep(c));
            first = ig;
        }
        SetupNetworkUi.Row man = new SetupNetworkUi.Row(c, null, c.getText(R.string.network_manual_ip));
        SetupNetworkUi.Switch sw = new SetupNetworkUi.Switch(c);
        sw.set(isStatic);
        man.add(sw, 64, 36);
        man.setOnClickListener(v -> openIp());
        panel.addView(man);
        if (first == null) first = man;
        String[] keys = {NetworkIpSession.IP, NetworkIpSession.MASK, NetworkIpSession.DNS, NetworkIpSession.GATEWAY};
        int[] names = {R.string.network_ip_address, R.string.network_mask, R.string.network_dns, R.string.network_gateway};
        for (int i = 0; i < 4; i++) {
            panel.addView(SetupNetworkUi.sep(c));
            SetupNetworkUi.Row r = new SetupNetworkUi.Row(c, null, c.getText(names[i]));
            r.name.setTextColor(Ui.INK_DIM);
            String v = values.get(keys[i]);
            r.setValue(v == null ? NetworkIpSession.NONE : v, Ui.INK_DIM);
            r.add(new SetupNetworkUi.Chevron(c), 22, 22);
            r.setOnClickListener(x -> openIp());
            panel.addView(r);
        }
        SetupUi.place(c, page, panel, 96, 330, 1100, -1);

        // Save (dim): the writes happen on the IP Settings page
        LinearLayout pills = SetupUi.pills(c, page);
        FrameLayout save = SetupUi.pill(c, c.getText(R.string.network_save));
        save.setAlpha(0.4f);
        save.setFocusable(false);
        save.setClickable(false);
        SetupUi.addPill(c, pills, save);
    }

    private void openIp() {
        step.push(new SetupNetworkIp(step, wired, ip, values, isStatic));
    }

    private void ignore() {
        String name = ssid == null ? "" : ssid;
        step.choice(c.getString(R.string.network_ignore_choice, name), false,
                new CharSequence[] {c.getText(R.string.network_confirm), c.getText(R.string.network_cancel)}, i -> {
                    if (i != 0 || step.blocked("forget network in use")) return;
                    WifiConfiguration cf = ip.currentConfig();
                    if (cf == null) return;
                    Log.i(TAG, "setup network write forget network in use");
                    step.link().forget(cf.networkId, new WifiManager.ActionListener() {
                        @Override public void onSuccess() { Log.i(TAG, "setup network write forget result=ok"); }
                        @Override public void onFailure(int reason) { Log.w(TAG, "setup network write forget result=failed " + reason); }
                    });
                    step.pop();
                });
    }

    @Override
    public View view() {
        return page;
    }

    @Override
    public void shown() {
        if (first != null) first.requestFocus();
    }

    @Override
    public void hidden() {
    }

    @Override
    public boolean key(KeyEvent e) {
        return false;
    }
}
