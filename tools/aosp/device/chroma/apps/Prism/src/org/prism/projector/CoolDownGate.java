package org.prism.projector;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.CoolDown;
import org.prism.projector.core.TemperatureReply;

import java.util.ArrayDeque;

/**
 * The cool-down before the update's and the factory reset's restart ({@link CoolDown} has the rules): the screen
 * that asks the restart calls {@link #run}; the gate decides with SmcService's readings (those of the last seconds
 * count, so the screen keeps the readings coming from {@link #attach}), and
 * <ul>
 * <li>already cool: calls {@code go} at once, no screen, fans untouched;</li>
 * <li>else: the cooling screen (Prism's dark glass, alone on screen: the screen's other views are hidden meanwhile,
 *     one panel at a time; a card with the title, one bar and the current and target temperature, and under it, in the same layer, a banner: a dark
 *     glass pill with {@code cooldown_body}, up for the whole cooling, no timer; no button) with
 *     MonitorService's fans held at {@link CoolDown#FAN_PERCENT} (full speed, user 2026-12-19;
 *     {@link HardwareGuard#holdFansAsync}, again after each reading) and the light dimmed to VAVA's level
 *     {@link org.prism.projector.core.LightDim#LEVEL} when above it ({@link HardwareGuard#dimLightAsync}), then,
 *     once cool or after {@link CoolDown#MAX_MS}, the user's light given back ({@link HardwareGuard#restoreLightAsync})
 *     and only then {@code go} (the update keeps it dimmed instead: {@link #keepDimUntilRestart}). The screen (banner included) stays, at 100 %, and the fans stay held until the
 *     restart (MBOOT sets the fans again at every start); the owner calls {@link #end} when its flow ends without a
 *     restart (refused, failed): the screen and its banner go, the fans are given back (VAVA's curve value) and the
 *     light too if still dimmed.</li>
 * </ul>
 * After {@code go} the owner may say its next step on the same card ({@link #stage}).
 * Back does nothing while the gate runs (the restart is decided; neither flow had a cancel after its
 * confirmation). The screen keeps the display on. Log lines: {@code cooldown <what>}.
 */
final class CoolDownGate implements HardwareGuard.Listener {
    private static final String TAG = HardwareGuard.TAG;
    private static final long TICK_MS = 500;

    private final Activity a;
    private final int title;
    private final HardwareGuard guard;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;
    /** The last readings (time, values), so a projector already cool goes at once. */
    private final ArrayDeque<long[]> recentMs = new ArrayDeque<>();
    private final ArrayDeque<int[]> recent = new ArrayDeque<>();

    private boolean attached, started;
    private CoolDown cd;            // null: no cool-down asked
    private Runnable onScreen, go;
    private boolean gone;           // go was called: the restart is being asked
    private boolean fansHeld;
    private boolean dimmed;         // the light's dim was asked and not given back yet
    private Runnable pendingGo;     // go waiting for the light's restore (null: none, or dropped by destroy)
    private int[] last;
    private FrameLayout layer;
    private FilesActivity.Bar bar;
    private TextView heading;       // the title: the cooling, then what the owner does before the restart (stage)
    private TextView temps;         // current and target temperature, under the bar
    private TextView banner;        // the explanation pill: part of layer, up as long as the cooling screen
    /** The screen's other views, blocked while the cooling screen is up, and what they allowed before. */
    private final java.util.ArrayList<ViewGroup> blocked = new java.util.ArrayList<>();
    private final java.util.ArrayList<Integer> focusBefore = new java.util.ArrayList<>();
    /** The screen's other views, hidden while the cooling screen is up (one panel at a time). */
    private final Ui.Cover cover = new Ui.Cover();
    private long runMs;

    private boolean keepDim;        // the light stays dimmed after go, until the restart

    /**
     * The update: minutes of checks come between the cooling and the restart, so the light stays dimmed through them
     * (user 2026-12-24). The next start gives it back ({@link TimerBootReceiver}); {@link #end} and {@link #destroy}
     * do when there is no restart.
     */
    void keepDimUntilRestart() {
        keepDim = true;
    }

    CoolDownGate(Activity a, int title) {
        this.a = a;
        this.title = title;
        this.guard = HardwareGuard.get(a);
    }

    /** The screen is started (onStart): readings start coming. */
    void attach() {
        started = true;
        if (attached) return;
        attached = true;
        guard.start(this);
    }

    /** The screen is stopped (onStop): readings stop, unless a cool-down runs (it keeps them until it ends). */
    void detach() {
        started = false;
        if (cd == null) unlisten();
    }

