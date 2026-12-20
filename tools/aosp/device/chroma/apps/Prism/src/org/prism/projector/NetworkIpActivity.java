package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.net.ConnectivityManager;
import android.net.EthernetManager;
import android.net.EthernetNetworkManagementException;
import android.net.EthernetNetworkUpdateRequest;
import android.net.InetAddresses;
import android.net.IpConfiguration;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.StaticIpConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.OutcomeReceiver;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.prism.projector.core.NetworkIpSession;
import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.NetworkWifiSession.Active;

/**
 * VAVA's network details (fragment_wired): NetStateFragment for the Wi-Fi network in use (extra
 * {@link #EXTRA_NETWORK_ID}) and WiredStateFragment for Ethernet ({@link #EXTRA_WIRED}). Rows (network_info_item):
 * Wi-Fi only "Ignore this network?", then "Manually configure IP" with its switch, then "- IP address", "- Subnet
 * mask", "- DNS server", "- Gateway" (selectable only while the switch is on), then Save.
 *
 * <p>The title reads "Wired Network" on both, as VAVA's (its fragment never sets the title). All the state lives in
 * one {@link NetworkIpSession} ({@link #session}, VAVA's singleton StaticIPState) shared with the digit screens. Read on
 * open; writes only as VAVA: forget (Ignore, confirmed), DHCP when the switch is turned off, static on Save. Back
 * writes nothing.
 */
public class NetworkIpActivity extends Activity implements HardwareGuard.Listener {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    static final String EXTRA_WIRED = "wired", EXTRA_NETWORK_ID = "networkId", EXTRA_SSID = "ssid";
    private static final String TAG = NetworkActivity.TAG;
    private static final int DIVIDER = Ui.LINE;

    /** VAVA StaticIPState: one per process, read by the digit screens. */
    static final NetworkIpSession session = new NetworkIpSession();

    private boolean wired;
    private int networkId = -1;
    private String ssid;
    private WifiManager wm;
    private IpConfigLink link;
    private ConnectivityManager cm;
    private Active openedOn;
    private boolean written;
    private LinearLayout list;
    private LinearLayout root;
    private TextView save;
    private NetworkActivity.SwitchView sw;
    private final List<Row> valueRows = new ArrayList<>();
    private NetworkActivity.Confirm confirm;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Active now = NetworkActivity.active(c);
            if (NetworkWifiSession.closeOnChange(openedOn, now)) {
                Log.i(TAG, "network ip screen closed: active network is now " + now);
                finish();
                return;
            }
            session.refresh(read());
            show();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        wm = getSystemService(WifiManager.class);
        cm = getSystemService(ConnectivityManager.class);
        wired = getIntent().getBooleanExtra(EXTRA_WIRED, false);
        networkId = getIntent().getIntExtra(EXTRA_NETWORK_ID, -1);
        ssid = getIntent().getStringExtra(EXTRA_SSID);
        openedOn = NetworkActivity.active(this);
        link = new IpConfigLink(this, wired, networkId);
        if (!wired && networkId < 0) {
            WifiConfiguration c = currentConfig();
            if (c != null) networkId = link.networkId = c.networkId;
        }
        session.open(isStatic(), read());
        build();
        show();
        Log.i(TAG, "network ip screen opened, " + (wired ? "wired" : "wifi") + " static=" + session.isStaticOpened()
                + " ip=" + session.value(NetworkIpSession.IP) + " ipv6only=" + ipv6Only());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Reading
    // ---------------------------------------------------------------------------------------------------------

    private WifiConfiguration currentConfig() { return link.currentConfig(); }

    private Map<String, String> read() { return link.read(); }

    private boolean ipv6Only() { return link.ipv6Only(); }

    private boolean isStatic() { return link.isStatic(); }

    private IpConfiguration base() { return link.base(); }

