package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.GeneralTimerSession;
import org.prism.projector.core.PowerDial;
import org.prism.projector.core.ShutdownTimer;

/**
 * VAVA's power menu (PowerMenu {@code MainActivity}), drawn by us in Prism's dark glass look ({@link PowerUi}): three tiles, Turn Off (left),
 * Timed Shutdown with its dial (middle) and Turn Off Screen (right), and Cancel Timing under the dial while a timer is
 * set. Started by the framework when the remote's power key is pressed (Task 6); nothing here switches the projector
 * off by itself: Turn Off and Turn Off Screen only call {@link PowerCalls}.
 *
 * <p>As VAVA: Global {@code power_state} = 1 on resume and 0 on pause, on Back and when {@code
 * android.intent.action.CLOSE_SYSTEM_DIALOGS} or {@code mtk.intent.input.source} arrives; on resume the timer service
 * is told 3 (UPDATE) when a timer is set, else 0 (INIT). Turn Off and Turn Off Screen do not close the menu. Timed
 * Shutdown: the dial ({@link PowerDial}, VAVA's key rules: Up/Down step the row whenever the tile has focus, Up goes
 * back one row and wraps 0 to 5); OK with the arrows shown stores {@code general_timing_on_standby} and, above row 0,
 * {@code power_shutdown_timer_start} = now, starts the timer service (CHANGE) and shows the toast "%s Min Turn Off" at
 * the top, then closes; row 0 only closes the timer. The dial shows the running timer (angle, minutes left) from the
 * stored settings, refreshed every 5 s as VAVA's service ticks.
 *
 * <p>Test hook (through the alias {@code .PowerMenuHook}, WRITE_SECURE_SETTINGS holders only; extras are read only
 * when started through it):
 * <ul>
 * <li>{@code read} (boolean): log the state and stay open; writes nothing at all, not even {@code power_state}
 *     (today's framework powers off on a second power press while {@code power_state} is not 0);</li>
 * <li>{@code tile} (int 0 = Turn Off Screen, 1 = Timed Shutdown, 2 = Turn Off): the same path as OK on that tile; 2 is
 *     refused unless {@code confirm_off} is true AND Settings.Global {@code prism_power_off_armed} = "1" (set only by
 *     the stage3 power off script after a typed yes);</li>
 * <li>{@code timer} (int row 0..5) with {@code start_ms} (long, default now): what OK does with that row on the dial;
 *     {@code dry_run} (boolean true): sets Settings.Global {@code prism_power_dry_run} = "1" first (the countdown then
 *     ends without turning off; the test script clears it, nothing here can clear it);</li>
 * <li>{@code cancel} (boolean): Cancel Timing.</li>
 * </ul>
 * Log lines (tag Prism): {@code power menu opened timer=N power_state=1}, {@code power menu closed power_state=0}.
 */
