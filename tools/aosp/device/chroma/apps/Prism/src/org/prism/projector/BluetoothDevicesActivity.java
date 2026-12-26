package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.prism.projector.core.BluetoothDeviceSession;

/**
 * Device Management, as VAVA's DeviceFragment (fragment_device_management, bt_device_item, BTPresent, BTPairingDialog):
 * full screen, near-black (Prism's dark glass look); at the left (3/10, a slightly lighter column) the title and the two tabs "My Device" and "Other Equipment"; at
 * the right (7/10) the list of the focused tab, or VAVA's "No Bluetooth device" picture when it is empty.
 * <ul>
 * <li>My Device: the bonded devices. OK on one opens VAVA's dialog: connected: "It's connected", [Disconnect,
 *     Cancel Pairing]; else [Connect devices, Cancel Pairing]. "Cancel Pairing" removes the bond.</li>
 * <li>Other Equipment: focusing the tab starts a discovery (OK also shows the scan spinner for 8 turns), the next
 *     one {@link BluetoothDeviceSession#RESCAN_PAUSE_MS} after each ends, only with the adapter on; devices
 *     that match VAVA's criteria and are not bonded are listed; OK pairs (createBond, then connect).</li>
 * </ul>
 * Opening the screen writes nothing and does not scan (the focus starts on My Device). Home closes it. Logic:
 * {@link BluetoothDeviceSession}.
 *
 * <p>Test hook, READ-ONLY: {@code am start -n org.prism.projector/.BluetoothDevicesHook} opens it on My Device and
 * logs the status line; it takes no write extra.
 */
