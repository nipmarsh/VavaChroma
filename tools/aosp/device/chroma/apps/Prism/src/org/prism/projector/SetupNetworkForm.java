package org.prism.projector;

import android.content.Context;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.WifiKey;

/**
 * The Wi-Fi password page (mockup 05): the network's name, the field, "Show the password", Cancel and Connect. Connect
 * is disabled until the password fits the network ({@link WifiKey#valid}: WPA 8..63 characters or 64 hex digits, WEP as
 * VAVA). The typed text is never logged. Cancel and Back write nothing.
 */
final class SetupNetworkForm implements SetupNetworkStep.Sub {
    private static final String TAG = HardwareGuard.TAG;

    private final SetupNetworkStep step;
    private final Context c;
    private final String ssid;
    private final int security;
    private final FrameLayout page;
    private final EditText edit;
    private final FrameLayout connect, cancel;
    private final SetupNetworkUi.Switch show;
    private final Handler main = new Handler(Looper.getMainLooper());

    SetupNetworkForm(SetupNetworkStep step, String ssid, int security) {
        this.step = step;
        this.c = step.ctx();
        this.ssid = ssid;
        this.security = security;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, ssid), 96, 176, -1, -1);

        edit = new EditText(c);
        edit.setSingleLine(true);
        edit.setTextColor(Ui.INK_ON);
        Ui.text(edit, 40, 500);
        edit.setLetterSpacing(0.2f);
        edit.setPadding(Ui.px(c, 36), 0, Ui.px(c, 36), 0);
        edit.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        float r = Ui.fx(c, 28);
        bg.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, r, Ui.px(c, 3), HomeUi.RING_FOCUS));
        bg.addState(new int[] {}, Ui.shape(Ui.FILL, r, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE));
        edit.setBackground(bg);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_NEXT) {
                connect();
                return true;
            }
            return false;
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable s) { refresh(); }
        });
        SetupUi.place(c, page, edit, 96, 300, 1000, 96);

        SetupNetworkUi.Row sh = new SetupNetworkUi.Row(c, null, c.getText(R.string.network_show_password));
        show = new SetupNetworkUi.Switch(c);
        sh.add(show, 64, 36);
        sh.setOnClickListener(v -> {
            show.set(!show.on);
            int sel = edit.getSelectionEnd();
            edit.setInputType(InputType.TYPE_CLASS_TEXT | (show.on ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            Ui.text(edit, 40, 500);
            edit.setLetterSpacing(0.2f);
            edit.setSelection(Math.max(0, Math.min(sel, edit.length())));
        });
        LinearLayout panel = SetupNetworkUi.panel(c);
        panel.addView(sh);
        SetupUi.place(c, page, panel, 96, 440, 1000, -1);

        LinearLayout pills = new LinearLayout(c);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(pills);
        cancel = SetupUi.pill(c, c.getText(R.string.network_cancel));
        connect = SetupUi.pill(c, c.getText(R.string.network_save_connect));
        cancel.setOnClickListener(v -> close());
        connect.setOnClickListener(v -> connect());
        SetupUi.addPill(c, pills, cancel);
        SetupUi.addPill(c, pills, connect);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, Ui.px(c, 76), Gravity.TOP | Gravity.END);
        lp.topMargin = Ui.px(c, 310);
        lp.rightMargin = Ui.px(c, 96);
        page.addView(pills, lp);
        refresh();
    }

    private boolean valid() {
        return WifiKey.valid(security, edit.getText().toString());
    }

    /** Connect is dimmed and cannot take the focus or be pressed until the password fits. */
    private void refresh() {
        boolean ok = valid();
        connect.setAlpha(ok ? 1f : 0.4f);
        connect.setFocusable(ok);
        connect.setClickable(ok);
    }

    private void connect() {
        if (!valid()) return;
        String pwd = edit.getText().toString();
        NetworkWifiSession.Key key = NetworkWifiSession.key(security, pwd);
        hideIme();
        if (step.blocked("connect new network security=" + security)) {      // never the password
            step.pop();
            return;
        }
        if (key == null) {
            Log.w(TAG, "setup network write connect new network result=refused: key does not fit the security");
            NetworkActivity.toast(c, c.getString(R.string.network_connect_failed));
            step.pop();
            return;
        }
        Log.i(TAG, "setup network write connect new network security=" + security);      // never the password
        step.connecting(ssid);
        final Context app = c.getApplicationContext();
        final String failed = c.getString(R.string.network_connect_failed);
        step.link().connectNew(ssid, security, key, new WifiManager.ActionListener() {
            @Override
            public void onSuccess() {
                Log.i(TAG, "setup network write connect new network result=ok");
            }

            @Override
            public void onFailure(int reason) {
                Log.w(TAG, "setup network write connect new network result=failed " + reason);
                new Handler(Looper.getMainLooper()).post(() -> NetworkActivity.toast(app, failed));
            }
        });
        step.pop();
    }

    private void close() {
        hideIme();
        step.pop();
    }

    private void hideIme() {
        main.removeCallbacksAndMessages(null);
        InputMethodManager im = c.getSystemService(InputMethodManager.class);
        if (im != null) im.hideSoftInputFromWindow(edit.getWindowToken(), 0);
    }

    @Override
    public View view() {
        return page;
    }

    /** The page leaves: no IME, no delayed show, and the typed password is gone. */
    @Override
    public void hidden() {
        hideIme();
        edit.setText("");
    }

    @Override
    public void shown() {
        edit.requestFocus();
        main.postDelayed(() -> {
            InputMethodManager im = c.getSystemService(InputMethodManager.class);
            if (im != null) im.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
        }, 600);
    }

    @Override
    public boolean key(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) hideIme();
            return false;       // the step pops the page
        }
        return false;
    }
}
