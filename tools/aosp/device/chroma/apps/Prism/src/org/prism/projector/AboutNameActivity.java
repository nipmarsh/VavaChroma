package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.prism.projector.core.AboutNameSession;

/**
 * About > Device Name (VAVA's MachineNameFragment): a #121212 page with the title, an edit field showing the stored
 * name as its hint, and Cancel / Confirm. Confirm stores a non-empty name in Settings.Global device_name and sets the
 * Bluetooth name to it, then closes; an empty field writes nothing and closes; Cancel and Back close without writing.
 * OK on the field opens the on-screen keyboard.
 *
 * <p>Like VAVA's screen, opening it sets the Bluetooth name to the stored device name (only when that is not empty and
 * not already the Bluetooth name); it is logged as {@code about name: bluetooth name set on open}. The edit field is
 * single-line (VAVA's has no input type, so a line break could end up in the name).
 *
 * <p>Test hook (tools/projector-check.sh stage3 about; alias .AboutNameHook, WRITE_SECURE_SETTINGS holders only):
 * {@code am start -n org.prism.projector/.AboutNameHook --es name TEXT} stores TEXT as the device name (Settings only:
 * the hook never touches Bluetooth, and the screen skips the Bluetooth step on open when started this way);
 * {@code --ez undo true} puts back what the setting was when the screen opened (or clears it when it was not set).
 */
public class AboutNameActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final String KEY = "device_name";

    private final AboutNameSession session = new AboutNameSession();
    private EditText edit;
    private boolean viaHook;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
        FrameLayout root = AboutUi.screen(this, AboutUi.SCREEN);
        // fragment_machine_name, 1920x1080: the edit field 474dp wide centred, 111dp from the top; the title 50dp from
        // the top at the field's left edge; the buttons 63dp under the field, Cancel at its left, Confirm at its right
        int fieldW = Ui.px(this, 948), fieldH = Ui.px(this, 120);
        int fieldLeft = (Ui.px(this, 1920) - fieldW) / 2;

        TextView title = new TextView(this);
        title.setText(R.string.about_name_title);
        title.setTextColor(Color.WHITE);
        Ui.text(title, 42);
        title.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 100), Gravity.TOP | Gravity.START);
        tp.leftMargin = fieldLeft;
        tp.topMargin = Ui.px(this, 100);
        root.addView(title, tp);

        String stored = AboutInfo.deviceName(this);
        session.open(stored);
        edit = new EditText(this);
        edit.setBackground(AboutUi.editBg(this));
        edit.setTextColor(Ui.INK_ON);
        edit.setHintTextColor(Ui.INK_OFF);
        Ui.text(edit, 32);
        edit.setHint(stored);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        edit.setPaddingRelative(Ui.px(this, 30), 0, Ui.px(this, 30), 0);
        edit.setGravity(Gravity.CENTER_VERTICAL);
        edit.setOnEditorActionListener((v, action, e) -> {
            if (action == EditorInfo.IME_ACTION_DONE) {
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
            return false;
        });
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(fieldW, fieldH, Gravity.TOP | Gravity.START);
        ep.leftMargin = fieldLeft;
        ep.topMargin = Ui.px(this, 222);
        root.addView(edit, ep);

        int btnTop = 222 + 120 + 126;
        TextView cancel = button(R.string.about_cancel);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110), Gravity.TOP | Gravity.START);
        cp.leftMargin = fieldLeft + Ui.px(this, 14);
        cp.topMargin = Ui.px(this, btnTop);
        root.addView(cancel, cp);
        TextView confirm = button(R.string.about_confirm);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110), Gravity.TOP | Gravity.START);
        fp.leftMargin = fieldLeft + fieldW - Ui.px(this, 14) - Ui.px(this, 410);
        fp.topMargin = Ui.px(this, btnTop);
        root.addView(confirm, fp);
        cancel.setOnClickListener(v -> onBackPressed());
        confirm.setOnClickListener(v -> confirm());

        viaHook = viaHook(getIntent());
        edit.requestFocus();
        Log.i(TAG, "about name screen opened, device_name=" + (stored.isEmpty() ? "(unset)" : stored));
        if (viaHook) Log.i(TAG, "about name: bluetooth name left alone (test hook)");
        else syncBluetoothOnOpen(stored);
        if (b == null && viaHook) hook(getIntent());
    }

    private TextView button(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        Ui.text(t, 32);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(AboutUi.focusBg(Ui.px(this, 12), AboutUi.BUTTON_OFF));
        return t;
    }

    /** VAVA's initView: the Bluetooth name is set to the stored device name every time the screen opens. */
    private void syncBluetoothOnOpen(String stored) {
        if (stored.isEmpty()) {
            Log.i(TAG, "about name: no stored name, bluetooth name left alone");
            return;
        }
        setBluetoothName(stored, "set on open");
    }

    private void setBluetoothName(String name, String why) {
        try {
            BluetoothAdapter a = getSystemService(android.bluetooth.BluetoothManager.class).getAdapter();
            if (a == null) return;
            if (name.equals(a.getName())) return;            // already that name: nothing to set
            boolean ok = a.setName(name);
            Log.i(TAG, "about name: bluetooth name " + why + " result=" + ok);
        } catch (Throwable t) {
            Log.w(TAG, "about name: bluetooth name not set: " + t);
        }
    }

    private void confirm() {
        String v = AboutNameSession.valueFor(edit.getText().toString());
        if (v != null) {
            boolean ok = Settings.Global.putString(getContentResolver(), KEY, v);
            Log.i(TAG, "about name: confirm wrote device_name result=" + (ok ? "ok" : "failed"));
            setBluetoothName(v, "set by confirm");
        } else {
            Log.i(TAG, "about name: confirm with an empty field, nothing written");
        }
        onBackPressed();                               // VAVA closes in both cases
    }

    // ---------------------------------------------------------------------------------------------------------
    // Test hook
    // ---------------------------------------------------------------------------------------------------------

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.AboutNameHook".equals(i.getComponent().getClassName());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) {
            viaHook = true;
            hook(intent);
        }
    }

    private void hook(Intent i) {
        if (!viaHook(i)) return;
        if (i.getBooleanExtra("undo", false)) {
            if (!session.hasUndo()) {
                Log.i(TAG, "write device_name undo: nothing to undo");
                return;
            }
            write(session.undoValue());
            return;
        }
        if (i.hasExtra("name")) {
            String v = AboutNameSession.valueFor(i.getStringExtra("name"));
            if (v == null) {
                Log.w(TAG, "write device_name=(empty) result=refused: an empty name is never written");
                return;
            }
            write(v);
        }
    }

    /** Settings only; null clears the setting (the undo of a name that was not set). Reads it back. */
    private void write(String value) {
        String shown = value == null ? "(unset)" : value;
        boolean ok;
        try {
            ok = Settings.Global.putString(getContentResolver(), KEY, value);
        } catch (Throwable t) {
            Log.w(TAG, "write device_name=" + shown + " result=failed: " + t);
            return;
        }
        String back = Settings.Global.getString(getContentResolver(), KEY);
        boolean same = value == null ? (back == null || back.isEmpty()) : value.equals(back);
        Log.i(TAG, "write device_name=" + shown + " result=" + (ok && same ? "ok" : "failed")
                + " setting=" + (back == null ? "(unset)" : back));
    }
}
