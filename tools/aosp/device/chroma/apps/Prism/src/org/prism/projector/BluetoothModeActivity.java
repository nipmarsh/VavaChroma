package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import org.prism.projector.core.BluetoothModeSession;

/**
 * Bluetooth Connection Mode, as VAVA's ModeFragment: title "Bluetooth Connection Mode", rows "Cell phone" and
 * "Speaker/earphone" (VAVA drops its third option "PC"), the active one with VAVA's check mark (iv_sign, 20dp, 60dp
 * from the right), no chevrons, no descriptions, focus on row 0. OK calls MediaTek's setTvMode (Cell phone = 1,
 * Speaker/earphone = 0) and reads the mode again. Nothing is written on open or Back. Logic:
 * {@link BluetoothModeSession}; the hidden calls: {@link BluetoothCalls}.
 *
 * <p>Test hook, READ-ONLY: {@code am start -n org.prism.projector/.BluetoothModeHook} opens it and logs the status
 * line; it takes no write extra.
 */
public class BluetoothModeActivity extends Activity {
    private BluetoothModeSession session;
    private final ImageView[] checks = new ImageView[BluetoothModeSession.ROWS];

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        BluetoothAdapter adapter = BluetoothActivity.adapter(this);
        session = new BluetoothModeSession(new BluetoothModeSession.Out() {
            @Override
            public boolean hasAdapter() {
                return adapter != null;
            }

            @Override
            public boolean setTvMode(int mode) {
                return BluetoothCalls.setTvMode(adapter, mode);
            }

            @Override
            public int getTvMode() {
                return BluetoothCalls.getTvMode(adapter);
            }

            @Override
            public void log(String line) {
                Log.i(BluetoothActivity.TAG, line);
            }
        });
        Ui.Panel panel = Ui.sidePanel(this, R.string.bt_mode);
        int[] labels = {R.string.bt_mode_phone, R.string.bt_mode_stereo};
        LinearLayout first = null;
        for (int i = 0; i < labels.length; i++) {
            ImageView check = BluetoothUi.icon(this, R.drawable.bluetooth_ic_check);
            checks[i] = check;
            LinearLayout r = BluetoothUi.row(this, getString(labels[i]), true, check, 40, 40);
            final int row = i;
            r.setOnClickListener(v -> {
                session.click(row);
                showChecked();
            });
            panel.list.addView(r);
            if (first == null) first = r;
        }
        showChecked();
        first.requestFocus();
        if (BluetoothActivity.viaHook(getIntent())) BluetoothActivity.status(this, "mode");
    }

    private void showChecked() {
        for (int i = 0; i < checks.length; i++) {
            checks[i].setVisibility(i == session.checkedRow() ? View.VISIBLE : View.INVISIBLE);
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (BluetoothActivity.viaHook(i)) BluetoothActivity.status(this, "mode");
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
        return super.onKeyDown(keyCode, e);
    }
}
