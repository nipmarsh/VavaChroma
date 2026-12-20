package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.NetworkWifiSession.Active;
import org.prism.projector.core.NetworkWifiSession.ApState;

/**
 * VAVA's Wi-Fi screen (WifiActivity / WiFiFragment, fragment_wifi), in Prism's dark glass look: "Wi-Fi" and the
 * switch on the left (a slightly lighter column, 3/10 of the width), the access point list on near-black (7/10), or,
 * with Wi-Fi off, the dish picture and VAVA's tip.
 * The list holds the access points with a level above 0 in settingslib's order, then Refresh and Add network.
 *
 * <p>Writes only on the user's OK, as VAVA: the switch (setWifiEnabled), connecting to a saved / open / new network,
 * forgetting a saved one. Nothing on open or Back. The screen closes when Ethernet takes over (NetListenActivity).
 */
public class NetworkWifiActivity extends Activity implements HardwareGuard.Listener {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    private static final String TAG = NetworkActivity.TAG;
    /** settingslib WifiTracker's scan interval while the screen is shown. */
    private static final long SCAN_MS = 10_000;

    /** VAVA WiFiFragment.lastPosition: static, kept between openings. */
    private static int lastPosition;
    /**
     * The focused row's key (the network's SSID, or "action:" and the action's text), kept with lastPosition: a new
     * scan reorders the list (the network just joined goes first), and Back from its password or details screen then
     * found another network at the old position. Index only when the key is gone, as VAVA.
     */
    private static String lastKey;
    private final List<String> keys = new ArrayList<>();

    private WifiManager wm;
    private WifiLink link;
    private final NetworkWifiSession session = new NetworkWifiSession();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private NetworkActivity.SwitchView sw;
    private ScrollView listScroll;
    private LinearLayout list;
    private LinearLayout closed;
    private LinearLayout root;
    private NetworkActivity.Confirm confirm;
    private Active openedOn;
    private boolean loggedList;
    private final List<View> items = new ArrayList<>();

    private final Runnable rebuild = this::rebuild;
    private final Runnable scan = new Runnable() {
        @Override
        public void run() {
            if (wm.isWifiEnabled()) wm.startScan();
            handler.postDelayed(this, SCAN_MS);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (ConnectivityManager.CONNECTIVITY_ACTION.equals(a)) {
                Active now = NetworkActivity.active(c);
                if (NetworkWifiSession.closeOnChange(openedOn, now)) {
                    Log.i(TAG, "network wifi screen closed: active network is now " + now);
                    finish();
                    return;
                }
            }
            if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(a)) showState();
            handler.removeCallbacks(rebuild);
            handler.postDelayed(rebuild, 300);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        link = new WifiLink(this);
        wm = link.manager();
        openedOn = NetworkActivity.active(this);
        session.open(wm.isWifiEnabled());
        build();
        showState();
        rebuild();
        Log.i(TAG, "network wifi screen opened, enabled " + session.isEnabled());
    }

