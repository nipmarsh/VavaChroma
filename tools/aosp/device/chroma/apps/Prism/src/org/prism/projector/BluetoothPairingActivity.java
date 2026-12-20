package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.nio.charset.StandardCharsets;

import org.prism.projector.core.BluetoothDeviceSession;

/**
 * An incoming pairing request, as VAVA's BTPairingActivity (activity_bt_pairing): the device picture, "<name> Pairing
 * Code", the tip, then the code to compare (passkey confirmation, "%06d"), the code to type on the device (display
 * passkey "%06d" / PIN "%04d"), or the number field (PIN / passkey input, "Please input the pairing code"); at the
 * right [Confirm, Cancel]. Confirm answers the request (setPin / setPasskey / setPairingConfirmation(true) /
 * setRemoteOutOfBandData); Cancel, Back and leaving the screen close it and decline the request (cancelBondProcess, as
 * Android's Settings does; VAVA's only closed, and the other device showed "connecting" until its time-out). It closes
 * by itself when the bond ends (bonded or none) or the request is cancelled.
 *
 * <p>Started by {@link BluetoothDevicesActivity} when ACTION_PAIRING_REQUEST reaches it. Not exported.
 */
public class BluetoothPairingActivity extends Activity {
    private static final String TAG = BluetoothActivity.TAG;
    private BluetoothDevice device;
    private int variant;
    private BluetoothUi.PairingLayout layout;
    private boolean registered;
    /** Shown: past the checks. Answered: Confirm sent the reply. Ended: the bond ended or the request was cancelled. */
    private boolean shown, answered, ended;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d == null || device == null || !d.equals(device)) return;
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction())) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                if (s == BluetoothDevice.BOND_BONDED || s == BluetoothDevice.BOND_NONE) {
                    ended = true;
                    finish();
                }
            } else if ("android.bluetooth.device.action.PAIRING_CANCEL".equals(i.getAction())) {
                ended = true;
                finish();
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = getIntent();
        device = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        variant = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR);
        if (device == null || !BluetoothDeviceSession.knownVariant(variant)) {
            Log.w(TAG, "bluetooth pairing: incorrect pairing type " + variant);
            finish();
            return;
        }
        int key = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, BluetoothDevice.ERROR);
        String code = BluetoothDeviceSession.pairingCode(variant, key, key != BluetoothDevice.ERROR);
        if (code != null && code.isEmpty()) {
            Log.w(TAG, "bluetooth pairing: no key for variant " + variant);
            finish();
            return;
        }
        FrameLayout root = BluetoothUi.window(this);
        layout = BluetoothUi.pairingLayout(this);
        root.addView(layout.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        BluetoothClass k;
        String name;
        try {
            k = device.getBluetoothClass();
            name = device.getAlias();
        } catch (SecurityException e) {         // BLUETOOTH_CONNECT not granted (yet): no screen rather than a crash
            Log.w(TAG, "bluetooth pairing: " + e);
            finish();
            return;
        }
        int major = k != null ? k.getMajorDeviceClass() : 0, dc = k != null ? k.getDeviceClass() : 0;
        layout.icon.setImageResource(BluetoothUi.bigImage(BluetoothDeviceSession.dialogIcon(major, dc)));
        layout.title.setText(String.format(getString(R.string.bt_pairing_title),
                name != null ? name : device.getAddress()));
        if (BluetoothDeviceSession.needsInput(variant)) {
            layout.tip.setText(R.string.bt_pairing_input_tip);
            layout.input.setVisibility(View.VISIBLE);
            layout.code.setVisibility(View.GONE);
        } else {
            layout.tip.setText(R.string.bt_pairing_tip);
            if (code != null) layout.code.setText(code); else layout.code.setVisibility(View.GONE);
        }
        int[] labels = {R.string.bt_confirm, R.string.bt_cancel};
        for (int n = 0; n < labels.length; n++) {
            LinearLayout item = BluetoothUi.confirmItem(this, getString(labels[n]));
            final boolean confirm = n == 0;
            item.setOnClickListener(v -> {
                if (confirm) {
                    if (!pair()) {
                        layout.input.requestFocus();    // nothing to answer yet: the request stays open
                        return;
                    }
                    answered = true;
                }
                finish();
            });
            layout.actions.addView(item);
        }
        BluetoothUi.slide(layout, true, null);
        (BluetoothDeviceSession.needsInput(variant) ? layout.input : layout.actions.getChildAt(0)).requestFocus();
        shown = true;
    }

    /** Every close goes through here: an unanswered request is declined (Cancel, Back, onPause). */
    @Override
    public void finish() {
        if (BluetoothDeviceSession.declineOnClose(shown, answered, ended)) {
            answered = true;                     // once
            Log.i(TAG, "bluetooth pairing declined, cancelBondProcess = " + BluetoothCalls.cancelBondProcess(device));
        }
        super.finish();
    }

    /**
     * Answers the request. False when there is nothing to answer with (an empty PIN, a passkey that is not a number):
     * then the screen stays open on the number field, so the request is not left pending on the remote side until it
     * times out with no screen to answer it.
     */
    private boolean pair() {
        try {
            return reply();
        } catch (SecurityException e) {
            Log.w(TAG, "bluetooth pairing reply: " + e);
            return true;                          // no permission: nothing can be sent, the screen just closes
        }
    }

    private boolean reply() {
        switch (BluetoothDeviceSession.replyFor(variant)) {
            case BluetoothDeviceSession.REPLY_PIN: {
                String pin = layout.input.getText().toString();
                if (pin.isEmpty()) {
                    Log.i(TAG, "bluetooth setPin: empty, not sent");
                    return false;
                }
                Log.i(TAG, "bluetooth setPin = " + device.setPin(pin.getBytes(StandardCharsets.UTF_8)));
                break;
            }
            case BluetoothDeviceSession.REPLY_PASSKEY: {
                try {
                    int pk = Integer.parseInt(layout.input.getText().toString());
                    Log.i(TAG, "bluetooth setPasskey = " + BluetoothCalls.setPasskey(device, pk));
                } catch (NumberFormatException e) {
                    Log.w(TAG, "bluetooth setPasskey: not a number, not sent");
                    return false;
                }
                break;
            }
            case BluetoothDeviceSession.REPLY_CONFIRM:
                Log.i(TAG, "bluetooth setPairingConfirmation = " + device.setPairingConfirmation(true));
                break;
            case BluetoothDeviceSession.REPLY_OOB:
                Log.i(TAG, "bluetooth setRemoteOutOfBandData = " + BluetoothCalls.setRemoteOutOfBandData(device));
                break;
            default:
                break;
        }
        return true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction("android.bluetooth.device.action.PAIRING_CANCEL");
        registerReceiver(receiver, f);
        registered = true;
    }

    @Override
    protected void onStop() {
        if (registered) unregisterReceiver(receiver);
        registered = false;
        super.onStop();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!isFinishing()) finish();             // VAVA: onPause finishes the screen
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && getCurrentFocus() == layout.input) {
            layout.actions.getChildAt(0).requestFocus();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }
}
