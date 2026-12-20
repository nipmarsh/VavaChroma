package org.prism.projector;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.GeneralTimerSession;
import org.prism.projector.core.ShutdownCountdown;

import java.util.function.BooleanSupplier;

/**
 * The 10 second warning before the timed shutdown (VAVA PowerMenu {@code ShutdownDialog}), as VAVA shows it: a window
 * over everything (TYPE_APPLICATION_OVERLAY marked a system application overlay, SYSTEM_ALERT_WINDOW and
 * SYSTEM_APPLICATION_OVERLAY held by the privileged app, so policy cannot hide it), owned by
 * {@link ShutdownTimerService}. Look (Prism's dark glass): the whole screen dimmed (black 60 %), a small glass card in
 * the middle (640 wide, rounded 48) with a ring that empties as the seconds go, the number and "s" in it, the tip
 * (30 px, primary ink) and the focused Cancel button (the white pill, dark text). Back is swallowed. The counting is
 * {@link ShutdownCountdown}.
 * One panel at a time: while the window is up every Prism process hides its overlay screens
 * ({@link PrismApp#overAll}), and the screen with the focus comes back when it goes.
 *
 * <p>The warning must be seen for the whole 10 s: the count starts only after the first drawn frame; if the window
 * cannot be added, is hidden or removed before 0, the countdown is cancelled (row 0 and the timer closed), never a
 * turn off. At 0: Global {@code general_timing_on_standby} still armed with the same start time, else it ends quietly
 * ({@code countdown done armed=false}); then, in VAVA's order, row 0 first, then {@link PowerCalls#turnOff}, then the
 * timer is closed. Global {@code prism_power_dry_run} = "1" (read at 0, set only by the test hook; unreadable counts
 * as dry) skips the op. Log lines: {@code countdown N}, {@code countdown cancelled}, {@code countdown done
 * armed=false}, {@code countdown done dry_run=true|false}.
 *
 * <p>The same window warns when the HDMI source on screen went to sleep ({@link SourceStandbyService}, the second
 * constructor): its own seconds, text and button, any key keeps the projector on, and the timer's rows are not touched.
 */
final class ShutdownCountdownOverlay implements ShutdownCountdown.Host {
    static final String DRY_RUN_KEY = "prism_power_dry_run";
    private static final String TAG = HardwareGuard.TAG;
    private static final int SCRIM = 0x99000000, ACCENT = Ui.ORANGE;

    /** What the owner (the timer service) does for the overlay. */
    interface Owner {
        /** The window was drawn: the 10 s count started. */
        void shown();
        /** Close the timer (row 0 is already written): Cancel, hidden before 0, turn off done. */
        void closeTimer();
        /** Ended without closing the timer (no longer armed). */
        void ended();
    }