    private void write(IpConfiguration ipc, String what, IpConfigLink.Done done) {
        written = true;
        link.write(ipc, what, done);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Writing (only from the user's OK)
    // ---------------------------------------------------------------------------------------------------------

    /** VAVA setStaticIp(false): DHCP at once, then back; a failed write shows VAVA's save-failure toast. */
    private void saveDhcp() {
        IpConfiguration ipc = base();
        ipc.setIpAssignment(IpConfiguration.IpAssignment.DHCP);
        ipc.setStaticIpConfiguration(null);
        Context app = getApplicationContext();     // the toast outlives this screen (it closes at once, as VAVA's)
        write(ipc, "ip_assignment=dhcp", ok -> {
            if (!ok) NetworkActivity.plainToast(app, app.getString(R.string.network_unknown_error));
        });
        finish();
    }

    /** VAVA saveConfig: static with the staged values; errors as VAVA's toasts. */
    private void saveStatic() {
        NetworkIpSession.SaveResult r = session.save();
        if (r.write != NetworkIpSession.Write.STATIC) {
            if (r.error != null) {
                NetworkActivity.plainToast(this, getString(errorText(r.error)));
                NetworkActivity.plainToast(this, getString(wired ? R.string.network_invalid_ip : R.string.network_static_ip_failed));
            }
            return;
        }
        StaticIpConfiguration s = new StaticIpConfiguration.Builder()
                .setIpAddress(new LinkAddress(InetAddresses.parseNumericAddress(r.ip), r.prefix))
                .setGateway(InetAddresses.parseNumericAddress(r.gateway))
                .setDnsServers(Collections.singletonList(InetAddresses.parseNumericAddress(r.dns)))
                .build();
        IpConfiguration ipc = base();
        ipc.setIpAssignment(IpConfiguration.IpAssignment.STATIC);
        ipc.setStaticIpConfiguration(s);
        write(ipc, "ip_assignment=static prefix=" + r.prefix, ok -> {
            if (ok) {
                session.saved();
                finish();
            } else {
                NetworkActivity.plainToast(this, getString(R.string.network_unknown_error));
            }
        });
    }

    static int errorText(NetworkIpSession.Error e) {
        switch (e) {
            case INVALID_GATEWAY: return R.string.network_invalid_gateway;
            case INVALID_DNS: return R.string.network_invalid_dns;
            default: return R.string.network_invalid_ip;
        }
    }

    private void ignore() {
        String name = ssid != null ? ssid : (currentConfig() != null ? NetworkWifiSession.unquote(currentConfig().SSID) : "");
        confirm = NetworkActivity.Confirm.show(this, root, getString(R.string.network_ignore_choice, name),
                new CharSequence[] {getString(R.string.network_confirm), getString(R.string.network_cancel)}, index -> {
                    if (index != 0) {
                        if (!valueRows.isEmpty()) list.getChildAt(0).requestFocus();
                        return;
                    }
                    WifiConfiguration c = currentConfig();
                    written = true;
                    if (c != null) {
                        Log.i(TAG, "network write forget network in use");
                        wm.forget(c.networkId, new WifiManager.ActionListener() {
                            @Override
                            public void onSuccess() {
                                Log.i(TAG, "network write forget result=ok");
                            }

                            @Override
                            public void onFailure(int reason) {
                                Log.w(TAG, "network write forget result=failed " + reason);
                            }
                        });
                    }
                    finish();
                });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Layout
    // ---------------------------------------------------------------------------------------------------------

    /** One network_info_item. */
    private final class Row {
        final LinearLayout view;
        final TextView name, value;
        final Chevron chevron;
        final boolean titled;

        Row(String label, boolean titled, boolean withSwitch) {
            this.titled = titled;
            Context c = NetworkIpActivity.this;
            view = new LinearLayout(c);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setBackground(NetworkActivity.itemBg(c));
            view.setFocusable(true);
            view.setClickable(true);
            view.setAlpha(0.8f);
            name = new TextView(c);
            name.setText(label);
            name.setSingleLine(true);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            np.setMarginStart(Ui.px(c, 40));
            view.addView(name, np);
            value = new TextView(c);
            value.setSingleLine(true);
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            view.addView(value, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            chevron = new Chevron(c);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 28));
            cp.setMarginStart(Ui.px(c, 30));
            cp.setMarginEnd(Ui.px(c, 40));
            if (withSwitch) {
                sw = new NetworkActivity.SwitchView(c);
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.px(c, 78), Ui.px(c, 46));
                sp.setMarginEnd(Ui.px(c, 40));
                view.addView(sw, sp);
            } else {
                view.addView(chevron, cp);
            }
            if (!titled) chevron.setVisibility(View.GONE);
            view.setOnFocusChangeListener((v, has) -> paint());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 100));
            list.addView(view, lp);
            View d = new View(c);
            d.setBackgroundColor(DIVIDER);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 2));
            dp.setMargins(Ui.px(c, 40), 0, Ui.px(c, 40), 0);
            list.addView(d, dp);
            paint();
        }

        /** VAVA NetStateAdapter: focused rows scale up (1.02) in the glass focus look, full alpha, white; titled rows
         *  follow the switch. */
        void paint() {
            boolean f = view.isFocused();
            boolean usable = !titled || session.isSwitchOn();
            Grow.set(view, f ? 1.02f : 1f);
            view.setAlpha(f ? 1f : 0.8f);
            int color = f ? Color.WHITE : (usable ? Ui.INK_ON : Ui.INK_OFF);
            name.setTextColor(color);
            value.setTextColor(color);
            Ui.text(name, titled ? (f ? 30 : 28) : (f ? 32 : 28));
            Ui.text(value, f ? 30 : 28);
            chevron.bold = f;
            chevron.setAlpha(f ? 1f : (usable ? 0.8f : 0.5f));
            chevron.invalidate();
        }
    }

    private void build() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.SCREEN);
        root.setClipChildren(false);
        setContentView(root);
        cover = new Ui.ChildCover(this, findViewById(android.R.id.content));
        TextView title = new TextView(this);
        title.setText(R.string.network_wired);      // VAVA's fragment_wired default, never changed (also for Wi-Fi)
        title.setTextColor(Ui.INK_ON);
        Ui.text(title, 40, 600);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(this, 110);
        tp.setMarginStart(Ui.px(this, 160));
        root.addView(title, tp);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(this, 32);
        lp.setMarginStart(Ui.px(this, 120));
        lp.setMarginEnd(Ui.px(this, 120));
        root.addView(scroll, lp);

        Row first = null;
        if (!wired) {
            Row ig = new Row(getString(R.string.network_ignore_network), false, false);
            ig.view.setOnClickListener(v -> ignore());
            first = ig;
        }
        Row manual = new Row(getString(R.string.network_manual_ip), false, true);
        manual.view.setOnClickListener(v -> toggleManual());
        if (first == null) first = manual;
        int[] titles = {R.string.network_ip_address, R.string.network_mask, R.string.network_dns, R.string.network_gateway};
        for (int i = 0; i < 4; i++) {
            final String key = NetworkIpSession.KEYS.get(i);
            Row r = new Row("- " + getString(titles[i]), true, false);
            r.view.setOnClickListener(v -> steps(key));
            valueRows.add(r);
        }
        save = NetworkActivity.button(this, R.string.network_save, 32);
        save.setOnClickListener(v -> saveStatic());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110));
        sp.topMargin = Ui.px(this, 60);
        sp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(save, sp);
        first.view.requestFocus();
    }

    /** The values, the switch, which rows can take the focus, and the Save button (VAVA adapter.config). */
    private void show() {
        sw.set(session.isSwitchOn(), sw.isAttachedToWindow());
        for (int i = 0; i < valueRows.size(); i++) {
            Row r = valueRows.get(i);
            r.value.setText(session.value(NetworkIpSession.KEYS.get(i)));
            r.view.setFocusable(session.isSwitchOn());
            r.paint();
        }
        boolean can = session.canSave();
        save.setFocusable(can);
        save.setAlpha(can ? 1f : 0.5f);
        save.setTextColor(can ? Ui.buttonInk() : android.content.res.ColorStateList.valueOf(Ui.INK_OFF));
    }

    private void toggleManual() {
        if (ipv6Only()) {
            NetworkActivity.toast(this, "Ipv6 not support");      // VAVA's own text, not translated
            return;
        }
        if (session.isSwitchOn()) {
            session.switchOff();
            sw.set(false, true);
            saveDhcp();
            return;
        }
        session.switchOn();
        Log.i(TAG, "network ip manual on (staged, nothing written)");
        show();
    }

    private void steps(String key) {
        if (!session.isSwitchOn()) return;
        Intent i = new Intent(this, NetworkAddressActivity.class);
        i.putExtra(NetworkAddressActivity.EXTRA_QUEUE, NetworkIpSession.queue(key).toArray(new String[0]));
        i.putExtra(NetworkAddressActivity.EXTRA_INDEX, 0);
        startActivity(i);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        registerReceiver(receiver, f);
        if (NetworkActivity.hooked) HardwareGuard.get(this).start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        show();      // VAVA onResume refreshStaticIp: the values the digit screens stored
    }

    @Override
    protected void onStop() {
        unregisterReceiver(receiver);
        HardwareGuard.get(this).stop(this);
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (confirm != null && confirm.isShowing()) {
            confirm.dismiss();
            list.getChildAt(0).requestFocus();
            return;
        }
        if (session.isWaiting() || session.isChanged()) Log.i(TAG, "network ip screen closed, staged change dropped (nothing written)");
        if (!written) Log.i(TAG, "network ip screen closed, nothing written");
        super.onBackPressed();
    }

    /** VAVA's network_info_item chevron (7x14dp, white; bolder while focused). */
    private static final class Chevron extends View {
        boolean bold;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Chevron(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(Color.WHITE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0) return;
            float sw = w * (bold ? 0.28f : 0.18f);
            paint.setStrokeWidth(sw);
            path.reset();
            path.moveTo(sw, sw);
            path.lineTo(w - sw, h / 2f);
            path.lineTo(sw, h - sw);
            cv.drawPath(path, paint);
        }
    }

    // One panel on screen at a time (Ui.ChildCover): hidden while a screen started from here is on top, shown again
    // with the same row focused when it is gone.
    @Override
    public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        if (cover != null) cover.opening();
        try {
            super.startActivityForResult(intent, requestCode, options);
        } catch (RuntimeException e) {
            if (cover != null) cover.cancel();
            throw e;
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (cover != null) cover.windowFocus(hasFocus);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (cover != null) cover.paused();
    }
}
