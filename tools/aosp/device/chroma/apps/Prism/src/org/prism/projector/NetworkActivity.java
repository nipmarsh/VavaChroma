package org.prism.projector;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.StateSet;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.prism.projector.core.NetworkWifiSession;
import org.prism.projector.core.NetworkWifiSession.Active;
import org.prism.projector.core.NetworkWifiSession.RowState;

/**
 * VAVA's Network panel (NetWorkFragment in RightBaseFragment): Wi-Fi, Wired Network, Network Diagnosis. The Wi-Fi and
 * wired rows show the green point and Connected / Disconnected as VAVA's getNetState decides
 * ({@link NetworkWifiSession#wifiRow}); the panel reads the network again every 3 s (NetWorkFragment$1) and rebuilds
 * the rows when the type changed. OK or Right opens the row, Left does nothing, Back closes. Only Network Diagnosis
 * has a description (VAVA's).
 *
 * <p>This file also holds the drawings and widgets the network screens share (VAVA's GFToast, SwitchView,
 * ConfirmWindow, the Wi-Fi icons), all redrawn here, no VAVA image.
 *
 * <p>Test hook (tools/projector-check.sh stage3 network, through the alias .NetworkHook that needs
 * WRITE_SECURE_SETTINGS): {@code am start -n org.prism.projector/.NetworkHook [--es screen wifi|wired|diagnosis]}.
 * Read only: it opens the panel (and the named screen), logs {@code network ...} status lines and registers the
 * hardware guard so temperature lines keep coming. It never writes anything (adb runs over this Wi-Fi).
 */
public class NetworkActivity extends Activity implements HardwareGuard.Listener {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    static final String TAG = HardwareGuard.TAG;
    /** VAVA NetWorkFragment$1: the panel reads the network type again every 3 s. */
    private static final long POLL_MS = 3000;

    /** True while a run started through .NetworkHook is open: the network screens then register the guard. */
    static boolean hooked;