public class BluetoothDevicesActivity extends Activity {
    private static final String TAG = BluetoothActivity.TAG;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Discovery restarts only (the session's cancelTimers() clears {@link #handler}). */
    private final Handler scanHandler = new Handler(Looper.getMainLooper());
    private final Runnable rescan = () -> {
        if (this.scanning && this.otherShown && !this.session.inProgress()) startScan();   // the scanner keeps going
    };

    private BluetoothAdapter adapter;
    private BluetoothDeviceSession session;
    private FrameLayout root;
    private LinearLayout page;
    private TextView tabMy, tabOther, lastTab;
    private BluetoothUi.Spinner scanSignal;
    private ScrollView scrollMy, scrollOther;
    private LinearLayout listMy, listOther;
    private View noDevice;
    private boolean otherShown, scanning, registered;
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private Dialog dialog;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_FOUND.equals(a) && d != null) {
                BluetoothClass k = d.getBluetoothClass();
                if (k != null && BluetoothDeviceSession.isListed(k.getMajorDeviceClass(), k.getDeviceClass())) {
                    found.put(d.getAddress(), d);
                    if (otherShown) fillOther();
                }
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a) && d != null) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                Log.i(TAG, "bluetooth bond " + BluetoothActivity.mask(d.getAddress()) + " -> " + s);
                if (s == BluetoothDevice.BOND_BONDED) found.remove(d.getAddress());
                session.onBondState(d.getAddress(), s);
                if (dialog != null && dialog.address.equals(d.getAddress())
                        && (s == BluetoothDevice.BOND_BONDED || s == BluetoothDevice.BOND_NONE)) {
                    dialog.close(false);
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a) && d != null) {
                session.onConnected(d.getAddress());
                fill();
            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(a) && d != null) {
                // headphones have their link since the pairing: only this says that their sound is connected
                if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED) {
                    session.onConnected(d.getAddress());
                }
                fill();
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a)) {
                fill();
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) {
                // the next one after a pause, not at once: AutoPair sets its LE scan up again 1 s after a discovery,
                // and an LE scan set up during a discovery aborted the Bluetooth stack (UI walk B1)
                scheduleRescan();
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) scheduleRescan();
                fill();
            } else if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(a) && d != null) {
                int v = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR);
                if (!BluetoothDeviceSession.knownVariant(v)) return;       // Android TV's own dialog has it
                // Only one screen may answer. Android TV's dialog gets this ordered broadcast after us; opened over
                // ours it paused it, which declined the request: no headphones could be paired (2026-12-25).
                if (isOrderedBroadcast()) abortBroadcast();
                if (session.answersAlone(d.getAddress(), v)) {
                    try {
                        Log.i(TAG, "bluetooth pairing answered = " + d.setPairingConfirmation(true));
                        return;
                    } catch (SecurityException e) {
                        Log.w(TAG, "bluetooth pairing answer: " + e);       // then the screen asks
                    }
                }
                Intent p = new Intent(i);
                p.setClass(c, BluetoothPairingActivity.class);
                p.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(p);
            } else if (Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(a)
                    && "homekey".equals(i.getStringExtra("reason"))) {
                finish();
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        adapter = BluetoothActivity.adapter(this);
        session = new BluetoothDeviceSession(new BluetoothDeviceSession.Out() {
            @Override
            public boolean createBond(String a) {
                stopScan();
                return dev(a) != null && dev(a).createBond();
            }

            @Override
            public boolean cancelBond(String a) {
                return BluetoothCalls.cancelBondProcess(dev(a));
            }

            @Override
            public boolean removeBond(String a) {
                return BluetoothCalls.removeBond(dev(a));
            }

            @Override
            public void connect(String a) {
                BluetoothDevice d = dev(a);
                if (d != null) BluetoothCalls.connect(d);
            }

            @Override
            public void disconnect(String a) {
                BluetoothDevice d = dev(a);
                if (d != null) BluetoothCalls.disconnect(d);
            }

            @Override
            public int bondState(String a) {
                BluetoothDevice d = dev(a);
                return d != null ? d.getBondState() : BluetoothDevice.BOND_NONE;
            }

            @Override
            public void toast(int kind) {
                int res = kind == BluetoothDeviceSession.TOAST_PAIRING ? R.string.bt_toast_pairing
                        : kind == BluetoothDeviceSession.TOAST_CONNECTING ? R.string.bt_toast_connecting
                        : R.string.bt_toast_error;
                Toast.makeText(BluetoothDevicesActivity.this, res, Toast.LENGTH_SHORT).show();
            }

            @Override
            public void later(Runnable r, long ms) {
                handler.postDelayed(r, ms);
            }

            @Override
            public void cancelTimers() {
                handler.removeCallbacksAndMessages(null);
            }

            @Override
            public void refresh() {
                fill();
            }

            @Override
            public void log(String line) {
                Log.i(TAG, line);
            }
        });
        build();
        tabMy.requestFocus();
        if (BluetoothActivity.viaHook(getIntent())) BluetoothActivity.status(this, "devices");
    }

    private BluetoothDevice dev(String address) {
        if (adapter == null || address == null) return null;
        BluetoothDevice d = found.get(address);
        return d != null ? d : adapter.getRemoteDevice(address);
    }

    /** Room above the first row for its focus scale (1080p px; the Settings panels' list keeps the same 4). */
    private static final int LIST_TOP = 4;

    private int px(int v) {
        return Ui.px(this, v);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Layout (VAVA dp x 2)
    // ---------------------------------------------------------------------------------------------------------

    private TextView tab(int label) {
        TextView t = new TextView(this);
        t.setText(label);
        Ui.text(t, 28);
        t.setTextColor(Ui.INK);
        t.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        t.setPadding(px(40), 0, px(40), 0);
        t.setFocusable(true);
        t.setClickable(true);
        t.setSingleLine(true);
        t.setBackground(BluetoothUi.itemBg(this, android.R.attr.state_focused));
        return t;
    }

    private void build() {
        root = BluetoothUi.window(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.HORIZONTAL);
        page.setBackgroundColor(Ui.SCREEN);
        root.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(0xFF141418);
        TextView title = new TextView(this);
        title.setText(R.string.bt_devices);
        Ui.text(title, 42, 600);
        title.setTextColor(Ui.INK_ON);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = px(152);
        tp.setMarginStart(px(120));
        tp.setMarginEnd(px(120));
        left.addView(title, tp);
        tabMy = tab(R.string.bt_my_devices);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(110));
        mp.topMargin = px(120);
        mp.setMarginStart(px(80));
        mp.setMarginEnd(px(60));
        left.addView(tabMy, mp);
        FrameLayout otherLine = new FrameLayout(this);
        tabOther = tab(R.string.bt_other_devices);
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(110));
        op.setMarginStart(px(80));
        op.setMarginEnd(px(60));
        otherLine.addView(tabOther, op);
        scanSignal = new BluetoothUi.Spinner(this);
        scanSignal.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(px(40), px(40), Gravity.END | Gravity.CENTER_VERTICAL);
        sp.setMarginEnd(px(80));
        otherLine.addView(scanSignal, sp);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(110));
        olp.topMargin = px(20);
        left.addView(otherLine, olp);
        page.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));

        FrameLayout right = new FrameLayout(this);
        scrollMy = list();
        listMy = (LinearLayout) scrollMy.getChildAt(0);
        scrollOther = list();
        listOther = (LinearLayout) scrollOther.getChildAt(0);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = px(110) - px(LIST_TOP);     // the first row stays 110 from the top
        right.addView(scrollMy, lp);
        right.addView(scrollOther, new FrameLayout.LayoutParams(lp));
        scrollOther.setVisibility(View.GONE);
        noDevice = noDevice();
        right.addView(noDevice, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        page.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 7f));

        tabMy.setOnFocusChangeListener((v, has) -> tabFocus(tabMy, has));
        tabOther.setOnFocusChangeListener((v, has) -> tabFocus(tabOther, has));
        tabMy.setOnClickListener(v -> showMy());
        tabOther.setOnClickListener(v -> {
            showOther();
            scanSignal.setVisibility(View.VISIBLE);
            scanSignal.spin(8, () -> scanSignal.setVisibility(View.GONE));      // anim_rotate_false
        });
        tabMy.setNextFocusUpId(View.NO_ID);
        tabOther.setNextFocusDownId(View.NO_ID);
        fill();
    }

    /**
     * A device list. The focused row grows ({@link Ui#ROW_SCALE}) past its own bounds, so nothing between it and the
     * scroll may clip it: the list keeps clipToPadding off (its 80 px sides hold the ~18 px the row grows at each
     * side; with it on, the ring was cut flat at the left and right), and has {@link #LIST_TOP} of room above the first
     * row. The scroll is {@link Ui.PanelScroll} as in the Settings panels: it clips to its own bounds (rows scrolled
     * past do not draw outside the list) and scrolls a focused row in with a margin, so its top and bottom stay whole.
     */
    private ScrollView list() {
        ScrollView s = new Ui.PanelScroll(this, 0);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(px(80), px(LIST_TOP), px(80), px(12));
        Ui.noClip(l);
        s.addView(l, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    /** layout_no_device: the 67x92dp picture 129dp from the top, the text (16sp #F0F0F0) 270dp from the top. */
    private View noDevice() {
        FrameLayout f = new FrameLayout(this);
        ImageView img = BluetoothUi.icon(this, R.drawable.bluetooth_img_no_device);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(px(134), px(184), Gravity.CENTER_HORIZONTAL);
        ip.topMargin = px(258);
        f.addView(img, ip);
        TextView t = new TextView(this);
        t.setText(R.string.bt_no_device);
        Ui.text(t, 32);
        t.setTextColor(Ui.INK_ON);
        FrameLayout.LayoutParams txp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        txp.topMargin = px(540);
        f.addView(t, txp);
        f.setVisibility(View.INVISIBLE);
        return f;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tabs
    // ---------------------------------------------------------------------------------------------------------

    /** Focused tab 34 px; the other 28 px; when the focus goes into the list, the tab it came from turns 34 px blue. */
    private void tabFocus(TextView t, boolean has) {
        if (filling) return;                        // a focus jump inside fill(), not the user
        TextView other = t == tabMy ? tabOther : tabMy;
        if (has) {
            lastTab = t;
            Ui.text(t, 34);
            t.setTextColor(Ui.INK);
            Ui.text(other, 28);
            other.setTextColor(Ui.INK);
            if (t == tabMy) showMy(); else showOther();
        } else {
            View f = getCurrentFocus();
            boolean intoList = f == null || (f != tabMy && f != tabOther);
            if (intoList) handler.post(() -> {
                View now = getCurrentFocus();
                if (now != null && now != tabMy && now != tabOther) {
                    Ui.text(t, 34);
                    t.setTextColor(Ui.BLUE);
                }
            });
        }
    }

    private void showMy() {
        otherShown = false;
        scrollMy.setVisibility(View.VISIBLE);
        scrollOther.setVisibility(View.GONE);
        scanSignal.clearAnimation();
        scanSignal.setVisibility(View.GONE);
        stopScan();
        session.cancelPairing();
        found.clear();
        fill();
    }

    private void showOther() {
        boolean was = otherShown;
        otherShown = true;
        scrollOther.setVisibility(View.VISIBLE);
        scrollMy.setVisibility(View.GONE);
        if (!was) {
            scanning = true;
            startScan();
        }
        fill();
    }

    private void scheduleRescan() {
        scanHandler.removeCallbacks(rescan);
        if (scanning && otherShown) scanHandler.postDelayed(rescan, BluetoothDeviceSession.RESCAN_PAUSE_MS);
    }

    /** A discovery only with the adapter fully on and none running (BluetoothDeviceSession.mayStartDiscovery). */
    private void startScan() {
        scanHandler.removeCallbacks(rescan);
        if (adapter == null) return;
        try {
            if (BluetoothDeviceSession.mayStartDiscovery(adapter.getState(), adapter.isDiscovering())) {
                Log.i(TAG, "bluetooth startDiscovery() = " + adapter.startDiscovery());
            }
        } catch (SecurityException e) {
            Log.w(TAG, "bluetooth startDiscovery: " + e.getMessage());
        }
    }

    /** Cancels only a discovery this screen started (another app's scan, e.g. the remote's auto-pairing, is left
     *  alone; opening the screen on My Device must not touch Bluetooth). */
    private void stopScan() {
        boolean mine = scanning;
        scanning = false;
        scanHandler.removeCallbacks(rescan);
        if (adapter == null || !mine) return;
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (SecurityException e) {
            Log.w(TAG, "bluetooth cancelDiscovery: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Lists
    // ---------------------------------------------------------------------------------------------------------

    private List<BluetoothDevice> bonded() {
        List<BluetoothDevice> out = new ArrayList<>();
        if (adapter == null) return out;
        try {
            Set<BluetoothDevice> s = adapter.getBondedDevices();
            if (s != null) out.addAll(s);
        } catch (SecurityException e) {
            Log.w(TAG, "bluetooth getBondedDevices: " + e.getMessage());
        }
        return out;
    }

    /** Clearing a list that holds the focused row moves the focus to the My Device tab for a moment; that jump
     *  must not count as the user choosing the tab (it re-entered fill() and drew every row twice). */
    private boolean filling;

    private void fill() {
        if (listMy == null || filling) return;
        View before = getCurrentFocus();
        filling = true;
        try {
            fillNow();
        } finally {
            filling = false;
        }
        View now = getCurrentFocus();
        if (before != null && before.getTag() instanceof String && (now == tabMy || now == tabOther)) {
            tabFocus((TextView) now, true);         // the focused row is gone: the tab really has the focus now
        }
    }

    private void fillNow() {
        View f = getCurrentFocus();
        String focusedAddress = f != null && f.getTag() instanceof String ? (String) f.getTag() : null;
        fillList(listMy, bonded(), true, focusedAddress);
        fillOther(focusedAddress);
        LinearLayout shown = otherShown ? listOther : listMy;
        noDevice.setVisibility(shown.getChildCount() == 0 ? View.VISIBLE : View.INVISIBLE);
        if (f != null && f.getTag() instanceof String && getCurrentFocus() == null) lastTabFocus();
    }

    private void fillOther() {
        fill();
    }

    private void fillOther(String focusedAddress) {
        List<BluetoothDevice> av = new ArrayList<>();
        for (BluetoothDevice d : found.values()) {
            if (!BluetoothDeviceSession.isMine(d.getBondState())) av.add(d);
        }
        fillList(listOther, av, false, focusedAddress);
    }

    private void fillList(LinearLayout list, List<BluetoothDevice> devices, boolean mine, String focusedAddress) {
        list.removeAllViews();
        for (BluetoothDevice d : devices) {
            BluetoothUi.DeviceRow r = new BluetoothUi.DeviceRow(this);
            BluetoothClass k = null;
            String name = null;
            try {
                k = d.getBluetoothClass();
                name = d.getAlias();
                if (name == null) name = d.getName();
            } catch (SecurityException e) {     // BLUETOOTH_CONNECT not granted (yet): the address, a plain icon
                Log.w(TAG, "bluetooth device row: " + e);
            }
            int major = k != null ? k.getMajorDeviceClass() : 0, dc = k != null ? k.getDeviceClass() : 0;
            r.icon.setImageResource(BluetoothUi.rowIcon(BluetoothDeviceSession.rowIcon(major, dc)));
            r.name.setText(name != null ? name : d.getAddress());
            boolean clicked = d.getAddress().equals(session.target()) && session.status() != 0;
            int st = BluetoothDeviceSession.rowStatus(BluetoothCalls.isConnected(d),
                    d.getBondState() == BluetoothDevice.BOND_BONDING, clicked);
            if (st == BluetoothDeviceSession.ROW_CONNECTED) {
                r.statusIcon(R.drawable.bluetooth_ic_check);
                r.status.setText(R.string.bt_state_connected);
            } else if (st == BluetoothDeviceSession.ROW_CONNECTING) {
                r.statusIcon(0);
                r.status.setText(R.string.bt_state_connecting);
            } else {
                r.statusIcon(R.drawable.bluetooth_ic_fail);
                r.status.setText(R.string.bt_state_disconnected);
            }
            r.view.setTag(d.getAddress());
            r.view.setOnFocusChangeListener((v, has) -> r.focus(has));
            final BluetoothDevice dev = d;
            r.view.setOnClickListener(v -> {
                if (mine) mineClicked(dev); else otherClicked(dev);
            });
            list.addView(r.view);
            if (d.getAddress().equals(focusedAddress)) r.view.requestFocus();
        }
    }

    private void lastTabFocus() {
        (lastTab != null ? lastTab : tabMy).requestFocus();
    }

    private void otherClicked(BluetoothDevice d) {
        Log.i(TAG, "bluetooth pair " + BluetoothActivity.mask(d.getAddress()));
        session.pair(d.getAddress());
        fill();
    }

    private void mineClicked(BluetoothDevice d) {
        session.cancelPairing();
        boolean connected = BluetoothCalls.isConnected(d);
        dialog = new Dialog(d, BluetoothDeviceSession.dialogFor(connected));
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        View f = getCurrentFocus();
        if (dialog != null) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            return super.onKeyDown(keyCode, e);
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (f == tabMy || f == tabOther)) {
            LinearLayout l = f == tabMy ? listMy : listOther;
            if (l.getChildCount() == 0) return true;                // VAVA: consumed when the list is empty
            l.getChildAt(0).requestFocus();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && f != null && f.getTag() instanceof String) {
            lastTabFocus();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && f != null && f.getTag() instanceof String) return true;
        return super.onKeyDown(keyCode, e);
    }

    @Override
    public void onBackPressed() {
        if (dialog != null) {
            dialog.close(true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        registerReceiver(receiver, f);
        registered = true;
        fill();
    }

    @Override
    protected void onStop() {
        if (registered) unregisterReceiver(receiver);
        registered = false;
        stopScan();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        session.cancelPairing();
        handler.removeCallbacksAndMessages(null);
        scanHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (BluetoothActivity.viaHook(i)) BluetoothActivity.status(this, "devices");
    }

    // ---------------------------------------------------------------------------------------------------------
    // VAVA's BTPairingDialog (types 1 and 5), drawn alone: the page is hidden meanwhile (one panel at a time)
    // ---------------------------------------------------------------------------------------------------------

    private final class Dialog {
        final String address;
        final int type;
        final BluetoothUi.PairingLayout layout;
        private final Ui.Cover cover = new Ui.Cover();      // the page, hidden while the dialog shows
        private boolean closing;

        Dialog(BluetoothDevice d, int type) {
            address = d.getAddress();
            this.type = type;
            Context c = BluetoothDevicesActivity.this;
            layout = BluetoothUi.pairingLayout(c);
            BluetoothClass k = d.getBluetoothClass();
            int major = k != null ? k.getMajorDeviceClass() : 0, dc = k != null ? k.getDeviceClass() : 0;
            layout.icon.setImageResource(BluetoothUi.bigImage(BluetoothDeviceSession.dialogIcon(major, dc)));
            String name = d.getAlias();
            layout.title.setText(name != null ? name : d.getAddress());
            if (type == BluetoothDeviceSession.DIALOG_CONNECTED) layout.tip.setText(R.string.bt_is_connected);
            else layout.tip.setVisibility(View.GONE);
            layout.code.setVisibility(View.GONE);
            int[] labels = type == BluetoothDeviceSession.DIALOG_CONNECTED
                    ? new int[] {R.string.bt_disconnect, R.string.bt_cancel_pair}
                    : new int[] {R.string.bt_connect_device, R.string.bt_cancel_pair};
            for (int i = 0; i < labels.length; i++) {
                LinearLayout item = BluetoothUi.confirmItem(c, getString(labels[i]));
                final int index = i;
                item.setOnClickListener(v -> {
                    session.act(BluetoothDeviceSession.dialogAction(type, index), address);
                    close(false);
                    handler.postDelayed(BluetoothDevicesActivity.this::fill, 500);
                });
                layout.actions.addView(item);
            }
            cover.hide(page);
            page.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            root.addView(layout.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            layout.root.setBackgroundColor(Ui.SCREEN);       // as the page it stands in for
            BluetoothUi.slide(layout, true, null);
            layout.actions.getChildAt(0).requestFocus();
        }

        /** Back plays VAVA's exit slide first; an action or a bond change closes it at once (dialog.cancel()). */
        void close(boolean animate) {
            if (closing) return;
            closing = true;
            Runnable gone = () -> {
                root.removeView(layout.root);
                page.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                cover.show();
                if (dialog == this) dialog = null;
                View row = listMy.findViewWithTag(address);
                if (row != null) row.requestFocus(); else lastTabFocus();
            };
            if (animate) BluetoothUi.slide(layout, false, gone); else gone.run();
        }
    }
}