public class PowerMenuActivity extends Activity {
    static final String HOOK = "org.prism.projector.PowerMenuHook";
    static final String POWER_STATE = "power_state";
    static final String ARMED_KEY = "prism_power_off_armed";
    private static final String TAG = HardwareGuard.TAG;
    private static final long REFRESH_MS = ShutdownTimer.TICK_MS;
    /** The dial tile sits 117 dp above the bottom; Cancel Timing 24 dp under it, 46 dp high: 117 - 24 - 46. */
    static final int TILE_BOTTOM_DP = 117, CANCEL_BOTTOM_DP = TILE_BOTTOM_DP - 24 - 46;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SettingsStore store;
    private PowerDial dial;
    private PowerUi.Dial dialView;
    private LinearLayout offTile, timerTile, sleepTile;
    private TextView cancel;
    private boolean readOnly;     // started by the hook with "read": nothing is written
    private boolean registered;
    private int shownAngle;
    private boolean running;      // a timer runs (start time valid): the dial shows minutes left

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshTimer();
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    private final BroadcastReceiver closeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            if (Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(a) || "mtk.intent.input.source".equals(a)) {
                setPowerState(0); // VAVA only writes power_state here
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        SourceStandbyService.dismiss(this);     // a "source went to sleep" warning: the user is there, stay on
        store = new SettingsStore(getContentResolver());
        readOnly = viaHook(getIntent()) && getIntent().getBooleanExtra("read", false);
        hooked = b != null; // not again after a re-create
        dial = new PowerDial(timerRow());

        RelativeLayout root = PowerUi.root(this);
        PowerUi.Dial dv = new PowerUi.Dial(this);
        dialView = dv;
        timerTile = PowerUi.tile(this, getString(R.string.str_timed_shutdown), 130, dv);
        offTile = PowerUi.tile(this, getString(R.string.str_power_off), 116, PowerUi.ring(this, R.drawable.power_ic_off));
        sleepTile = PowerUi.tile(this, getString(R.string.str_sleep), 116, PowerUi.ring(this, R.drawable.power_ic_screen_off));
        timerTile.setId(View.generateViewId());
        offTile.setId(View.generateViewId());
        sleepTile.setId(View.generateViewId());

        RelativeLayout.LayoutParams tp = new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
        // the group sits at the bottom centre on its glass card: the dial tile in the middle, Cancel Timing under it
        tp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        tp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        tp.bottomMargin = PowerUi.dp(this, TILE_BOTTOM_DP);
        tp.setMarginStart(PowerUi.dp(this, 24));
        tp.setMarginEnd(PowerUi.dp(this, 24));
        root.addView(timerTile, tp);
        RelativeLayout.LayoutParams op = new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
        op.addRule(RelativeLayout.ALIGN_TOP, timerTile.getId());
        op.addRule(RelativeLayout.ALIGN_BOTTOM, timerTile.getId());
        op.addRule(RelativeLayout.START_OF, timerTile.getId());
        root.addView(offTile, op);
        RelativeLayout.LayoutParams sp = new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
        sp.addRule(RelativeLayout.ALIGN_TOP, timerTile.getId());
        sp.addRule(RelativeLayout.ALIGN_BOTTOM, timerTile.getId());
        sp.addRule(RelativeLayout.END_OF, timerTile.getId());
        root.addView(sleepTile, sp);
        cancel = PowerUi.button(this, getString(R.string.cancel_timing));
        RelativeLayout.LayoutParams cp = new RelativeLayout.LayoutParams(PowerUi.dp(this, 200), PowerUi.dp(this, 46));
        // 24 dp under the dial tile, placed from the bottom: RelativeLayout's BELOW adds the anchor's own bottom margin
        // (the tile's 117 dp), which put the button, and the glass card aligned to it, below the screen (UI walk S2)
        cp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        cp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        cp.bottomMargin = PowerUi.dp(this, CANCEL_BOTTOM_DP);
        root.addView(cancel, cp);
        PowerUi.card(root, offTile, sleepTile, timerTile, cancel);
        setContentView(root);

        offTile.setOnFocusChangeListener((v, has) -> PowerUi.tileFocus(v, has));
        sleepTile.setOnFocusChangeListener((v, has) -> PowerUi.tileFocus(v, has));
        timerTile.setOnFocusChangeListener((v, has) -> timerFocus(has));
        cancel.setOnFocusChangeListener((v, has) -> PowerUi.cancelFocus(cancel, timerTile, has));
        offTile.setOnClickListener(v -> tileOff());
        sleepTile.setOnClickListener(v -> tileScreenOff());
        timerTile.setOnClickListener(v -> tileTimer());
        cancel.setOnClickListener(v -> cancelTiming());
        // VAVA's first focus is Turn Off (the first focusable view of its layout). Here the timer tile comes first in
        // the view tree (the tiles are placed around it), so the default would be Timed Shutdown, or Cancel Timing
        // when a timer runs: Turn Off is asked for explicitly.
        offTile.requestFocus();

        registerClose();
        updateUi();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        hooked = true;
        boolean was = readOnly;
        readOnly = viaHook(intent) && intent.getBooleanExtra("read", false);
        if (was && !readOnly) markOpen(); // the read-only open did not write power_state (once: markOpen dedupes)
        hook(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        markOpen();
        updateUi();
        if (viaHook(getIntent()) && !hooked) {
            hooked = true;
            hook(getIntent());
        }
        handler.removeCallbacks(refresh);
        handler.post(refresh);
        if (timerTile.isFocused()) timerFocus(true); // as VAVA: a set timer sends the focus to Cancel Timing
    }

    private boolean hooked;
    private int openMode; // 0 not open, 1 read-only open logged, 2 real open written (power_state=1)

    /** Opens the books once per open: the read-only or the real one; a second call in the same mode does nothing. */
    private void markOpen() {
        int want = readOnly ? 1 : 2;
        if (openMode == want) return;
        openMode = want;
        int row = timerRow();
        if (readOnly) {
            Log.i(TAG, "power menu opened read-only timer=" + row + " power_state=" + globalInt(POWER_STATE, 0)
                    + " (nothing written)");
            return;
        }
        setPowerState(1);
        ShutdownTimerService.send(this, row != 0 ? ShutdownTimer.UPDATE : ShutdownTimer.INIT);
        Log.i(TAG, "power menu opened timer=" + row + " power_state=1");
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        if (readOnly) {
            Log.i(TAG, "power menu closed read-only (power_state untouched)");
        } else {
            setPowerState(0);
            Log.i(TAG, "power menu closed power_state=0");
        }
        openMode = 0;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (registered) {
            registered = false;
            try {
                unregisterReceiver(closeReceiver);
            } catch (RuntimeException e) {
                Log.w(TAG, "power menu receiver: " + e);
            }
        }
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (dial.focused()) {
                dial.key(keyCode);
                showDialText();
                return true;
            }
        } else if (keyCode == KeyEvent.KEYCODE_BACK) {
            int r = dial.back(cancel.isFocused(), timerRow() != 0);
            if (r == PowerDial.FOCUS_CANCEL) {
                cancel.setFocusable(true);
                cancel.requestFocus();
                return true;
            }
            cancel.setFocusable(false);
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---- tiles -------------------------------------------------------------------------------------------------

    private void tileOff() {
        Log.i(TAG, "power menu tile Turn Off");
        PowerCalls.turnOff(this); // the menu stays open: the shutdown ends it
    }

    private void tileScreenOff() {
        Log.i(TAG, "power menu tile Turn Off Screen");
        PowerCalls.screenOff(this); // the menu stays open behind the dark screen, as VAVA's
    }

    /** OK on Timed Shutdown (VAVA onClick): arrows shown = start the chosen row; hidden = show them. */
    private void tileTimer() {
        int r = dial.ok();
        if (r == PowerDial.ENTER) {
            dialView.showArrow();
        } else if (r == PowerDial.CLOSE_TIMER) {
            stopTimer(false, false);
            dialView.hideArrow();
        } else {
            startTimer(dial.position(), System.currentTimeMillis(), false);
        }
    }

    /** VAVA ShutdownTimerView.startTimer for a row above 0, then the toast and close. */
    private void startTimer(int row, long startMs, boolean fromHook) {
        if (!fromHook) clearStaleDryRun(); // a real timer is never silently dry because a test script died
        store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, Integer.toString(row));
        store.put(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY, Long.toString(startMs));
        ShutdownTimerService.send(this, ShutdownTimer.CHANGE);
        Log.i(TAG, "power menu timer set row=" + row + " start=" + startMs);
        PowerUi.toast(getApplicationContext(), String.format(getString(R.string.str_timer_tip),
                GeneralTimerSession.MINUTES[row]));
        finish();
    }

    /** A timer started from the real UI clears a left-over dry-run flag first (logged when it was set). */
    private void clearStaleDryRun() {
        String dry = store.get(GeneralStore.GLOBAL, ShutdownCountdownOverlay.DRY_RUN_KEY);
        boolean cleared = dry == null || store.put(GeneralStore.GLOBAL, ShutdownCountdownOverlay.DRY_RUN_KEY, "0");
        if ("1".equals(dry)) {
            if (cleared) Log.w(TAG, "power menu: stale prism_power_dry_run=1 cleared before a real timer start");
            else Log.e(TAG, "power menu: stale prism_power_dry_run=1 clear failed before a real timer start");
        }
    }

    /** Row 0 (OK on Close, hook timer=0) and Cancel Timing: row 0 stored, the service told CLOSE, the dial back to Close. */
    private void stopTimer(boolean fromCancel, boolean resetDial) {
        store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0");
        ShutdownTimerService.send(this, ShutdownTimer.CLOSE);
        Log.i(TAG, "power menu timer closed" + (fromCancel ? " (Cancel Timing)" : ""));
        running = false;
        shownAngle = 0;
        dialView.ring.setSweep(0);
        if (resetDial) {
            dial = new PowerDial(0);
            if (timerTile.isFocused()) {
                dial.focus(true, false);
                dialView.showArrow();
            }
        }
        if (fromCancel) dialView.clock.setVisibility(View.INVISIBLE); // VAVA swaps in ic_powering (a blank mark)
        showDialText();
    }

    private void cancelTiming() {
        cancel.setVisibility(View.INVISIBLE);
        boolean had = cancel.isFocused();
        cancel.setFocusable(false);
        stopTimer(true, true);
        if (had) offTile.requestFocus();
    }

    /** VAVA onFocusChange for the Timed Shutdown tile, after the common scale/alpha part. */
    private void timerFocus(boolean has) {
        PowerUi.tileFocus(timerTile, has);
        boolean set = timerRow() != 0;
        dial.focus(has, set);
        if (!has) {
            dialView.hideArrow();
        } else if (set) {
            dialView.hideArrow();
            cancel.setFocusable(true);
            cancel.requestFocus();
        } else {
            dialView.showArrow();
        }
    }

    // ---- timer display -----------------------------------------------------------------------------------------

    private int timerRow() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, GeneralTimerSession.KEY), 0);
    }

    /** VAVA updateUI: Cancel Timing is shown while a timer is set; the dial hides its arrows then. */
    private void updateUi() {
        boolean set = timerRow() != 0;
        if (set) {
            dialView.hideArrow();
            cancel.setVisibility(View.VISIBLE);
        } else {
            cancel.setVisibility(View.INVISIBLE);
            cancel.setFocusable(false);
        }
        refreshTimer();
    }

    /** The running timer from the stored settings (what VAVA's service pushes every 5 s). */
    private void refreshTimer() {
        int row = timerRow();
        long start = longOf(store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY));
        if (row > 0 && GeneralTimerSession.valid(row)) {
            long timer = GeneralTimerSession.TIMEOUT_MS[row];
            long passed = System.currentTimeMillis() - start;
            if (start > 0 && passed >= 0 && passed <= timer) {
                running = true;
                shownAngle = (int) (passed * 360 / timer);
                dialView.ring.setSweep(shownAngle);
                dialView.clock.setVisibility(View.VISIBLE);
                dialView.text.setText(String.format(getString(R.string.str_min_tip),
                        Long.toString((timer - passed) / 1000 / 60 + 1)));
                dialView.hideArrow(); // VAVA updateTimer hides the arrows
                cancel.setVisibility(View.VISIBLE);
                return;
            }
        }
        boolean was = running;
        running = false;
        shownAngle = 0;
        dialView.ring.setSweep(0);
        if (row == 0 && was) { // the service closed it, or it ran out: back to Close
            cancel.setVisibility(View.INVISIBLE);
            cancel.setFocusable(false);
        }
        if (!dial.focused()) { // never overwrite a choice being made
            dial = new PowerDial(row);
            showDialText();
        }
    }

    private static long longOf(String v) {
        try {
            return v == null ? 0 : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The dial text while choosing: "Off" (the word of General > Shutdown timer, UI walk S3) or the row's own minutes ("15"); VAVA's array_shutdown_timer_menu. */
    private void showDialText() {
        int p = dial.position();
        dialView.text.setText(p == 0 ? getString(R.string.general_close) : GeneralTimerSession.MINUTES[p]);
    }

    // ---- state -------------------------------------------------------------------------------------------------

    private int globalInt(String key, int def) {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, key), def);
    }

    private void setPowerState(int v) {
        if (readOnly) return;
        try {
            Settings.Global.putInt(getContentResolver(), POWER_STATE, v);
        } catch (RuntimeException e) {
            Log.w(TAG, "power_state=" + v + " not written: " + e);
        }
    }

    private void registerClose() {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        f.addAction("mtk.intent.input.source");
        try {
            registerReceiver(closeReceiver, f, Context.RECEIVER_EXPORTED);
            registered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "power menu close receiver: " + e);
        }
    }

    // ---- test hook ---------------------------------------------------------------------------------------------

    /** The gate of everything the hook does that can end in a turn off or a dark screen. */
    private boolean offAllowed(Intent i) {
        return i.getBooleanExtra("confirm_off", false) && "1".equals(store.get(GeneralStore.GLOBAL, ARMED_KEY));
    }

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null && HOOK.equals(i.getComponent().getClassName());
    }

    /** The hook's actions, main thread; the same paths as the keys. Does nothing for the plain screen. */
    private void hook(Intent i) {
        if (!viaHook(i)) return;
        if (i.getBooleanExtra("read", false)) {
            Log.i(TAG, "power menu hook read: power_state=" + globalInt(POWER_STATE, -1) + " timer row=" + timerRow()
                    + " start=" + store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY)
                    + " dry_run=" + store.get(GeneralStore.GLOBAL, ShutdownCountdownOverlay.DRY_RUN_KEY)
                    + " off_armed=" + store.get(GeneralStore.GLOBAL, ARMED_KEY));
            return;
        }
        if (i.getBooleanExtra("dry_run", false)) {
            store.put(GeneralStore.GLOBAL, ShutdownCountdownOverlay.DRY_RUN_KEY, "1");
            Log.i(TAG, "power menu hook dry_run=1 (prism_power_dry_run set)");
        }
        if (i.hasExtra("cancel") && i.getBooleanExtra("cancel", false)) {
            Log.i(TAG, "power menu hook cancel");
            cancelTiming();
            return;
        }
        if (i.hasExtra("timer")) {
            int row = i.getIntExtra("timer", -1);
            if (!GeneralTimerSession.valid(row)) {
                Log.w(TAG, "power menu hook timer=" + row + " refused: not a row 0..5");
            } else if (row == 0) {
                Log.i(TAG, "power menu hook timer=0");
                stopTimer(false, true);
            } else {
                // A started timer ends in a real turn off: only as a dry run, or armed and confirmed like Turn Off.
                boolean dry = i.getBooleanExtra("dry_run", false);
                if (dry || offAllowed(i)) {
                    long start = i.getLongExtra("start_ms", System.currentTimeMillis());
                    Log.i(TAG, "power menu hook timer=" + row + " start_ms=" + start + (dry ? " dry_run" : " armed"));
                    startTimer(row, start, true);
                } else {
                    Log.w(TAG, "power menu hook timer=" + row + " refused: needs dry_run=true, or confirm_off=true and "
                            + ARMED_KEY + "=1");
                }
            }
            return;
        }
        if (i.hasExtra("tile")) {
            int t = i.getIntExtra("tile", -1);
            Log.i(TAG, "power menu hook tile=" + t);
            if (t == 0 || t == 2) {
                // Turn Off Screen leaves a dark screen with power_state=1: as risky as Turn Off, same gate
                if (offAllowed(i)) {
                    if (t == 0) tileScreenOff(); else tileOff();
                } else {
                    Log.w(TAG, "power menu hook tile=" + t + " refused: confirm_off=" + i.getBooleanExtra("confirm_off", false)
                            + " " + ARMED_KEY + "=" + store.get(GeneralStore.GLOBAL, ARMED_KEY));
                }
            } else if (t == 1) {
                if (timerRow() != 0 || dial.position() != 0) {
                    Log.w(TAG, "power menu hook tile=1 refused: a timer is set");
                } else {
                    tileTimer(); // row 0: only shows the arrows or closes
                }
            } else {
                Log.w(TAG, "power menu hook tile=" + t + " refused: not a tile 0..2");
            }
        }
    }
}