    private Ui.Panel panel;
    private Active shown;
    private final LinearLayout[] rows = new LinearLayout[3];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private HardwareGuard guard;
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            Active a = active(NetworkActivity.this);
            if (a != shown) {
                Log.i(TAG, "network panel type changed " + shown + " -> " + a);
                build(a);
            }
            handler.postDelayed(this, POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        panel = Ui.sidePanel(this, R.string.network_menu_network);
        cover = new Ui.ChildCover(this, panel.root);
        build(active(this));
        if (b == null && viaHook(getIntent())) hook(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) hook(intent);
    }

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.NetworkHook".equals(i.getComponent().getClassName());
    }

    /** Read only: log the panel, then open the named screen (which logs its own status line). */
    private void hook(Intent i) {
        hooked = true;
        guard.start(this);
        logStatus(this, "network hook");
        String s = i.getStringExtra("screen");
        Class<?> target = null;
        if ("wifi".equals(s)) target = NetworkWifiActivity.class;
        else if ("wired".equals(s)) target = NetworkIpActivity.class;
        else if ("diagnosis".equals(s)) target = NetworkDiagnosisActivity.class;
        else if (s != null) Log.w(TAG, "network hook screen=" + s + " result=refused: unknown screen");
        if (target != null) {
            Intent o = new Intent(this, target);
            if (target == NetworkIpActivity.class) o.putExtra(NetworkIpActivity.EXTRA_WIRED, true);
            startActivity(o);
        }
    }

    /** One read-only status line: the active type, Wi-Fi on/off, the panel rows' states. */
    static void logStatus(Context c, String what) {
        Active a = active(c);
        WifiManager wm = c.getSystemService(WifiManager.class);
        RowState w = NetworkWifiSession.wifiRow(a), e = NetworkWifiSession.wiredRow(a);
        Log.i(TAG, what + " status active=" + a + " wifiEnabled=" + (wm != null && wm.isWifiEnabled())
                + " wifiRow=" + (w.selectable ? "selectable" : "off") + ":" + w.connected
                + " wiredRow=" + (e.selectable ? "selectable" : "off") + ":" + e.connected);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (hooked) guard.start(this);
        handler.removeCallbacks(poll);
        handler.postDelayed(poll, POLL_MS);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Active a = active(this);
        if (a != shown) build(a);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(poll);
        guard.stop(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) hooked = false;
        super.onDestroy();
    }

    private void build(Active a) {
        int focused = -1;
        for (int i = 0; i < rows.length; i++) if (rows[i] != null && rows[i].hasFocus()) focused = i;
        shown = a;
        panel.list.removeAllViews();
        RowState w = NetworkWifiSession.wifiRow(a), e = NetworkWifiSession.wiredRow(a);
        rows[0] = row(getString(R.string.network_wifi), w, NetworkWifiActivity.class, false);
        rows[1] = row(getString(R.string.network_wired), e, NetworkIpActivity.class, true);
        rows[2] = row(getString(R.string.network_diagnosis), null, NetworkDiagnosisActivity.class, false);
        int f = focused >= 0 && rows[focused].isFocusable() ? focused : NetworkWifiSession.firstFocus(a);
        if (!rows[f].isFocusable()) f = 2;
        rows[f].requestFocus();
        Log.i(TAG, "network screen opened, active " + a);
    }

    /** A panel row; {@code s} null: Network Diagnosis (always selectable, no point, no value). */
    private LinearLayout row(CharSequence label, RowState s, final Class<?> screen, final boolean wired) {
        boolean selectable = s == null || s.selectable;
        LinearLayout r = Ui.row(this, label, selectable);
        if (s != null) {
            View point = new View(this);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(Ui.GREEN);
            point.setBackground(dot);
            point.setVisibility(s.point ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Ui.px(this, 14), Ui.px(this, 14));
            pp.setMarginEnd(Ui.px(this, 12));
            TextView v = new TextView(this);
            Ui.text(v, 28);
            v.setSingleLine(true);
            v.setDuplicateParentStateEnabled(true);
            if (s.connected != null) v.setText(s.connected ? R.string.network_connected : R.string.network_disconnected);
            v.setTextColor(selectable ? Ui.valueInk() : ColorStateList.valueOf(Ui.INK_OFF));
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            // row(): [label, spacer, chevron]; the point and value go before the chevron as in right_child_item
            r.addView(point, 2, pp);
            r.addView(v, 3, vp);
        }
        final boolean isDiagnosis = s == null;
        r.setOnFocusChangeListener((view, has) -> {
            if (!has) return;
            if (isDiagnosis) Ui.description(panel).focus(view, R.string.network_desc_diagnosis);
            else Ui.description(panel).hide();
        });
        r.setOnClickListener(view -> open(screen, wired));
        r.setOnKeyListener((view, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                open(screen, wired);
                return true;
            }
            return code == KeyEvent.KEYCODE_DPAD_LEFT;      // VAVA: Left does nothing
        });
        panel.list.addView(r);
        return r;
    }

    private void open(Class<?> screen, boolean wired) {
        Intent i = new Intent(this, screen);
        if (wired) i.putExtra(NetworkIpActivity.EXTRA_WIRED, true);
        startActivity(i);
    }

    // =========================================================================================================
    // Shared by the network screens
    // =========================================================================================================

    /** VAVA's reading of the network: the active NetworkInfo's type. */
    static Active active(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
        if (ni == null) return Active.NONE;
        switch (ni.getType()) {
            case ConnectivityManager.TYPE_WIFI: return Active.WIFI;
            case ConnectivityManager.TYPE_ETHERNET: return Active.ETHERNET;
            default: return Active.OTHER;
        }
    }

    static ColorStateList ink(int focused, int normal) {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {focused, normal});
    }

    /** wifi_item_bg_selector (also the list items, network_info_item): brighter glass with the white ring; else clear. */
    static Drawable itemBg(Context c) {
        return Ui.focusBg(c, Ui.fx(c, Ui.ROW_RADIUS), 0);
    }

    /** correction_btn_bg_selector: a pill, white 10 % at rest, the white pill while focused. */
    static Drawable buttonBg(Context c) {
        return Ui.buttonBg(c, Ui.fx(c, 55));
    }

    /** The 410x110 button (Cancel / Confirm / Save / Set up network): semibold text, dark on the white pill. */
    static TextView button(Context c, int text, int textPx) {
        TextView t = new TextView(c);
        t.setText(text);
        Ui.text(t, textPx, 600);
        t.setTextColor(Ui.buttonInk());
        t.setGravity(Gravity.CENTER);
        t.setBackground(buttonBg(c));
        t.setFocusable(true);
        t.setClickable(true);
        return t;
    }

    static boolean focusedState(View v) {
        return StateSet.stateSetMatches(new int[] {android.R.attr.state_focused}, v.getDrawableState());
    }

    /** The toast (GFToast's place and time: top right, long): a dark glass pill, 30 px medium text. */
    static void toast(Context c, CharSequence s) {
        Context a = c.getApplicationContext();
        TextView t = new TextView(a);
        t.setText(s);
        Ui.text(t, 30, 500);
        t.setTextColor(Ui.INK_ON);
        t.setPadding(Ui.px(a, 36), Ui.px(a, 20), Ui.px(a, 36), Ui.px(a, 20));
        t.setBackground(Ui.shape(Ui.GLASS_SOLID, Ui.fx(a, 24), Math.max(1, Ui.px(a, 1)), Ui.EDGE));
        Toast toast = new Toast(a);
        toast.setView(t);
        toast.setDuration(Toast.LENGTH_LONG);
        toast.setGravity(Gravity.TOP | Gravity.END, Ui.px(a, 120), Ui.px(a, 110));
        toast.show();
    }

    /** VAVA's plain toasts of the IP screens (Toast.makeText, short). */
    static void plainToast(Context c, CharSequence s) {
        Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }

    /**
     * VAVA's other settings app (TvSettings) "add network" screen, as VAVA starts it. Logged and ignored when the image
     * has no TvSettings.
     */
    static void addNetwork(Context c) {
        Intent i = new Intent().setComponent(new ComponentName("com.android.tv.settings",
                "com.android.tv.settings.connectivity.AddWifiNetworkActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
            Log.i(TAG, "network add network: TvSettings AddWifiNetworkActivity started");
        } catch (RuntimeException e) {
            Log.w(TAG, "network add network result=failed: " + e);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // The switch (Ui.drawSwitch: green pill open, white 16 % closed, white knob); 200 ms
    // ---------------------------------------------------------------------------------------------------------

    static final class SwitchView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private boolean on;
        private float pos;
        private int center = Ui.FOCUS_SCREEN;
        private ValueAnimator anim;

        SwitchView(Context c) {
            super(c);
        }

        boolean isOn() {
            return on;
        }

        void setCenterColor(int color) {
            center = color;
            invalidate();
        }

        void set(boolean on, boolean animate) {
            this.on = on;
            if (anim != null) anim.cancel();
            float to = on ? 1f : 0f;
            if (!animate || !isAttachedToWindow()) {
                pos = to;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(pos, to).setDuration(200);
            anim.addUpdateListener(a -> {
                pos = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            Ui.drawSwitch(cv, paint, track, w, h, pos);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Icons (our drawings of VAVA's mipmaps)
    // ---------------------------------------------------------------------------------------------------------

    /** The Wi-Fi strength: a dot and three arcs, the first {@code level} bright, a padlock unless open. */
    static final class WifiIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private int level = 4;
        private boolean lock = true;

        WifiIcon(Context c) {
            super(c);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void set(int level, boolean lock) {
            this.level = level;
            this.lock = lock;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            if (s <= 0) return;
            float cx = s * 0.45f, cy = s * 0.80f;
            int on = 0xD9FFFFFF, off = 0x33FFFFFF;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(level >= 1 ? on : off);
            cv.drawCircle(cx, cy, s * 0.07f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(s * 0.085f);
            for (int i = 1; i <= 3; i++) {
                float r = s * (0.06f + 0.205f * i);
                oval.set(cx - r, cy - r, cx + r, cy + r);
                paint.setColor(level >= 4 || i < level ? on : off);
                cv.drawArc(oval, -135, 90, false, paint);
            }
            if (lock) {
                paint.setColor(on);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.06f);
                oval.set(s * 0.74f, s * 0.56f, s * 0.90f, s * 0.76f);
                cv.drawArc(oval, 180, 180, false, paint);
                paint.setStyle(Paint.Style.FILL);
                oval.set(s * 0.68f, s * 0.68f, s * 0.96f, s * 0.92f);
                cv.drawRoundRect(oval, s * 0.03f, s * 0.03f, paint);
            }
        }
    }

    /** The access point state icons: white disc with a tick / an X / "!", the turning ring while connecting. */
    static final class StateIcon extends View {
        static final int TICK = 0, CROSS = 1, WARN = 2, SPIN = 3;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final Path path = new Path();
        private int kind = TICK;
        private int disc = Color.WHITE, mark = Ui.INK_DARK;
        private ObjectAnimator turn;

        StateIcon(Context c) {
            super(c);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        /** Colours of the disc and the mark (the diagnosis tips use a green or red disc). */
        StateIcon colors(int disc, int mark) {
            this.disc = disc;
            this.mark = mark;
            invalidate();
            return this;
        }

        void set(int kind) {
            this.kind = kind;
            if (kind == SPIN) {
                if (turn == null) {
                    turn = ObjectAnimator.ofFloat(this, "rotation", 0f, 360f).setDuration(1000);
                    turn.setRepeatCount(ValueAnimator.INFINITE);
                    turn.setInterpolator(new LinearInterpolator());
                }
                if (!turn.isStarted()) turn.start();
            } else if (turn != null) {
                turn.cancel();
                setRotation(0f);
            }
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (turn != null) turn.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            if (s <= 0) return;
            float c = s / 2f;
            if (kind == SPIN) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.1f);
                paint.setColor(Ui.INK);
                oval.set(s * 0.12f, s * 0.12f, s * 0.88f, s * 0.88f);
                for (int i = 0; i < 3; i++) cv.drawArc(oval, i * 120 + 15, 90, false, paint);
                return;
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(disc);
            cv.drawCircle(c, c, s * 0.45f, paint);
            paint.setColor(mark);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(s * 0.09f);
            path.reset();
            if (kind == TICK) {
                path.moveTo(s * 0.29f, s * 0.51f);
                path.lineTo(s * 0.44f, s * 0.65f);
                path.lineTo(s * 0.71f, s * 0.37f);
                cv.drawPath(path, paint);
            } else if (kind == CROSS) {
                cv.drawLine(s * 0.34f, s * 0.34f, s * 0.66f, s * 0.66f, paint);
                cv.drawLine(s * 0.66f, s * 0.34f, s * 0.34f, s * 0.66f, paint);
            } else {
                cv.drawLine(c, s * 0.26f, c, s * 0.56f, paint);
                paint.setStyle(Paint.Style.FILL);
                cv.drawCircle(c, s * 0.72f, s * 0.055f, paint);
            }
        }
    }

    /** "Add network" (thin ring with a plus; focused: white disc with a dark plus) and "Refresh" (two arrows). */
    static final class ActionIcon extends View {
        static final int ADD = 0, REFRESH = 1;
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final Path path = new Path();

        ActionIcon(Context c, int kind) {
            super(c);
            this.kind = kind;
            paint.setStrokeCap(Paint.Cap.ROUND);
            setDuplicateParentStateEnabled(true);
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
            boolean f = focusedState(this);
            float c = s / 2f;
            if (kind == ADD) {
                paint.setColor(Color.WHITE);
                if (f) {
                    paint.setStyle(Paint.Style.FILL);
                    cv.drawCircle(c, c, s * 0.45f, paint);
                    paint.setColor(Ui.INK_DARK);
                } else {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(s * 0.05f);
                    cv.drawCircle(c, c, s * 0.43f, paint);
                }
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * (f ? 0.09f : 0.06f));
                cv.drawLine(c, s * 0.28f, c, s * 0.72f, paint);
                cv.drawLine(s * 0.28f, c, s * 0.72f, c, paint);
                return;
            }
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            float sw = s * (f ? 0.09f : 0.05f);
            paint.setStrokeWidth(sw);
            oval.set(s * 0.15f, s * 0.15f, s * 0.85f, s * 0.85f);
            cv.drawArc(oval, 200, 130, false, paint);
            cv.drawArc(oval, 20, 130, false, paint);
            paint.setStyle(Paint.Style.FILL);
            arrowHead(cv, 330, s, f);
            arrowHead(cv, 150, s, f);
        }

        private void arrowHead(Canvas cv, float deg, float s, boolean bold) {
            double a = Math.toRadians(deg);
            float r = s * 0.35f, c = s / 2f;
            float x = c + (float) (r * Math.cos(a)), y = c + (float) (r * Math.sin(a));
            float k = s * (bold ? 0.16f : 0.13f);
            double t = a + Math.PI / 2;          // direction of travel (clockwise)
            float tx = (float) Math.cos(t), ty = (float) Math.sin(t), nx = (float) Math.cos(a), ny = (float) Math.sin(a);
            path.reset();
            path.moveTo(x + tx * k, y + ty * k);
            path.lineTo(x + nx * k * 0.7f, y + ny * k * 0.7f);
            path.lineTo(x - nx * k * 0.7f, y - ny * k * 0.7f);
            path.close();
            cv.drawPath(path, paint);
        }
    }

    /** The Wi-Fi off picture: a grey satellite dish sending waves. */
    static final class DishIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final Path path = new Path();

        DishIcon(Context c) {
            super(c);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            if (s <= 0) return;
            int grey = 0xFF8A8A8A;
            paint.setColor(grey);
            paint.setStyle(Paint.Style.FILL);
            // dish: half disc turned to the upper right
            cv.save();
            cv.rotate(-45, s * 0.40f, s * 0.58f);
            oval.set(s * 0.12f, s * 0.30f, s * 0.68f, s * 0.86f);
            cv.drawArc(oval, 0, 180, true, paint);
            cv.restore();
            // feed arm and horn
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(s * 0.03f);
            cv.drawLine(s * 0.40f, s * 0.58f, s * 0.58f, s * 0.40f, paint);
            paint.setStyle(Paint.Style.FILL);
            cv.drawCircle(s * 0.59f, s * 0.39f, s * 0.035f, paint);
            // stand
            path.reset();
            path.moveTo(s * 0.36f, s * 0.70f);
            path.lineTo(s * 0.24f, s * 0.92f);
            path.lineTo(s * 0.54f, s * 0.92f);
            path.close();
            cv.drawPath(path, paint);
            // waves
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(s * 0.035f);
            for (int i = 1; i <= 3; i++) {
                float r = s * 0.09f * i;
                oval.set(s * 0.60f - r, s * 0.38f - r, s * 0.60f + r, s * 0.38f + r);
                cv.drawArc(oval, -80, 80, false, paint);
            }
        }
    }

    /** The diagnosis pictures (230x152): the projector (no logo), the network, the website (planet with a ring). */
    static final class DiagnosisImage extends View {
        static final int DEVICE = 0, NETWORK = 1, WEB = 2;
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private boolean wired;      // NETWORK: an Ethernet port instead of the Wi-Fi waves (UI walk S16)

        DiagnosisImage(Context c, int kind) {
            super(c);
            this.kind = kind;
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setWired(boolean w) {
            if (wired == w) return;
            wired = w;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            paint.setShader(new LinearGradient(0, 0, 0, h, 0xFFFFFFFF, 0xFFB8B8B8, Shader.TileMode.CLAMP));
            paint.setStyle(Paint.Style.FILL);
            if (kind == DEVICE) {
                r.set(w * 0.12f, h * 0.22f, w * 0.88f, h * 0.84f);
                cv.drawRoundRect(r, h * 0.10f, h * 0.10f, paint);
                paint.setShader(null);
                paint.setColor(0xFF1C1C22);
                cv.drawCircle(w * 0.28f, h * 0.53f, h * 0.13f, paint);
                paint.setColor(0xFF5A5A5A);
                cv.drawCircle(w * 0.28f, h * 0.53f, h * 0.07f, paint);
                paint.setColor(0xFF8A8A8A);
                r.set(w * 0.48f, h * 0.70f, w * 0.80f, h * 0.73f);
                cv.drawRect(r, paint);
            } else if (kind == NETWORK && wired) {
                float cx = w / 2f, s = h;
                r.set(cx - s * 0.32f, h * 0.18f, cx + s * 0.32f, h * 0.86f);       // the jack
                cv.drawRoundRect(r, s * 0.08f, s * 0.08f, paint);
                paint.setShader(null);
                paint.setColor(0xFF1C1C22);                                        // its opening, latch slot under it
                r.set(cx - s * 0.20f, h * 0.36f, cx + s * 0.20f, h * 0.66f);
                cv.drawRect(r, paint);
                r.set(cx - s * 0.09f, h * 0.66f, cx + s * 0.09f, h * 0.74f);
                cv.drawRect(r, paint);
                paint.setColor(0xFFB8B8B8);                                        // the contacts
                for (int i = 0; i < 4; i++) {
                    float x = cx - s * 0.135f + i * s * 0.09f;
                    r.set(x - s * 0.015f, h * 0.36f, x + s * 0.015f, h * 0.45f);
                    cv.drawRect(r, paint);
                }
            } else if (kind == NETWORK) {
                float cx = w / 2f, cy = h * 0.86f, s = h;
                cv.drawCircle(cx, cy - s * 0.02f, s * 0.07f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.09f);
                for (int i = 1; i <= 3; i++) {
                    float rr = s * (0.06f + 0.22f * i);
                    r.set(cx - rr, cy - rr, cx + rr, cy + rr);
                    cv.drawArc(r, -135, 90, false, paint);
                }
            } else {
                float cx = w / 2f, cy = h / 2f, rr = h * 0.32f;
                cv.drawCircle(cx, cy, rr, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(h * 0.05f);
                cv.save();
                cv.rotate(-20, cx, cy);
                r.set(cx - rr * 1.75f, cy - rr * 0.45f, cx + rr * 1.75f, cy + rr * 0.45f);
                cv.drawArc(r, -10, 200, false, paint);
                cv.restore();
            }
            paint.setShader(null);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // VAVA ConfirmWindow (window_confirm, network type), as a small glass card in the middle of the screen (720
    // wide, rounded 48): the tip (28 px medium, primary ink) then the choices as pills (white 10 %, the white pill
    // with dark text while focused). Fades in; Back closes it. The screen under it is hidden meanwhile (one panel at
    // a time) and comes back with the same row focused.
    // ---------------------------------------------------------------------------------------------------------

    interface Choice {
        void chosen(int index);
    }

    static final class Confirm {
        private final FrameLayout layer;
        private final ViewGroup under;
        private final Ui.Cover cover;

        private Confirm(ViewGroup under, FrameLayout layer, Ui.Cover cover) {
            this.under = under;
            this.layer = layer;
            this.cover = cover;
        }

        boolean isShowing() {
            return layer.getParent() != null;
        }

        void dismiss() {
            if (!isShowing()) return;
            ((ViewGroup) layer.getParent()).removeView(layer);
            under.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            cover.show();
        }

        /** Shows the window over {@code a}'s content; {@code under} is hidden and cannot take the focus meanwhile. */
        static Confirm show(Activity a, ViewGroup under, CharSequence tip, CharSequence[] items, Choice choice) {
            Context c = a;
            FrameLayout layer = new FrameLayout(c);
            layer.setClickable(true);
            layer.setBackground(new ColorDrawable(Color.TRANSPARENT));
            LinearLayout p = new LinearLayout(c);
            p.setOrientation(LinearLayout.VERTICAL);
            p.setGravity(Gravity.CENTER_HORIZONTAL);
            Ui.glass(p, 48);
            int pad = Ui.px(c, 48);
            p.setPadding(pad, pad, pad, Ui.px(c, 36));
            Ui.noClip(p);
            TextView t = new TextView(c);
            t.setText(tip);
            t.setTextColor(Ui.INK_ON);
            t.setGravity(Gravity.CENTER);
            Ui.text(t, 28, 500);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.setMargins(0, 0, 0, Ui.px(c, 40));
            p.addView(t, tp);
            Confirm[] self = new Confirm[1];
            View first = null;
            for (int i = 0; i < items.length; i++) {
                final int index = i;
                FrameLayout item = new FrameLayout(c);
                item.setFocusable(true);
                item.setClickable(true);
                item.setBackground(Ui.buttonBg(c, Ui.fx(c, 44)));
                item.setStateListAnimator(Ui.focusScale(item, Ui.ROW_SCALE));
                TextView l = new TextView(c);
                l.setText(items[i]);
                l.setSingleLine(true);
                l.setTextColor(Ui.buttonInk());
                l.setDuplicateParentStateEnabled(true);
                Ui.text(l, 30, 600);
                item.addView(l, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                item.setOnClickListener(v -> {
                    self[0].dismiss();
                    choice.chosen(index);
                });
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 88));
                ip.bottomMargin = Ui.px(c, 12);
                p.addView(item, ip);
                if (first == null) first = item;
            }
            layer.addView(p, new FrameLayout.LayoutParams(Ui.px(c, 720), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            Ui.Cover cover = new Ui.Cover();
            cover.hide(under);          // one panel at a time: the window alone (the row focused now is remembered)
            under.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            ViewGroup content = a.findViewById(android.R.id.content);
            content.addView(layer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            self[0] = new Confirm(under, layer, cover);
            p.setAlpha(0f);
            p.animate().alpha(1f).setDuration(250).start();
            if (first != null) first.requestFocus();
            return self[0];
        }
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