    private void build() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Ui.SCREEN);
        setContentView(root);
        cover = new Ui.ChildCover(this, findViewById(android.R.id.content), this::focusLast);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(0xFF141418);
        left.setClipChildren(false);
        TextView title = new TextView(this);
        title.setText(R.string.network_wifi);
        title.setTextColor(Ui.INK_ON);
        Ui.text(title, 42, 600);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(this, 152);
        tp.setMarginStart(Ui.px(this, 120));
        tp.setMarginEnd(Ui.px(this, 120));
        left.addView(title, tp);
        sw = new NetworkActivity.SwitchView(this);
        sw.setFocusable(true);
        sw.setClickable(true);
        sw.set(session.isEnabled(), false);
        sw.setOnFocusChangeListener((v, has) -> {
            float s = has ? 1.12f : 1f;
            Grow.set(v, s);
        });
        sw.setOnClickListener(v -> toggle());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.px(this, 96), Ui.px(this, 56));
        sp.topMargin = Ui.px(this, 74);
        sp.setMarginStart(Ui.px(this, 120));
        left.addView(sw, sp);
        root.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));

        FrameLayout right = new FrameLayout(this);
        right.setClipChildren(false);
        listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        listScroll.setClipToPadding(false);
        listScroll.setPaddingRelative(Ui.px(this, 80), 0, Ui.px(this, 80), Ui.px(this, 12));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        listScroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = Ui.px(this, 110);
        right.addView(listScroll, lp);

        closed = new LinearLayout(this);
        closed.setOrientation(LinearLayout.VERTICAL);
        closed.setGravity(Gravity.CENTER_HORIZONTAL);
        closed.addView(new NetworkActivity.DishIcon(this), new LinearLayout.LayoutParams(Ui.px(this, 260), Ui.px(this, 260)));
        TextView tip = new TextView(this);
        tip.setText(R.string.network_wifi_off_tip);
        tip.setTextColor(Ui.INK_ON);
        tip.setGravity(Gravity.CENTER);
        Ui.text(tip, 32);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(this, 790), ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.topMargin = Ui.px(this, 60);
        closed.addView(tip, ip);
        right.addView(closed, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 7f));
    }

    /** The switch: VAVA onOpened -> setWifiEnabled(true) and the list; onClosed -> false and the off picture. */
    private void toggle() {
        boolean on = session.toggle();
        sw.set(on, true);
        boolean ok = wm.setWifiEnabled(on);
        Log.i(TAG, "network write wifi_enabled=" + on + " result=" + (ok ? "ok" : "failed"));
        listScroll.setVisibility(on ? View.VISIBLE : View.GONE);
        closed.setVisibility(on ? View.GONE : View.VISIBLE);
        if (!on) clearList();
    }

    /** The switch and the right side follow Wi-Fi's real state (VAVA onWiFiOpened / onWiFiClosed). */
    private void showState() {
        int s = wm.getWifiState();
        boolean on = s == WifiManager.WIFI_STATE_ENABLED || s == WifiManager.WIFI_STATE_ENABLING;
        if (s == WifiManager.WIFI_STATE_ENABLED || s == WifiManager.WIFI_STATE_DISABLED) {
            if (sw.isOn() != on) sw.set(on, true);
        }
        boolean shown = sw.isOn();
        listScroll.setVisibility(shown ? View.VISIBLE : View.GONE);
        closed.setVisibility(shown ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter();
        f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.CONFIGURED_NETWORKS_CHANGED_ACTION);
        f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        registerReceiver(receiver, f);
        handler.post(scan);
        if (NetworkActivity.hooked) HardwareGuard.get(this).start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuild();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(receiver);
        handler.removeCallbacks(scan);
        handler.removeCallbacks(rebuild);
        HardwareGuard.get(this).stop(this);
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (confirm != null && confirm.isShowing()) {
            confirm.dismiss();
            focusLast();
            return;
        }
        super.onBackPressed();
    }

    // ---------------------------------------------------------------------------------------------------------
    // The list
    // ---------------------------------------------------------------------------------------------------------

    private void clearList() {
        list.removeAllViews();
        items.clear();
        keys.clear();
    }

    /** VAVA onRefresh: the list again, the focus back on the last focused position. */
    private void rebuild() {
        if (!wm.isWifiEnabled()) {
            boolean listHadFocus = list.hasFocus();
            clearList();
            if (listHadFocus) sw.requestFocus();   // Wi-Fi turned off elsewhere: the focused row is gone, the switch takes it
            return;
        }
        boolean hadFocus = list.hasFocus() || items.isEmpty();
        List<WifiLink.Ap> all = link.scan();
        List<WifiLink.Ap> ordered = WifiLink.ordered(all);
        clearList();
        for (WifiLink.Ap a : ordered) addAp(a);
        addAction(NetworkActivity.ActionIcon.REFRESH, R.string.network_refresh, () -> {
            wm.startScan();
            rebuild();
        });
        addAction(NetworkActivity.ActionIcon.ADD, R.string.network_add_network, () -> NetworkActivity.addNetwork(this));
        if (!loggedList || NetworkActivity.hooked) {
            int connected = 0;
            for (WifiLink.Ap a : ordered) if (a.connected) connected++;
            Log.i(TAG, "network wifi list networks=" + ordered.size() + " scanResults=" + all.size()
                    + " connected=" + connected);
            loggedList = true;
        }
        if (hadFocus && (confirm == null || !confirm.isShowing())) {
            focusLast();
        }
    }

    /** The last focused row again: by its key, else by its position (VAVA's lastPosition). */
    private void focusLast() {
        int at = lastKey == null ? -1 : keys.indexOf(lastKey);
        focusItem(at >= 0 ? at : lastPosition);
    }

    private void focusItem(int i) {
        if (items.isEmpty()) {
            sw.requestFocus();
            return;
        }
        items.get(Math.max(0, Math.min(i, items.size() - 1))).requestFocus();
    }

    /** VAVA wifi_item: 70dp high, the icon at 15dp, the name 14sp, the state text and icon at the right. */
    private LinearLayout item(View icon) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setBackground(NetworkActivity.itemBg(this));
        final int index = items.size();
        r.setOnFocusChangeListener((v, has) -> {
            v.setElevation(has ? 10f : 0f);
            if (!has) return;
            lastPosition = index;
            lastKey = index < keys.size() ? keys.get(index) : null;
        });
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(this, 40), Ui.px(this, 40));
        ip.setMarginStart(Ui.px(this, 30));
        r.addView(icon, ip);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 120));
        rp.bottomMargin = Ui.px(this, Ui.ROW_GAP);
        list.addView(r, rp);
        items.add(r);
        return r;
    }

    private TextView name(LinearLayout r, CharSequence text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        Ui.text(t, 28);
        t.setTextColor(NetworkActivity.ink(Ui.INK_ON, Ui.INK));
        t.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.setMarginStart(Ui.px(this, 30));
        r.addView(t, p);
        return t;
    }

    private void addAction(int kind, int text, Runnable run) {
        LinearLayout r = item(new NetworkActivity.ActionIcon(this, kind));
        keys.add("action:" + getString(text));
        name(r, getString(text));
        r.setOnClickListener(v -> run.run());
    }

    private void addAp(final WifiLink.Ap a) {
        NetworkActivity.WifiIcon icon = new NetworkActivity.WifiIcon(this);
        icon.set(a.caps == null ? 4 : a.level, !NetworkWifiSession.openIcon(a.caps));
        LinearLayout r = item(icon);
        keys.add(a.ssid);
        name(r, a.ssid);
        TextView state = new TextView(this);
        Ui.text(state, 28);
        state.setSingleLine(true);
        state.setTextColor(Ui.valueInk());
        state.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.setMarginEnd(Ui.px(this, 30));
        r.addView(state, sp);
        NetworkActivity.StateIcon si = new NetworkActivity.StateIcon(this);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(this, 40), Ui.px(this, 40));
        ip.setMarginEnd(Ui.px(this, 30));
        r.addView(si, ip);
        ApState s = NetworkWifiSession.apState(a.active, a.connected, a.config != null, WifiLink.disabled(a.config));
        int text = 0, kind = -1;
        switch (s) {
            case CONNECTED: text = R.string.network_connected; kind = NetworkActivity.StateIcon.TICK; break;
            case CONNECTING: text = R.string.network_connecting; kind = NetworkActivity.StateIcon.SPIN; break;
            case SAVED: text = R.string.network_saved; break;
            case CONNECT_FAILED: text = R.string.network_connect_failed; kind = NetworkActivity.StateIcon.CROSS; break;
            case CONNECTION_EXCEPTION: text = R.string.network_connect_exception; kind = NetworkActivity.StateIcon.WARN; break;
            default: break;
        }
        if (text != 0) state.setText(text);
        if (kind >= 0) si.set(kind); else si.setVisibility(View.INVISIBLE);
        r.setOnClickListener(v -> click(a));
    }

    private void click(final WifiLink.Ap a) {
        switch (NetworkWifiSession.click(a.active, a.config != null, a.security)) {
            case DETAILS: {
                Intent i = new Intent(this, NetworkIpActivity.class);
                i.putExtra(NetworkIpActivity.EXTRA_NETWORK_ID, a.config.networkId);
                i.putExtra(NetworkIpActivity.EXTRA_SSID, a.ssid);
                startActivity(i);
                break;
            }
            case CONFIRM_SAVED:
                confirm = NetworkActivity.Confirm.show(this, root, "", new CharSequence[] {
                        getString(R.string.network_save_connect), getString(R.string.network_ignore)}, index -> {
                    if (index == 0) {
                        Log.i(TAG, "network write connect saved network");
                        link.connectSaved(a.config, listener("connect saved"));
                    } else {
                        Log.i(TAG, "network write forget saved network");
                        link.forget(a.config.networkId, listener("forget"));
                    }
                    focusLast();
                });
                break;
            case CONNECT_OPEN: {
                // VAVA connectNoPwd: leaves the current network when it is this one, then adds and joins it
                Log.i(TAG, "network write connect open network");
                link.connectOpen(a.ssid, listener("connect open"));
                break;
            }
            case PASSWORD: {
                Intent i = new Intent(this, NetworkPasswordActivity.class);
                i.putExtra(NetworkPasswordActivity.EXTRA_SSID, a.ssid);
                i.putExtra(NetworkPasswordActivity.EXTRA_SECURITY, a.security);
                startActivity(i);
                break;
            }
        }
    }

    /** VAVA's connect listener: failure toasts "Connect Failed"; either way the focus goes to the first item. */
    private WifiManager.ActionListener listener(final String what) {
        return new WifiManager.ActionListener() {
            @Override
            public void onSuccess() {
                Log.i(TAG, "network write " + what + " result=ok");
                handler.post(() -> focusItem(0));
            }

            @Override
            public void onFailure(int reason) {
                Log.w(TAG, "network write " + what + " result=failed " + reason);
                handler.post(() -> {
                    NetworkActivity.toast(NetworkWifiActivity.this, getString(R.string.network_connect_failed));
                    focusItem(0);
                });
            }
        };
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
