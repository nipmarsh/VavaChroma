package org.prism.projector;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.NetworkWifiSession.ApState;
import org.prism.projector.core.SetupNetworkRules;

import java.util.ArrayList;
import java.util.List;

/**
 * Setup step 3 (mockups 04-08): Ethernet line, Wi-Fi list, and the pages above it (password, saved-network choice,
 * details, IP settings). It changes the network only on the user's OK (connect, ignore, Save); opening a page, Back and
 * a hook look never write. Scans every 5 s while shown; a connection made while the step is open moves on after
 * 1.5 s; the button reads Next while connected, else Skip. The test hook extra {@code net_look}
 * (sample | off | empty | connecting) draws a state from sample data with no receivers, no scan and no write.
 */
final class SetupNetworkStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;

    /** A page above the list. */
    interface Sub {
        View view();

        void shown();

        /** The page leaves (popped, or the step hides): hide the IME, cancel its callbacks, drop typed text. */
        void hidden();

        boolean key(KeyEvent e);
    }

    private final SetupActivity host;
    private final Context c;
    private final WifiLink link;
    private final String look;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout page;        // list page + overlay/sub pages
    private final FrameLayout listPage;
    private final LinearLayout ethPanel, wifiPanel;
    private final ScrollView scroll;
    private final LinearLayout wifiList;
    private final FrameLayout empty;       // Wi-Fi off / searching
    private final TextView emptyTip;
    private final FrameLayout turnOn;
    private final FrameLayout nextPill;
    private final List<View> apRows = new ArrayList<>();
    private SetupNetworkRules.Watch watch;
    private Sub sub;                       // the top page, null = the list
    private final java.util.ArrayDeque<Sub> stack = new java.util.ArrayDeque<>();
    private boolean focusedOnce;
    private View choiceFrom;                // the view that had the focus when a choice window opened
    private FrameLayout dialog;
    private final Ui.Cover choiceCover = new Ui.Cover();        // the list (or page) hidden while the choice shows
    private final List<View> dialogRows = new ArrayList<>();
    private boolean registered, shownNow;
    private String connectingSsid;
    private String focusedSsid;
    private final Runnable advance;
    private final Runnable connectTimeout = () -> {
        connectingSsid = null;
        rebuild();
    };
    private final Runnable rebuild = this::rebuild;
    private final Runnable scanTick = new Runnable() {
        @Override
        public void run() {
            if (link.isEnabled()) link.startScan();
            main.postDelayed(this, SetupNetworkRules.SCAN_MS);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent i) {
            main.removeCallbacks(rebuild);
            main.postDelayed(rebuild, 300);
            if (watch != null && sub == null && dialog == null) {
                boolean now = link.connected();
                if (watch.update(now)) {
                    Log.i(TAG, "setup network connected, moving on in " + SetupNetworkRules.ADVANCE_MS + " ms");
                    main.removeCallbacks(advance);
                    main.postDelayed(advance, SetupNetworkRules.ADVANCE_MS);
                }
                if (!now) {
                    main.removeCallbacks(advance);
                    watch.lost();
                }
            }
        }
    };

    SetupNetworkStep(SetupActivity host) {
        this.host = host;
        c = host;
        link = new WifiLink(c);
        look = host.hookExtra("net_look");
        page = new FrameLayout(c);
        Ui.noClip(page);
        listPage = new FrameLayout(c);
        Ui.noClip(listPage);
        page.addView(listPage, new FrameLayout.LayoutParams(-1, -1));
        SetupUi.place(c, listPage, SetupUi.title(c, c.getText(R.string.setup_network_title)), 96, 176, -1, -1);

        ethPanel = SetupNetworkUi.panel(c);
        SetupUi.place(c, listPage, ethPanel, 96, 300, 1100, -1);
        TextView h2 = HomeUi.label(c, c.getText(R.string.network_wifi), 26, 600, Ui.INK_DIM);
        SetupUi.place(c, listPage, h2, 100, 420, -1, -1);
        wifiPanel = SetupNetworkUi.panel(c);
        scroll = new Ui.PanelScroll(c, Ui.px(c, 10));        // clips rows to the panel (SetupNetworkUi.panel's padding)
        wifiList = new LinearLayout(c);
        wifiList.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(wifiList);
        scroll.addView(wifiList, new ViewGroup.LayoutParams(-1, -2));
        wifiPanel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        SetupUi.place(c, listPage, wifiPanel, 96, 466, 1100, -1);

        empty = new FrameLayout(c);
        Ui.noClip(empty);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(new NetworkActivity.DishIcon(c), new LinearLayout.LayoutParams(Ui.px(c, 200), Ui.px(c, 200)));
        emptyTip = HomeUi.label(c, c.getText(R.string.network_wifi_off_tip), 26, 500, Ui.INK_DIM);
        emptyTip.setSingleLine(false);
        emptyTip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Ui.px(c, 760), ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(c, 24);
        col.addView(emptyTip, tp);
        turnOn = SetupUi.pill(c, c.getText(R.string.setup_wifi_turn_on));
        turnOn.setOnClickListener(v -> turnOnWifi());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, Ui.px(c, 76));
        bp.topMargin = Ui.px(c, 36);
        col.addView(turnOn, bp);
        empty.addView(col, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL));
        SetupUi.place(c, listPage, empty, 96, 480, 1100, 420);

        LinearLayout pills = SetupUi.pills(c, listPage);
        nextPill = SetupUi.pill(c, c.getText(R.string.setup_skip));
        nextPill.setOnClickListener(v -> host.next());
        SetupUi.addPill(c, pills, nextPill);
        advance = host::next;
        rebuild();
    }

    private boolean sample() {
        return look != null;
    }

    /**
     * Every network write asks this first. True = do not write: a sample look skips it silently, the hook's dry run
     * logs {@code setup dry network <action>} instead.
     */
    boolean blocked(String action) {
        switch (SetupNetworkRules.guard(sample(), host.dryRun())) {
            case SAMPLE:
                return true;
            case DRY:
                Log.i(TAG, "setup dry network " + action);
                return true;
            default:
                return false;
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // The list
    // ---------------------------------------------------------------------------------------------------------

    /** A row's data, from the real scan or from the sample. */
    private static final class Item {
        String ssid;
        int level;
        boolean secure, saved, connected, active;
        ApState state = ApState.NONE;
        WifiLink.Ap ap;
    }

    private List<Item> items() {
        List<Item> out = new ArrayList<>();
        if (sample()) {
            if ("off".equals(look) || "empty".equals(look)) return out;
            Object[][] s = {{"Home", 4, true, false, true}, {"Studio 5G", 4, true, false, false}, {"Office", 3, true, true, false},
                    {"Guest", 3, false, false, false}, {"Atelier", 2, true, false, false}, {"Neighbour-2.4", 1, true, false, false}};
            for (Object[] r : s) {
                Item it = new Item();
                it.ssid = (String) r[0];
                it.level = (Integer) r[1];
                it.secure = (Boolean) r[2];
                it.saved = (Boolean) r[3];
                it.connected = it.active = (Boolean) r[4];
                if ("connecting".equals(look) && it.ssid.equals("Home")) it.connected = false;
                it.state = NetworkWifiSession.apState(it.active, it.connected, it.saved, NetworkWifiSession.Disabled.NO);
                out.add(it);
            }
            return out;
        }
        for (WifiLink.Ap a : WifiLink.ordered(link.scan())) {
            Item it = new Item();
            it.ssid = a.ssid;
            it.level = a.level;
            it.secure = a.security != NetworkWifiSession.SECURITY_NONE;
            it.saved = a.config != null;
            it.connected = a.connected;
            it.active = a.active;
            ApState st = NetworkWifiSession.apState(a.active, a.connected, a.config != null, WifiLink.disabled(a.config));
            if (a.ssid.equals(connectingSsid)) {
                if (SetupNetworkRules.stillConnecting(true, st)) {
                    if (st != ApState.CONNECTING) st = ApState.CONNECTING;
                } else {
                    connectingSsid = null;          // connected, or disabled (wrong password): Settings' state shows
                    main.removeCallbacks(connectTimeout);
                }
            }
            it.state = st;
            it.ap = a;
            out.add(it);
        }
        return out;
    }

    private boolean ethernetUp() {
        return !sample() && link.ethernetConnected();
    }

    private void rebuild() {
        View f = listPage.findFocus();
        String keepSsid = null;
        if (f != null && f.getTag() instanceof Item) focusedSsid = keepSsid = ((Item) f.getTag()).ssid;
        boolean ethFocused = f != null && "eth".equals(f.getTag());
        // Ethernet line
        ethPanel.removeAllViews();
        boolean up = ethernetUp();
        SetupNetworkUi.Row er = new SetupNetworkUi.Row(c, new HomeUi.Glyph(c, HomeUi.G_ETHERNET, Ui.INK_ON, 1.8f),
                c.getText(R.string.setup_ethernet));
        if (up) {
            er.dotFirst(SetupNetworkUi.dot(c, Ui.GREEN, 12));
            er.connected(c.getText(R.string.network_connected));
        } else {
            er.setValue(c.getText(R.string.setup_not_connected), Ui.INK_DIM);
        }
        er.setTag("eth");
        er.setFocusable(up);        // "Not connected" has nothing to open
        er.setOnClickListener(v -> {
            if (up) openDetails(true, null, -1);
        });
        ethPanel.addView(er);
        if (ethFocused) er.requestFocus();

        // Wi-Fi
        boolean on = sample() ? !"off".equals(look) : link.isEnabled();
        List<Item> list = on ? items() : new ArrayList<Item>();
        wifiList.removeAllViews();
        apRows.clear();
        boolean any = !list.isEmpty();
        for (int i = 0; i < list.size(); i++) {
            Item it = list.get(i);
            if (i > 0) wifiList.addView(SetupNetworkUi.sep(c));
            SetupNetworkUi.Row r = new SetupNetworkUi.Row(c, glyph(it.level), it.ssid);
            r.setTag(it);
            switch (it.state) {          // the texts Settings > Network shows
                case CONNECTED:
                    r.dotFirst(SetupNetworkUi.dot(c, Ui.GREEN, 12));
                    r.connected(c.getText(R.string.network_connected));
                    break;
                case CONNECTING:
                    r.setValue(c.getText(R.string.network_connecting), Ui.INK_DIM);
                    break;
                case SAVED:
                    r.setValue(c.getText(R.string.network_saved), Ui.INK_DIM);
                    break;
                case CONNECT_FAILED:
                    r.setValue(c.getText(R.string.network_connect_failed), Ui.INK_DIM);
                    break;
                case CONNECTION_EXCEPTION:
                    r.setValue(c.getText(R.string.network_connect_exception), Ui.INK_DIM);
                    break;
                default:
                    break;
            }
            if (it.secure) r.add(new SetupNetworkUi.Lock(c), 26, 26);
            r.setOnClickListener(v -> click(it));
            wifiList.addView(r);
            apRows.add(r);
        }
        wifiPanel.setVisibility(any ? View.VISIBLE : View.GONE);
        scroll.getLayoutParams().height = any ? Math.min(Ui.px(c, 436), list.size() * Ui.px(c, 69)) : 0;
        scroll.requestLayout();
        empty.setVisibility(any ? View.GONE : View.VISIBLE);
        emptyTip.setVisibility(on ? View.GONE : View.VISIBLE);
        turnOn.setVisibility(on ? View.GONE : View.VISIBLE);
        boolean connected = false;
        if (sample()) {
            for (Item it : list) if (it.state == ApState.CONNECTED) connected = true;
        } else {
            connected = link.connected();
        }
        ((TextView) nextPill.getTag()).setText(SetupNetworkRules.nextLabel(connected) ? c.getText(R.string.setup_next)
                : c.getText(R.string.setup_skip));
        if (shownNow && sub == null && dialog == null) {
            if (keepSsid != null) {
                // the rows were recreated: the focus stays on the same network, by name
                View same = null;
                for (View v : apRows) {
                    if (keepSsid.equals(((Item) v.getTag()).ssid)) same = v;
                }
                if (same == null && !apRows.isEmpty()) same = apRows.get(0);
                if (same != null) {
                    same.requestFocus();
                    return;
                }
            }
            restoreFocus();
        }
    }

    private HomeUi.Glyph glyph(int level) {
        HomeUi.Glyph g = new HomeUi.Glyph(c, HomeUi.G_WIFI, Ui.INK_ON, 2.2f);
        g.set(HomeUi.G_WIFI, Math.max(1, Math.min(3, (level * 3 + 3) / 4)), false);
        return g;
    }

    private void restoreFocus() {
        View cur = listPage.findFocus();
        if (focusedOnce && cur != null && cur.isAttachedToWindow()) return;
        focusedOnce = true;
        if (focusedSsid != null) {
            for (View v : apRows) {
                if (v.getTag() instanceof Item && focusedSsid.equals(((Item) v.getTag()).ssid)) {
                    v.requestFocus();
                    return;
                }
            }
        }
        if (!apRows.isEmpty()) apRows.get(0).requestFocus();
        else if (turnOn.getVisibility() == View.VISIBLE) turnOn.requestFocus();
        else nextPill.requestFocus();
    }

    private void turnOnWifi() {
        if (blocked("wifi_enabled=true")) return;
        Log.i(TAG, "setup network write wifi_enabled=true");
        link.setEnabled(true);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Clicks
    // ---------------------------------------------------------------------------------------------------------

    private void click(Item it) {
        focusedSsid = it.ssid;          // the focus returns to this row when the page or window closes
        NetworkWifiSession.Click k = NetworkWifiSession.click(it.active, it.saved,
                it.secure ? (it.ap != null ? it.ap.security : NetworkWifiSession.SECURITY_PSK) : NetworkWifiSession.SECURITY_NONE);
        switch (k) {
            case DETAILS:
                openDetails(false, it, it.ap != null && it.ap.config != null ? it.ap.config.networkId : -1);
                break;
            case CONFIRM_SAVED:
                savedDialog(it);
                break;
            case CONNECT_OPEN:
                connectOpen(it);
                break;
            case PASSWORD:
                push(new SetupNetworkForm(this, it.ssid, it.ap != null ? it.ap.security : NetworkWifiSession.SECURITY_PSK));
                break;
        }
    }

    private void openDetails(boolean wired, Item it, int networkId) {
        push(new SetupNetworkDetails(this, wired, it == null ? null : it.ssid, networkId));
    }

    private WifiManager.ActionListener listener(String what) {
        return new WifiManager.ActionListener() {
            @Override
            public void onSuccess() {
                Log.i(TAG, "setup network write " + what + " result=ok");
            }

            @Override
            public void onFailure(int reason) {
                Log.w(TAG, "setup network write " + what + " result=failed " + reason);
                main.post(() -> {
                    connectingSsid = null;
                    NetworkActivity.toast(c, c.getString(R.string.network_connect_failed));
                    rebuild();
                });
            }
        };
    }

    private void connectOpen(Item it) {
        if (blocked("connect open network")) return;
        Log.i(TAG, "setup network write connect open network");
        connecting(it.ssid);
        link.connectOpen(it.ssid, listener("connect open"));
        rebuild();
    }

    private void connectSaved(Item it) {
        if (it.ap == null && !sample()) return;
        if (blocked("connect saved network")) return;
        if (it.ap.config == null) return;
        Log.i(TAG, "setup network write connect saved network");
        connecting(it.ssid);
        link.connectSaved(it.ap.config, listener("connect saved"));
        rebuild();
    }

    private void forgetSaved(Item it) {
        if (it.ap == null && !sample()) return;
        if (blocked("forget saved network")) return;
        if (it.ap.config == null) return;
        Log.i(TAG, "setup network write forget saved network");
        link.forget(it.ap.config.networkId, listener("forget"));
    }

    /** Called by the password page after it asked to connect. */
    void connecting(String ssid) {
        connectingSsid = ssid;
        main.removeCallbacks(connectTimeout);
        main.postDelayed(connectTimeout, SetupNetworkRules.CONNECT_MS);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Pages and the dialog above the list
    // ---------------------------------------------------------------------------------------------------------

    Context ctx() {
        return c;
    }

    WifiLink link() {
        return link;
    }

    boolean isSample() {
        return sample();
    }

    SetupActivity host() {
        return host;
    }

    void push(Sub s) {
        main.removeCallbacks(advance);         // a page is open: do not move on underneath it
        View under = sub == null ? listPage : sub.view();
        under.setVisibility(View.INVISIBLE);
        ((ViewGroup) under).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.push(s);
        sub = s;
        page.addView(s.view(), new FrameLayout.LayoutParams(-1, -1));
        s.shown();
    }

    void pop() {
        if (sub == null) return;
        sub.hidden();
        page.removeView(sub.view());
        stack.pop();
        sub = stack.peek();
        View top = sub == null ? listPage : sub.view();
        top.setVisibility(View.VISIBLE);
        ((ViewGroup) top).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (sub == null) {
            rebuild();
            restoreFocus();
        } else {
            sub.shown();
        }
    }

    /** The glass choice window of mockup 06 over the list (or over a page), which is hidden meanwhile (one panel at a
     *  time): header, then rows. */
    void choice(CharSequence header, boolean glyphHeader, CharSequence[] rows, java.util.function.IntConsumer picked) {
        if (dialog != null) return;
        main.removeCallbacks(advance);
        choiceFrom = (sub == null ? listPage : sub.view()).findFocus();
        FrameLayout d = new FrameLayout(c);
        Ui.noClip(d);
        View dim = new View(c);
        dim.setBackgroundColor(0xB8050508);
        d.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout dlg = new LinearLayout(c);
        dlg.setOrientation(LinearLayout.VERTICAL);
        int ph = Ui.px(c, 28);
        dlg.setPadding(ph, Ui.px(c, 36), ph, Ui.px(c, 28));
        dlg.setBackground(Ui.shape(0xEB24242A, Ui.fx(c, 32), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x1FFFFFFF));
        Ui.noClip(dlg);
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.px(c, 10), 0, Ui.px(c, 10), Ui.px(c, 18));
        if (glyphHeader) {
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(Ui.px(c, 40), Ui.px(c, 40));
            gp.rightMargin = Ui.px(c, 18);
            head.addView(glyph(3), gp);
        }
        TextView ht = HomeUi.label(c, header, 36, 700, Ui.INK_ON);
        ht.setSingleLine(false);
        head.addView(ht);
        dlg.addView(head);
        dialogRows.clear();
        for (int i = 0; i < rows.length; i++) {
            final int idx = i;
            TextView r = HomeUi.label(c, rows[i], 28, 500, Ui.INK_ON);
            r.setGravity(Gravity.CENTER);
            r.setFocusable(true);
            r.setClickable(true);
            r.setDefaultFocusHighlightEnabled(false);
            android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
            float rad = Ui.fx(c, 20);
            bg.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, rad, Ui.px(c, 3), HomeUi.RING_FOCUS));
            bg.addState(new int[] {}, Ui.shape(0x0FFFFFFF, rad, Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x14FFFFFF));
            r.setBackground(bg);
            r.setOnClickListener(v -> {
                closeChoice();
                picked.accept(idx);
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, Ui.px(c, 72));
            if (i > 0) rp.topMargin = Ui.px(c, 12);
            dlg.addView(r, rp);
            dialogRows.add(r);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, 600), -2, Gravity.CENTER_VERTICAL | Gravity.START);
        lp.leftMargin = Ui.px(c, 660);
        d.addView(dlg, lp);
        dialog = d;
        choiceCover.hide(sub == null ? listPage : sub.view());
        page.addView(d, new FrameLayout.LayoutParams(-1, -1));
        ((ViewGroup) (sub == null ? listPage : sub.view())).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (!dialogRows.isEmpty()) dialogRows.get(0).requestFocus();
    }

    private void savedDialog(Item it) {
        choice(it.ssid, true, new CharSequence[] {c.getText(R.string.network_save_connect), c.getText(R.string.network_ignore)},
                i -> {
                    if (i == 0) connectSaved(it);
                    else forgetSaved(it);
                });
    }

    void closeChoice() {
        if (dialog == null) return;
        page.removeView(dialog);
        dialog = null;
        ((ViewGroup) (sub == null ? listPage : sub.view())).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        choiceCover.show();
        if (choiceFrom != null && choiceFrom.isAttachedToWindow() && choiceFrom.isFocusable()) choiceFrom.requestFocus();
        else if (sub == null) restoreFocus();
        else sub.shown();
        choiceFrom = null;
    }

    // ---------------------------------------------------------------------------------------------------------
    // SetupStep
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public View view() {
        return page;
    }

    @Override
    public void shown() {
        shownNow = true;
        if (connectingSsid != null) {
            main.removeCallbacks(connectTimeout);
            main.postDelayed(connectTimeout, SetupNetworkRules.CONNECT_MS);
        }
        if (!sample() && !registered) {
            IntentFilter f = new IntentFilter();
            f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.CONFIGURED_NETWORKS_CHANGED_ACTION);
            f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
            c.registerReceiver(receiver, f);
            registered = true;
            watch = new SetupNetworkRules.Watch(link.connected());
            main.post(scanTick);
        }
        Log.i(TAG, "setup network shown connected=" + (sample() ? "look:" + look : Boolean.toString(link.connected())));
        rebuild();
        if (sub != null) {
            sub.shown();
        } else {
            // the window gives its own first focus after this call: ask again once it has
            main.post(() -> {
                if (sub == null && dialog == null && shownNow) {
                    focusedOnce = false;
                    restoreFocus();
                }
            });
        }
    }

    @Override
    public void hidden() {
        shownNow = false;
        main.removeCallbacks(advance);
        main.removeCallbacks(scanTick);
        main.removeCallbacks(rebuild);
        main.removeCallbacks(connectTimeout);
        for (Sub s : stack) s.hidden();         // the IME, its delayed show and the typed password go with the step
        if (registered) {
            try { c.unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
            registered = false;
        }
    }

    @Override
    public boolean key(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (dialog != null) {
                if (e.getAction() == KeyEvent.ACTION_UP) closeChoice();
                return true;
            }
            if (sub != null) {
                if (sub.key(e)) return true;
                if (e.getAction() == KeyEvent.ACTION_UP) pop();
                return true;
            }
            return false;
        }
        if (dialog != null) return false;
        if (sub != null) return sub.key(e);
        return false;
    }
}