    /** The window's root: reports when it is hidden or removed, swallows Back. */
    private final class Root extends FrameLayout {
        Root(Context c) {
            super(c);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            gone("detached");
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != View.VISIBLE) gone("hidden");
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (armed != null) {    // the source went to sleep: any key keeps the projector on
                if (e.getAction() == KeyEvent.ACTION_DOWN) countdown.cancel();
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) return true; // VAVA swallows Back
            return super.dispatchKeyEvent(e);
        }
    }

    private final Context context;
    private final Owner owner;
    private final GeneralStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable step = new Runnable() {
        @Override
        public void run() {
            countdown.second();
        }
    };
    private final ShutdownCountdown countdown;
    private final String countedStart;
    private final int seconds, tip, button;
    private final BooleanSupplier armed;    // null: the shutdown timer, armed by its stored rows
    private WindowManager wm;
    private Root root;
    private TextView number;
    private Ring ring;
    private ViewTreeObserver.OnDrawListener drawListener;
    private boolean ended, drawn;

    ShutdownCountdownOverlay(Context context, Owner owner) {
        this(context, owner, ShutdownCountdown.START, R.string.str_shutdown_tip, R.string.str_cancel, null);
    }

    /** @param armed asked at 0: true = still turn off; false, or a throw = stay on */
    ShutdownCountdownOverlay(Context context, Owner owner, int seconds, int tip, int button, BooleanSupplier armed) {
        this.seconds = seconds;
        this.tip = tip;
        this.button = button;
        this.armed = armed;
        this.countdown = new ShutdownCountdown(this, seconds);
        this.context = context;
        this.owner = owner;
        this.store = new SettingsStore(context.getContentResolver());
        this.countedStart = store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY);
    }

    /** Adds the window; false (and already cancelled) when it could not be added. Main thread. */
    boolean show() {
        try {
            if (!Settings.canDrawOverlays(context)) throw new IllegalStateException("overlay permission refused");
            wm = context.getSystemService(WindowManager.class);
            root = new Root(context);
            build(root);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            // A system application overlay: window-manager policy (keyguard, "hide non-system overlays" set by
            // Settings and permission screens) must not hide it unseen. If this cannot be set, nothing is shown.
            lp.setSystemApplicationOverlay(true);
            drawListener = new ViewTreeObserver.OnDrawListener() {
                @Override
                public void onDraw() {
                    main.post(ShutdownCountdownOverlay.this::firstFrame);
                }
            };
            root.getViewTreeObserver().addOnDrawListener(drawListener);
            wm.addView(root, lp);
            // One panel at a time: an open Prism panel must not stay drawn around the warning (audit S11)
            PrismApp.overAll(context, true);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "countdown overlay not added: " + e);
            root = null;
            cancelClosed();
            return false;
        }
    }

    private void firstFrame() {
        if (ended || drawn || root == null || !root.isAttachedToWindow()
                || root.getWindowVisibility() != View.VISIBLE) return;
        drawn = true;
        if (drawListener != null) { // one visible frame is enough: stop listening (not inside onDraw)
            root.getViewTreeObserver().removeOnDrawListener(drawListener);
            drawListener = null;
        }
        owner.shown();
        countdown.start();
    }

    /** The timer was changed or closed from outside (CHANGE/CLOSE): remove the window, nothing else. */
    void dismiss() {
        if (ended) return;
        ended = true;
        countdown.abandon();
        remove();
    }

    private void gone(String why) {
        if (ended || !countdown.running()) return; // before the first frame the service's watchdog decides
        Log.w(TAG, "countdown window " + why + " before 0");
        cancelClosed();
    }

    /** Fail closed: nothing is switched off; row 0 first, then the timer is closed. */
    private void cancelClosed() {
        if (ended) return;
        ended = true;
        countdown.abandon();
        main.removeCallbacks(step);
        if (armed == null) store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0");
        Log.i(TAG, "countdown cancelled");
        remove();
        owner.closeTimer();
    }

    private void remove() {
        main.removeCallbacks(step);
        View r = root;
        root = null;
        if (r != null && wm != null) {
            try {
                wm.removeViewImmediate(r);
            } catch (RuntimeException e) {
                Log.w(TAG, "countdown window remove: " + e);
            }
            PrismApp.overAll(context, false);    // the Prism panel that has the focus shows again
        }
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }

    private int dpi(float v) {
        return Math.round(dp(v));
    }

    private void build(FrameLayout r) {
        r.setBackgroundColor(SCRIM);
        android.widget.LinearLayout card = new android.widget.LinearLayout(context);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(card, 48);
        int pad = Ui.px(context, 48);
        card.setPadding(pad, pad, pad, pad);
        r.addView(card, new FrameLayout.LayoutParams(Ui.px(context, 640), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        RelativeLayout dial = new RelativeLayout(context);
        ring = new Ring(context);
        dial.addView(ring, new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT));
        number = new TextView(context);
        number.setId(View.generateViewId());
        number.setTextColor(Ui.INK_ON);
        Ui.text(number, 84, 300);
        number.setIncludeFontPadding(false);
        number.setText(Integer.toString(seconds));
        RelativeLayout.LayoutParams np = wrap();
        np.addRule(RelativeLayout.CENTER_IN_PARENT);
        dial.addView(number, np);
        TextView s = new TextView(context);
        s.setTextColor(Ui.INK_DIM);
        Ui.text(s, 36, 400);
        s.setText("s");
        RelativeLayout.LayoutParams sp = wrap();
        sp.addRule(RelativeLayout.ALIGN_BASELINE, number.getId());
        sp.addRule(RelativeLayout.END_OF, number.getId());
        dial.addView(s, sp);
        card.addView(dial, new android.widget.LinearLayout.LayoutParams(Ui.px(context, 220), Ui.px(context, 220)));

        TextView text = new TextView(context);
        text.setTextColor(Ui.INK_ON);
        Ui.text(text, 30, 500);
        text.setText(tip);
        text.setGravity(Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams tp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(context, 32);
        card.addView(text, tp);

        TextView cancel = new TextView(context);
        cancel.setTextColor(Ui.buttonInk());
        Ui.text(cancel, 30, 600);
        cancel.setText(button);
        cancel.setGravity(Gravity.CENTER);
        cancel.setFocusable(true);
        cancel.setBackground(Ui.buttonBg(context, Ui.fx(context, 44)));
        cancel.setOnClickListener(v -> countdown.cancel());
        android.widget.LinearLayout.LayoutParams cp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, Ui.px(context, 88));
        cp.topMargin = Ui.px(context, 36);
        card.addView(cancel, cp);
        cancel.requestFocus();
    }

    /** The ring around the number: a white 15 % track and the orange part left of the 10 s, from 12 o'clock. */
    private static final class Ring extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF oval = new android.graphics.RectF();
        private float left = 1f;

        Ring(Context c) {
            super(c);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        }

        void set(float fraction) {
            left = Math.max(0f, Math.min(1f, fraction));
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            float w = getWidth(), h = getHeight(), sw = Ui.fx(getContext(), 10);
            oval.set(sw, sw, w - sw, h - sw);
            paint.setStrokeWidth(sw);
            paint.setColor(0x26FFFFFF);
            cv.drawOval(oval, paint);
            if (left > 0f) {
                paint.setColor(ACCENT);
                cv.drawArc(oval, -90f, 360f * left, false, paint);
            }
        }
    }

    private static RelativeLayout.LayoutParams wrap() {
        return new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
    }

    // ShutdownCountdown.Host
    @Override
    public void show(int left) {
        if (number != null) number.setText(Integer.toString(left));
        if (ring != null) ring.set(left / (float) seconds);
        Log.i(TAG, "countdown " + left);
    }

    @Override
    public void scheduleSecond() {
        main.postDelayed(step, 1000);
    }

    @Override
    public boolean stillArmed() {
        if (armed != null) return armed.getAsBoolean();
        int row = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, GeneralTimerSession.KEY), 0);
        String start = store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY);
        return row != 0 && GeneralTimerSession.valid(row)
                && (countedStart == null ? start == null : countedStart.equals(start));
    }

    @Override
    public void notArmed() {
        Log.i(TAG, "countdown done armed=false");
        ended = true;
        remove();
        owner.ended();
    }

    @Override
    public boolean dryRun() {
        try {
            return "1".equals(Settings.Global.getString(context.getContentResolver(), DRY_RUN_KEY));
        } catch (RuntimeException e) {
            Log.w(TAG, "countdown dry-run flag unreadable, treated as dry run: " + e);
            throw e; // the core fails closed
        }
    }

    @Override
    public void turnOff() {
        ended = true;
        if (armed == null) store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0"); // VAVA: row 0 before anything else
        Log.i(TAG, "countdown done dry_run=false");
        remove();
        PowerCalls.turnOff(context);
        owner.closeTimer();
    }

    @Override
    public void dryRunDone() {
        ended = true;
        if (armed == null) store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0");
        Log.i(TAG, "countdown done dry_run=true");
        remove();
        owner.closeTimer();
    }

    @Override
    public void cancelled() { // Cancel pressed
        cancelClosed();
    }
}
