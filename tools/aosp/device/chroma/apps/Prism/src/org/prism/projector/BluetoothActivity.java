package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.Set;

import org.prism.projector.core.BluetoothModeSession;
import org.prism.projector.core.BluetoothSwitchSession;

/**
 * The Bluetooth menu, as VAVA's side panel (GFSettings BlueToothFragment + BTSwitchPresent): title "Bluetooth"; row 0
 * "Bluetooth Switch" with VAVA's switch (or the spinner while the adapter turns on/off); row 1 "Bluetooth Connection
 * Mode" and row 2 "Device Management" with the forward chevron and VAVA's descriptions. OK on row 0 flips the switch
 * and, when its 200 ms animation ends, calls BluetoothAdapter.enable()/disable(); OK or Right on rows 1/2 opens their
 * screen; Left does nothing; Back closes. Nothing is written on open or Back. Logic: {@link BluetoothSwitchSession}.
 *
 * <p>Test hook, READ-ONLY (the remote is Bluetooth): {@code am start -n org.prism.projector/.BluetoothHook} opens this
 * screen and logs one line {@code bluetooth status: state=.. on=.. tvMode=.. bonded=N [..]}. The alias takes no
 * write extra on purpose. Needs WRITE_SECURE_SETTINGS (adb shell).
 */
public class BluetoothActivity extends Activity {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    static final String TAG = "Prism";

