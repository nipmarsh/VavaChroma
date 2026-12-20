package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.NetworkWifiSession;

/**
 * VAVA's password screen (InputPwdFragment, fragment_input_password): the network name, the password field
 * (white 8 % glass with the white ring, rounded 24, blue cursor), "Show the password" and Cancel / Confirm. 600 ms
 * after opening the field takes the focus and the keyboard opens. Confirm (or the keyboard's Next / Done) joins the
 * network only with more than 5 characters ({@link NetworkWifiSession#confirmAccepts}), with VAVA's key rules
 * ({@link NetworkWifiSession#key}), then goes back. Cancel and Back write nothing.
 */
public class NetworkPasswordActivity extends Activity implements HardwareGuard.Listener {
    static final String EXTRA_SSID = "ssid", EXTRA_SECURITY = "security";
    private static final String TAG = NetworkActivity.TAG;

    private String ssid;
    private int security;
    private EditText edit;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ssid = getIntent().getStringExtra(EXTRA_SSID);
        security = getIntent().getIntExtra(EXTRA_SECURITY, NetworkWifiSession.SECURITY_PSK);
        if (ssid == null) {
            finish();
            return;
        }
        build();
        Log.i(TAG, "network password screen opened");
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);   // the 600 ms keyboard timer must not run after the screen closed
        super.onDestroy();
    }

    private void build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.SCREEN);
        setContentView(root);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(col, new FrameLayout.LayoutParams(Ui.px(this, 948), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP));

        TextView name = new TextView(this);
        name.setText(ssid);
        name.setTextColor(Ui.INK_ON);
        name.setSingleLine(true);
        Ui.text(name, 40, 600);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // the field starts 111dp down; the name sits 15dp above it
        name.measure(0, 0);
        np.topMargin = Math.max(0, Ui.px(this, 222) - Ui.px(this, 30) - name.getMeasuredHeight());
        np.bottomMargin = Ui.px(this, 30);
        col.addView(name, np);

        edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextColor(Ui.INK_ON);
        edit.setHintTextColor(Ui.INK_OFF);
        Ui.text(edit, 32);
        int p = Ui.px(this, 30);
        edit.setPadding(p, 0, p, 0);
        edit.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        edit.setBackground(Ui.shape(0x14FFFFFF, Ui.fx(this, 24), Ui.ringWidth(this), Ui.RING));
        GradientDrawable cursor = new GradientDrawable();
        cursor.setColor(Ui.BLUE);
        cursor.setSize(Ui.px(this, 2), Ui.px(this, 40));
        edit.setTextCursorDrawable(cursor);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE) {
                confirm();
                return true;
            }
            return false;
        });
        col.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 120)));

        // "Show the password": a 19dp circle and the label, centred 25dp below the field
        LinearLayout show = new LinearLayout(this);
        show.setOrientation(LinearLayout.HORIZONTAL);
        show.setGravity(Gravity.CENTER_VERTICAL);
        show.setFocusable(true);
        show.setClickable(true);
        final Circle circle = new Circle(this);
        show.addView(circle, new LinearLayout.LayoutParams(Ui.px(this, 38), Ui.px(this, 38)));
        final TextView label = new TextView(this);
        label.setText(R.string.network_show_password);
        Ui.text(label, 28);
        label.setTextColor(NetworkActivity.ink(Ui.INK_ON, Ui.INK));
        label.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Ui.px(this, 20));
        show.addView(label, lp);
        show.setOnFocusChangeListener((v, has) -> {
            float s = has ? 1.1f : 1f;
            Grow.set(v, s);
        });
        show.setOnClickListener(v -> {
            circle.checked = !circle.checked;
            circle.invalidate();
            int sel = edit.getSelectionEnd();
            edit.setInputType(InputType.TYPE_CLASS_TEXT | (circle.checked
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            Ui.text(edit, 32);
            edit.setSelection(Math.max(0, Math.min(sel, edit.length())));
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.px(this, 50);
        col.addView(show, sp);

        // Cancel (left) and Confirm (right), 205x55dp, 88dp below the field, 7dp in from its ends
        FrameLayout buttons = new FrameLayout(this);
        TextView cancel = NetworkActivity.button(this, R.string.network_cancel, 32);
        cancel.setOnClickListener(v -> close());
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110), Gravity.START);
        cp.setMarginStart(Ui.px(this, 14));
        buttons.addView(cancel, cp);
        TextView ok = NetworkActivity.button(this, R.string.network_confirm, 32);
        ok.setOnClickListener(v -> confirm());
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110), Gravity.END);
        op.setMarginEnd(Ui.px(this, 14));
        buttons.addView(ok, op);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // 176 below the field: the check row (50 + 38) is in between
        bp.topMargin = Math.max(0, Ui.px(this, 176) - Ui.px(this, 50) - Ui.px(this, 38));
        col.addView(buttons, bp);

        handler.postDelayed(() -> {
            edit.requestFocus();
            InputMethodManager im = getSystemService(InputMethodManager.class);
            if (im != null) im.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
        }, 600);
    }

    private void hideIme() {
        InputMethodManager im = getSystemService(InputMethodManager.class);
        if (im != null) im.hideSoftInputFromWindow(edit.getWindowToken(), 0);
    }

    private void close() {
        hideIme();
        finish();
    }

    private void confirm() {
        String pwd = edit.getText().toString();
        if (!NetworkWifiSession.confirmAccepts(pwd)) return;
        hideIme();
        NetworkWifiSession.Key key = NetworkWifiSession.key(security, pwd);
        final Context app = getApplicationContext();
        if (key == null) {
            // VAVA sets no key and its connect fails; ours shows the same failure without trying
            Log.w(TAG, "network write connect new network result=refused: key does not fit the security");
            NetworkActivity.toast(app, getString(R.string.network_connect_failed));
            finish();
            return;
        }
        Log.i(TAG, "network write connect new network security=" + security);
        final String failed = getString(R.string.network_connect_failed);
        new WifiLink(this).connectNew(ssid, security, key, new WifiManager.ActionListener() {
            @Override
            public void onSuccess() {
                Log.i(TAG, "network write connect new network result=ok");
            }

            @Override
            public void onFailure(int reason) {
                Log.w(TAG, "network write connect new network result=failed " + reason);
                new Handler(Looper.getMainLooper()).post(() -> NetworkActivity.toast(app, failed));
            }
        });
        finish();
    }

    @Override
    public void onBackPressed() {
        close();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (NetworkActivity.hooked) HardwareGuard.get(this).start(this);
    }

    @Override
    protected void onStop() {
        HardwareGuard.get(this).stop(this);
        super.onStop();
    }

    /** The check circle: a dim ring (white while focused); checked: a blue disc with a white tick. */
    private static final class Circle extends View {
        boolean checked;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        Circle(Context c) {
            super(c);
            setDuplicateParentStateEnabled(true);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            if (s <= 0) return;
            float c = s / 2f;
            if (checked) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Ui.BLUE);
                cv.drawCircle(c, c, c, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.1f);
                paint.setColor(Color.WHITE);
                tick.reset();
                tick.moveTo(s * 0.27f, s * 0.52f);
                tick.lineTo(s * 0.44f, s * 0.68f);
                tick.lineTo(s * 0.74f, s * 0.36f);
                cv.drawPath(tick, paint);
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(s * 0.07f);
            paint.setColor(NetworkActivity.focusedState(this) ? Ui.INK_ON : Ui.INK_DIM);
            cv.drawCircle(c, c, c - s * 0.05f, paint);
        }
    }
}
