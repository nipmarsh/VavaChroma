package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.NetworkWifiSession.Active;

/**
 * VAVA's Network Diagnosis (NetworkDiagnosisFragment, fragment_network_diagnosis): projector - dots - network - dots -
 * website, then three tip lines and "Set up network". After 1 s it checks the active network; with one, it runs
 * VAVA's {@code ping -c 1 -w 10 www.google.com} and shows the result 1 s later. On a failure the button appears and
 * takes the focus; OK on it goes back. Read only.
 */
public class NetworkDiagnosisActivity extends Activity implements HardwareGuard.Listener {
    private static final String TAG = NetworkActivity.TAG;
    private static final int RED = Ui.RED;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Dots connect1, connect2;
    private View net, web;
    private final NetworkActivity.StateIcon[] tipIcons = new NetworkActivity.StateIcon[3];
    private final TextView[] tipTexts = new TextView[3];
    private final LinearLayout[] tips = new LinearLayout[3];
    private TextView button;
    private Thread ping;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        build();
        Log.i(TAG, "network diagnosis screen opened");
        handler.postDelayed(this::check, 1000);
    }

    private View image(LinearLayout row, int kind) {
        View v = new NetworkActivity.DiagnosisImage(this, kind);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.px(this, 230), Ui.px(this, 152));
        p.topMargin = Ui.px(this, 270);
        row.addView(v, p);
        return v;
    }

    private Dots dots(LinearLayout row) {
        Dots d = new Dots(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.px(this, 16 * 3 + 30 * 2 + 16), Ui.px(this, 32));
        p.topMargin = Ui.px(this, 340 - 8);
        p.setMarginStart(Ui.px(this, 84));
        p.setMarginEnd(Ui.px(this, 84));
        row.addView(d, p);
        return d;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.SCREEN);
        root.setClipChildren(false);
        setContentView(root);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_HORIZONTAL);
        row.setClipChildren(false);
        image(row, NetworkActivity.DiagnosisImage.DEVICE);
        connect1 = dots(row);
        net = image(row, NetworkActivity.DiagnosisImage.NETWORK);
        connect2 = dots(row);
        web = image(row, NetworkActivity.DiagnosisImage.WEB);
        net.setAlpha(0.4f);
        ((NetworkActivity.DiagnosisImage) net).setWired(NetworkActivity.active(this) == Active.ETHERNET);
        web.setAlpha(0.4f);
        root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < 3; i++) {
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.HORIZONTAL);
            t.setGravity(Gravity.CENTER_VERTICAL);
            tipIcons[i] = new NetworkActivity.StateIcon(this);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(this, 32), Ui.px(this, 32));
            ip.setMarginEnd(Ui.px(this, 20));
            t.addView(tipIcons[i], ip);
            tipTexts[i] = new TextView(this);
            tipTexts[i].setTextColor(Color.WHITE);
            Ui.text(tipTexts[i], 32);
            t.addView(tipTexts[i]);
            t.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.topMargin = Ui.px(this, i == 0 ? 98 : 30);
            tp.setMarginStart(Ui.px(this, 660));
            root.addView(t, tp);
            tips[i] = t;
        }
        button = NetworkActivity.button(this, R.string.network_diag_button, 36);
        button.setVisibility(View.INVISIBLE);
        button.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Ui.px(this, 410), Ui.px(this, 110));
        bp.topMargin = Ui.px(this, 100);
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(button, bp);
    }

    private void tip(int i, boolean ok, int text) {
        tipIcons[i].colors(ok ? Ui.GREEN : RED, Color.WHITE)
                .set(ok ? NetworkActivity.StateIcon.TICK : NetworkActivity.StateIcon.CROSS);
        tipTexts[i].setText(text);
        tips[i].setVisibility(View.VISIBLE);
    }

    private void showButton() {
        button.setVisibility(View.VISIBLE);
        button.requestFocus();
    }

    private void check() {
        Active a = NetworkActivity.active(this);
        if (a == Active.NONE) {
            connect1.set(Dots.FAIL);
            tip(0, false, R.string.network_diag_fail_1);
            showButton();
            Log.i(TAG, "network diagnosis result=no_network");
            return;
        }
        connect1.set(Dots.OK);
        ((NetworkActivity.DiagnosisImage) net).setWired(a == Active.ETHERNET);
        net.setAlpha(1f);
        ping = new Thread(() -> {
            boolean ok;
            try {
                Process p = Runtime.getRuntime().exec(new String[] {"ping", "-c", "1", "-w", "10", "www.google.com"});
                ok = p.waitFor() == 0;
            } catch (Exception e) {
                ok = false;
            }
            final boolean result = ok;
            handler.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                Log.i(TAG, "network diagnosis result=" + (result ? "internet_ok" : "no_internet") + " active=" + a);
                if (result) {
                    connect2.set(Dots.OK);
                    web.setAlpha(1f);
                    tip(0, true, R.string.network_diag_ok_1);
                    tip(1, true, R.string.network_diag_ok_2);
                    tip(2, true, R.string.network_diag_ok_3);
                } else {
                    connect2.set(Dots.FAIL);
                    web.setAlpha(0.4f);
                    tip(0, false, R.string.network_diag_fail_2);
                    tip(1, false, R.string.network_diag_fail_3);
                    showButton();
                }
            }, 1000);
        }, "network-diagnosis-ping");
        ping.start();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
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

    /** VAVA ConnectDiagnosisView: three 8dp dots 15dp apart; on a result the middle one becomes a tick or X disc twice as big. */
    private static final class Dots extends View {
        static final int WAIT = 0, OK = 1, FAIL = 2;
        private int state = WAIT;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dots(Context c) {
            super(c);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void set(int s) {
            state = s;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float h = getHeight();
            if (h <= 0) return;
            float d = Ui.px(getContext(), 16), gap = Ui.px(getContext(), 30), cy = h / 2f;
            float x0 = Ui.px(getContext(), 8) + d / 2f;
            for (int i = 0; i < 3; i++) {
                float cx = x0 + i * (d + gap);
                if (i == 1 && state != WAIT) {
                    float r = d;      // scaled 2x
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(state == OK ? Ui.GREEN : RED);
                    cv.drawCircle(cx, cy, r, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(r * 0.22f);
                    paint.setColor(Color.WHITE);
                    if (state == OK) {
                        cv.drawLine(cx - r * 0.45f, cy + r * 0.02f, cx - r * 0.1f, cy + r * 0.35f, paint);
                        cv.drawLine(cx - r * 0.1f, cy + r * 0.35f, cx + r * 0.45f, cy - r * 0.3f, paint);
                    } else {
                        cv.drawLine(cx - r * 0.35f, cy - r * 0.35f, cx + r * 0.35f, cy + r * 0.35f, paint);
                        cv.drawLine(cx + r * 0.35f, cy - r * 0.35f, cx - r * 0.35f, cy + r * 0.35f, paint);
                    }
                    continue;
                }
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(state == WAIT ? 0x59FFFFFF : Color.WHITE);
                cv.drawCircle(cx, cy, d / 2f, paint);
            }
        }
    }
}