    private void unlisten() {
        if (!attached) return;
        attached = false;
        guard.stop(this);
        recent.clear();
        recentMs.clear();
    }

    /** A cool-down was asked and has not ended: the owner refuses a second ask, Back does nothing. */
    boolean running() {
        return cd != null;
    }

    boolean isShowing() {
        return layer != null && layer.getParent() != null;
    }

    /** Back: true (used, nothing happens) while the gate runs. */
    boolean back() {
        return running();
    }

    /**
     * Asks the cool-down; {@code go} runs on the main thread once the restart may go (perhaps at once, before this
     * returns). {@code onScreen} (may be null) runs when the cooling screen appears.
     */
    void run(Runnable onScreen, Runnable go) {
        if (cd != null) return;
        attach();
        long now = SystemClock.elapsedRealtime();
        runMs = now;
        cd = new CoolDown(now);
        this.onScreen = onScreen;
        this.go = go;
        gone = false;
        long[] ts = new long[recentMs.size()];
        int i = 0;
        for (long[] t : recentMs) ts[i++] = t[0];
        i = 0;
        for (int[] t : recent) cd.onReading(t, ts[i++]);
        Log.i(TAG, "cooldown start readings=" + recent.size() + " last=" + TemperatureReply.format(last));
        step(cd.tick(now), now);
    }

    @Override
    public void onTemperatures(int[] values) {
        long now = SystemClock.elapsedRealtime();
        last = values;
        recent.addLast(values.clone());
        recentMs.addLast(new long[] {now});
        while (recent.size() > CoolDown.READINGS) {
            recent.removeFirst();
            recentMs.removeFirst();
        }
        if (cd == null) return;
        // VAVA may have lowered them meanwhile (its level changed); also after go, until the restart
        if (fansHeld) guard.holdFansAsync();
        if (cd.finished()) return;
        step(cd.onReading(values, now), now);
    }

    private void tick() {
        if (cd == null || cd.finished()) return;
        long now = SystemClock.elapsedRealtime();
        step(cd.tick(now), now);
    }

    private void step(CoolDown.Step s, long now) {
        main.removeCallbacks(tick);
        switch (s) {
            case DECIDING:
                main.postDelayed(tick, TICK_MS);
                return;
            case COOLING:
                if (!isShowing()) show();
                if (!fansHeld) {
                    fansHeld = true;
                    guard.holdFansAsync();
                    dimmed = true;
                    guard.dimLightAsync();      // only above level 1; saved first, given back before go
                }
                bar.set(cd.percent(last, now) / 100f);
                showTemps();
                main.postDelayed(tick, TICK_MS);
                return;
            default:
                if (bar != null) bar.set(cd.percent(last, now) / 100f);
                Log.i(TAG, "cooldown " + s.name().toLowerCase(java.util.Locale.ROOT) + " after "
                        + (now - runMs) / 1000 + " s last=" + TemperatureReply.format(last)
                        + (fansHeld ? " fans held until the restart" : ""));
                if (!gone) {
                    gone = true;
                    boolean screen = isShowing() || fansHeld;
                    Runnable g = go;
                    if (!screen) {          // already cool: nothing to keep or give back, a new ask is possible
                        cd = null;
                        go = null;
                        onScreen = null;
                        if (!started) unlisten();
                    }
                    if (dimmed && !keepDim) {
                        // the user's light is written back before the restart is asked
                        dimmed = false;
                        pendingGo = g;
                        guard.restoreLightAsync(() -> {
                            if (pendingGo != g) return;     // the screen was destroyed meanwhile: no restart
                            pendingGo = null;
                            if (g != null) g.run();
                        });
                    } else if (g != null) {
                        g.run();
                    }
                }
        }
    }

    /** The owner's flow ended without a restart (refused, failed): the screen and its banner go, the fans are
     *  given back, and the light if still dimmed. */
    void end() {
        if (cd == null) return;
        Log.i(TAG, "cooldown end" + (fansHeld ? ": fans given back" : "") + (dimmed ? ", light given back" : ""));
        main.removeCallbacks(tick);
        if (fansHeld) guard.releaseFansAsync();
        fansHeld = false;
        if (dimmed) guard.restoreLightAsync(null);
        dimmed = false;
        pendingGo = null;
        cd = null;
        go = null;
        onScreen = null;
        hide();
        if (!started) unlisten();
    }