    private BluetoothAdapter adapter;
    private BluetoothSwitchSession session;
    private Ui.Panel panel;
    private BluetoothUi.SwitchView sw;
    private BluetoothUi.Spinner spinner;
    private FrameLayout swBox;
    private LinearLayout row0, row1, row2;
    private boolean registered;
    /** The row whose screen was opened last (1 Connection Mode, 2 Device Management), focused again on return even
     *  when the rows were rebuilt meanwhile (Bluetooth restarting: UI walk S5); 0 none. */
    private int openedRow;
    /** The rows were not selectable on return: the opened row gets the focus back once they are (S5). */
    private boolean rowPending;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(i.getAction())) return;
            int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            Log.i(TAG, "bluetooth state changed: " + s);
            session.onState(s);
            refresh();
        }
    };

    static BluetoothAdapter adapter(Context c) {
        BluetoothManager m = c.getSystemService(BluetoothManager.class);
        return m != null ? m.getAdapter() : null;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        adapter = adapter(this);
        session = new BluetoothSwitchSession(adapter != null ? adapter.getState() : -1, new BluetoothSwitchSession.Out() {
            @Override
            public void enable() {
                if (adapter != null) Log.i(TAG, "bluetooth enable() = " + adapter.enable());
            }

            @Override
            public void disable() {
                if (adapter != null) Log.i(TAG, "bluetooth disable() = " + adapter.disable());
            }

            @Override
            public void log(String line) {
                Log.i(TAG, line);
            }
        });
        panel = Ui.sidePanel(this, R.string.bt_title);
        cover = new Ui.ChildCover(this, panel.root, this::refocusOpened);
        swBox = new FrameLayout(this);
        sw = new BluetoothUi.SwitchView(this);
        spinner = new BluetoothUi.Spinner(this);
        swBox.addView(sw, new FrameLayout.LayoutParams(Ui.px(this, 70), Ui.px(this, 32),
                android.view.Gravity.CENTER));
        swBox.addView(spinner, new FrameLayout.LayoutParams(Ui.px(this, 40), Ui.px(this, 40),
                android.view.Gravity.CENTER));
        row0 = BluetoothUi.row(this, getString(R.string.bt_switch), true, swBox, 70, 40);
        row0.setOnClickListener(v -> toggle());
        row0.setOnFocusChangeListener((v, has) -> {
            if (has) Ui.description(panel).hide();          // VAVA: no description for the switch row
        });
        panel.list.addView(row0);
        buildRows();
        sw.set(session.checked());
        refresh();
        row0.requestFocus();
        if (viaHook(getIntent())) status(this, "open");
    }

    /** Rows 1 and 2, selectable or not (VAVA setSelectable: the grey, unfocusable row). */
    private void buildRows() {
        boolean on = session.rowsSelectable();
        if (row1 != null && on == row1.isFocusable()) return;
        boolean refocus = row1 != null && (row1.hasFocus() || row2.hasFocus());
        if (row1 != null) {
            panel.list.removeView(row1);
            panel.list.removeView(row2);
        }
        row1 = Ui.row(this, getString(R.string.bt_mode), on);
        row2 = Ui.row(this, getString(R.string.bt_devices), on);
        row1.setOnClickListener(v -> open(BluetoothModeActivity.class));
        row2.setOnClickListener(v -> open(BluetoothDevicesActivity.class));
        row1.setOnFocusChangeListener((v, has) -> {
            if (has) Ui.description(panel).focus(v, R.string.bt_desc_mode);
        });
        row2.setOnFocusChangeListener((v, has) -> {
            if (has) Ui.description(panel).focus(v, R.string.bt_desc_devices);
        });
        panel.list.addView(row1);
        panel.list.addView(row2);
        if (on && rowPending && (refocus || row0.hasFocus())) {
            rowPending = false;
            (openedRow == 1 ? row1 : row2).requestFocus();
        } else if (refocus) {
            row0.requestFocus();
        }
    }

    /** Back from a screen opened here whose row is gone (rebuilt): that row again, never the switch row when the row
     *  can take the focus (one OK on the switch turns Bluetooth, and with it the remote, off). */
    private void refocusOpened() {
        View r = openedRow == 1 ? row1 : openedRow == 2 ? row2 : null;
        if (r != null && r.isFocusable()) {
            r.requestFocus();
        } else {
            rowPending = r != null;
            row0.requestFocus();
        }
    }

    private void refresh() {
        boolean spin = session.showsSpinner();
        sw.setVisibility(spin ? View.INVISIBLE : View.VISIBLE);
        spinner.setVisibility(spin ? View.VISIBLE : View.GONE);
        if (spin) {
            if (spinner.getAnimation() == null) spinner.spin(8, null);       // anim_rotate_false: 8 turns
        } else {
            spinner.clearAnimation();
            sw.set(session.checked());
        }
        buildRows();
    }

    private void toggle() {
        boolean to = session.toggle();
        spinner.clearAnimation();
        spinner.setVisibility(View.GONE);
        sw.setVisibility(View.VISIBLE);
        sw.animateTo(to, () -> {
            session.commit(to);
            refresh();
        });
    }

    private void open(Class<?> screen) {
        if (!session.rowsSelectable()) return;
        openedRow = screen == BluetoothModeActivity.class ? 1 : 2;
        rowPending = false;
        startActivity(new Intent(this, screen));
    }

    @Override
    protected void onStart() {
        super.onStart();
        registerReceiver(receiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        registered = true;
        if (adapter != null) {
            session.onState(adapter.getState());
            refresh();
        }
    }

    @Override
    protected void onStop() {
        if (registered) unregisterReceiver(receiver);
        registered = false;
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (viaHook(i)) status(this, "open");
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        View f = getCurrentFocus();
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && f != null && (f == row1 || f == row2)) {
            f.performClick();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
        return super.onKeyDown(keyCode, e);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Read-only status for the test hooks (all three screens)
    // ---------------------------------------------------------------------------------------------------------

    static boolean viaHook(Intent i) {
        if (i == null || i.getComponent() == null) return false;
        String n = i.getComponent().getClassName();
        return n.equals("org.prism.projector.BluetoothHook") || n.equals("org.prism.projector.BluetoothModeHook")
                || n.equals("org.prism.projector.BluetoothDevicesHook");
    }

    /** Only the last two bytes of an address go to the log. */
    static String mask(String a) {
        return a == null || a.length() < 17 ? "?" : "XX:XX:XX:XX:" + a.substring(12);
    }

    /** One logcat line: adapter state, tvMode, the bonded devices. Reads only. */
    static void status(Context c, String screen) {
        BluetoothAdapter a = adapter(c);
        StringBuilder s = new StringBuilder("bluetooth status (" + screen + "): ");
        if (a == null) {
            Log.i(TAG, s.append("no adapter").toString());
            return;
        }
        int state = a.getState();
        s.append("state=").append(state).append(" on=").append(state == BluetoothAdapter.STATE_ON);
        s.append(" tvMode=").append(BluetoothCalls.hasTvMode(a)
                ? String.valueOf(BluetoothModeSession.clampMode(BluetoothCalls.getTvMode(a))) : "n/a");
        try {
            Set<BluetoothDevice> bonded = state == BluetoothAdapter.STATE_ON ? a.getBondedDevices() : null;
            s.append(" bonded=").append(bonded == null ? 0 : bonded.size());
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    s.append(" [").append(d.getName()).append(' ').append(mask(d.getAddress()))
                            .append(" bond=").append(d.getBondState())
                            .append(" connected=").append(BluetoothCalls.isConnected(d)).append(']');
                }
            }
        } catch (SecurityException e) {
            s.append(" bonded=? (").append(e.getMessage()).append(')');
        }
        Log.i(TAG, s.toString());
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