    /** The owner's screen is destroyed: before {@code go} (or while go still waits for the light's restore: it is
     *  then dropped), as {@link #end}; after it, the restart is on its way and the fans stay held for it. */
    void destroy() {
        if (cd != null && (!gone || pendingGo != null)) {
            end();
        } else {
            main.removeCallbacks(tick);
            if (dimmed) guard.restoreLightAsync(null);      // kept for a restart this screen no longer waits for
            dimmed = false;
            hide();
            cd = null;
        }
        started = false;
        unlisten();
    }

    // ---------------------------------------------------------------------------------------------------------
    // The cooling screen: the glass card of the factory reset's cards, with a title and one bar, and the banner

    private void show() {
        ViewGroup content = a.findViewById(android.R.id.content);
        blocked.clear();
        focusBefore.clear();
        cover.hideChildren(content);        // before the cooling screen is added: it alone shows
        for (int i = 0; i < content.getChildCount(); i++) {
            View v = content.getChildAt(i);
            if (v instanceof ViewGroup) {
                blocked.add((ViewGroup) v);
                focusBefore.add(((ViewGroup) v).getDescendantFocusability());
                ((ViewGroup) v).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
        }
        FrameLayout l = new FrameLayout(a);
        l.setClickable(true);
        l.setFocusable(true);
        l.setFocusableInTouchMode(true);
        l.setBackground(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout p = new LinearLayout(a);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(p, 48);
        int pad = Ui.px(a, 48);
        p.setPadding(pad, pad, pad, pad);
        Ui.noClip(p);
        TextView t = new TextView(a);
        t.setText(title);
        heading = t;
        t.setTextColor(Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        Ui.text(t, 34, 600);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMargins(0, 0, 0, Ui.px(a, 36));
        p.addView(t, tp);
        bar = new FilesActivity.Bar(a);
        p.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(a, 8)));
        temps = new TextView(a);
        temps.setTextColor(Ui.INK_ON);
        temps.setGravity(Gravity.CENTER);
        Ui.text(temps, 26, 500);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.setMargins(0, Ui.px(a, 28), 0, 0);
        p.addView(temps, dp);
        showTemps();
        l.addView(p, new FrameLayout.LayoutParams(Ui.px(a, 720), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        // The banner (user 2026-12-19): why the fans are loud and the picture dim, a toast-like dark glass pill near
        // the bottom, in the same layer (one panel), with no timer: it goes with the layer (hide)
        banner = new TextView(a);
        banner.setText(R.string.cooldown_body);
        banner.setTextColor(Ui.INK_ON);
        banner.setGravity(Gravity.CENTER);
        Ui.text(banner, 26, 500);
        Ui.glass(banner, 40);
        int bh = Ui.px(a, 40), bv = Ui.px(a, 18);
        banner.setPadding(bh, bv, bh, bv);
        banner.setMaxWidth(Ui.px(a, 1400));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bp.bottomMargin = Ui.px(a, 72);
        l.addView(banner, bp);
        content.addView(l, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        layer = l;
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        p.setAlpha(0f);
        p.animate().alpha(1f).setDuration(250).start();
        banner.setAlpha(0f);
        banner.animate().alpha(1f).setDuration(250).start();
        l.requestFocus();
        Log.i(TAG, "cooldown screen last=" + TemperatureReply.format(last));
        Runnable r = onScreen;
        if (r != null) r.run();
    }

    /** The temperature waited for and its target; an unreadable one leaves the last numbers. */
    private void showTemps() {
        int[] t = CoolDown.shown(last);
        if (t != null && temps != null) temps.setText(a.getString(R.string.cooldown_temps, t[0], t[1]));
    }

    /**
     * After {@code go}, while the owner still works before the restart (the update's last check takes minutes): the
     * same card says what happens now, with that step's own bar and no temperature ({@code percent} -1: full bar).
     */
    void stage(CharSequence what, int percent, CharSequence body) {
        if (!gone || !isShowing()) return;
        heading.setText(what);
        bar.set(percent < 0 ? 1f : percent / 100f);
        temps.setVisibility(View.GONE);
        banner.setText(body);
    }

    private void hide() {
        if (layer == null) return;
        if (layer.getParent() != null) ((ViewGroup) layer.getParent()).removeView(layer);
        layer = null;
        bar = null;
        temps = null;
        heading = null;
        banner = null;                      // gone with the layer

        for (int i = 0; i < blocked.size(); i++) blocked.get(i).setDescendantFocusability(focusBefore.get(i));
        blocked.clear();
        focusBefore.clear();
        cover.show();                       // the views hidden by the cooling screen, as they were
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
