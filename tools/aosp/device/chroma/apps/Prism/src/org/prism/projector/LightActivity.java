package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.Toast;

import org.prism.projector.core.LightPlan;
import org.prism.projector.core.LightSession;

/**
 * VAVA's "Light Source Settings" (GFSettings LightSettingFragment) with its two pickers, drawn as VAVA's capture
 * vava-ui/5-light-screen.png (see {@link LightUi}):
 * <ul>
 * <li>row 0 "Light source mode" shows Bright / Standard / Customized; focused, the mode info box shows beside it;
 *     OK opens the mode bar (LSMBottomFragment): OK on a tile sends that mode at once, even the one in use;</li>
 * <li>row 1 "Light source brightness" shows 1..10; focused, "Adjust screen brightness" shows beside it; OK opens the
 *     brightness slider (LightBrightnessFragment): Left/Right move it by one, the value is sent live, at most one
 *     write per 150 ms (customised mode; {@link LightSession}).</li>
 * </ul>
 * Writes go through {@link LightSession} (VAVA's timing, dropped when the heat lock locks) and
 * {@link HardwareGuard#setLight} (Settings keys as VAVA writes them, one LightPresets row). Nothing is written on
 * open: VAVA's light menu stores light_brightness = 10 / 9 for the fixed modes each time it opens, ours only shows
 * the same values. While the heat lock is on, a change is refused; a key press that is refused shows a short toast
 * (design rule), never on open, never for the test hook, a dropped or guard-refused write only logs. A press made
 * while the lock is only starting (no hot reading, not yet 3 cool readings) is held up to 20 s and sent if the lock
 * opens meanwhile ({@link LightSession#START_HOLD_MS}).
 *
 * <p>Start screen: the int extra {@link #START} = {@link #START_MODE_BAR} shows only the mode bar, as VAVA's
 * LightSourceActivity (LSMBottomFragment alone) that the HDMI MENU panel opened (LiveTV, compat/hook-livetv.py);
 * Back closes the activity (after a write still waiting, as Back on the panel). Without the extra: as above.
 *
 * <p>Test hook (tools/projector-check.sh stage3 light, through the alias .LightHook that needs WRITE_SECURE_SETTINGS):
 * {@code --ei model M} is OK on mode tile M (0..2), {@code --ei brightness B} moves the slider to B (1..10, sent
 * at once). Extras of the plain screen are ignored.
 */
public class LightActivity extends Activity implements HardwareGuard.Listener {
    /** Int extra: {@link #START_MODE_BAR} shows only the mode bar; any other value: the Light Source Settings screen. */
    static final String START = "org.prism.projector.light.start";
    static final int START_MODE_BAR = 1;
    private static final long TICK_MS = 50;
    private static final int[] MODES = {R.string.light_mode0, R.string.light_mode1, R.string.light_mode2};

    private HardwareGuard guard;
    private LightSession session;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private LightUi.Panel panel;
    private LightUi.Row modeRow, brightRow;
    private FrameLayout info;
    private LightUi.Description description;
    private LightUi.ModeBar modeBar;
    private final LightUi.Tile[] tiles = new LightUi.Tile[MODES.length];
    private LightUi.SliderBar slider;
    private int model;                  // shown, as VAVA's screen shows it
    private int brightness;             // shown, 1..10
    private boolean settingSlider;      // the code moves the slider: not a user change
    private boolean closing;            // Back on the panel with a write still waiting: finish once it is sent
    private boolean heldByKey;          // the press held by the session came from a key (toast if it is refused)
    private String heldReq;             // and what it was, for the log
    private boolean started;            // between onStart and onStop: the tick runs; stopped, only to finish a write
    private boolean barOnly;            // started on the mode bar alone (START): Back on it closes the activity

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean locked = guard.heatLocked();
            if (session.lock(locked)) {
                Log.w(HardwareGuard.TAG, "light write dropped: heat lock " + guard.heatLockSource());
                showValues();                // what is in use; no toast (no key press was refused)
            }
            boolean wasHolding = session.holding();
            if (session.tick(locked, guard.heatLockStarting())) {
                Log.w(HardwareGuard.TAG, "light write " + heldReq + " result=refused: heat lock " + guard.heatLockSource()
                        + " (held " + LightSession.START_HOLD_MS + " ms)");
                if (heldByKey) refusedToast();
                showValues();
            } else if (wasHolding && !session.holding()) {
                Log.i(HardwareGuard.TAG, "light press " + heldReq + " released: heat lock open");
            }
            if (closing && session.waiting() == 0) {
                finish();
                return;
            }
            // Not while another screen covers this one (no 50 ms wake-ups for nothing), except to finish a write
            // still waiting or a press still held (VAVA still sends a slider value after the screen goes away).
            if (started || session.waiting() > 0 || session.holding()) handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        session = new LightSession(SystemClock::elapsedRealtime, this::send);
        root = LightUi.root(this);
        panel = LightUi.panel(root, R.string.light);
        modeRow = LightUi.row(panel, getString(R.string.light_mode));
        brightRow = LightUi.row(panel, getString(R.string.light_brightness));
        info = LightUi.infoBox(root, new CharSequence[] {getString(R.string.light_info),
            getString(R.string.light_info_bright), getString(R.string.light_info_standard), getString(R.string.light_info_custom)});
        description = LightUi.descriptionBox(root);
        description.text.setText(R.string.desc_light_brightness);
        modeBar = LightUi.modeBar(root);
        for (int i = 0; i < MODES.length; i++) {
            final int m = i;
            tiles[i] = LightUi.tile(modeBar, getString(MODES[i]));
            tiles[i].view.setOnClickListener(v -> chooseMode(m, true));
        }
        slider = LightUi.sliderBar(root, R.string.light_slider);
        slider.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!settingSlider) slide(p + 1, true);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });

        modeRow.view.setOnFocusChangeListener((v, has) -> {
            LightUi.focusLook(modeRow, has);
            if (has) besideRow(modeRow, info, description.view);
        });
        brightRow.view.setOnFocusChangeListener((v, has) -> {
            LightUi.focusLook(brightRow, has);
            if (has) besideRow(brightRow, description.view, info);
        });
        modeRow.view.setOnClickListener(v -> openModeBar());
        brightRow.view.setOnClickListener(v -> openSlider());

        readStored();
        int[] s = guard.readLight();
        Log.i(HardwareGuard.TAG, "light screen opened, model " + model + " brightness " + brightness
                + " settings=light_model=" + s[0] + ",light_brightness=" + s[1] + ",light_brightness_customer=" + s[2]);
        modeRow.view.requestFocus();
        if (barOnly(getIntent())) openBarOnly();
        if (b == null && viaHook(getIntent())) hook(getIntent());     // not again after a re-create
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (barOnly(intent)) openBarOnly();     // opened again from the HDMI MENU panel
        else barOnly = false;                   // opened from our menu: Back on a bar goes back to the panel
        hook(intent);
    }

    private static boolean barOnly(Intent i) {
        return i != null && i.getIntExtra(START, 0) == START_MODE_BAR;
    }

    /** The mode bar alone, nothing under it (VAVA's LightSourceActivity). */
    private void openBarOnly() {
        barOnly = true;
        slider.view.setVisibility(View.GONE);
        openModeBar();
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);
        started = true;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onStop() {
        started = false;                    // the tick ends by itself once nothing is waiting
        guard.stop(this);
        super.onStop();
        // One live instance only (as KeystoneActivity): left = closed, so no instance keeps the values read in
        // onCreate. Through the tick: a write still waiting is sent first, then finish (the Back path's closing).
        if (!isChangingConfigurations() && !isFinishing()) {
            closing = true;
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    /** Settings as VAVA's screens read them (missing model = 1, missing brightness = 9). */
    private void readStored() {
        int[] s = guard.readLight();
        model = LightPlan.shownModel(s[0]);
        brightness = LightPlan.shownBrightness(s[0], s[1], s[2]);
        showValues();
    }

    private void showValues() {
        modeRow.value.setText(MODES[model]);
        brightRow.value.setText(String.valueOf(brightness));
        for (int i = 0; i < tiles.length; i++) tiles[i].check.setVisibility(i == model ? View.VISIBLE : View.INVISIBLE);
        if (slider.view.getVisibility() == View.VISIBLE) {
            settingSlider = true;
            slider.seek.setProgress(brightness - 1);
            settingSlider = false;
            slider.value.setText(String.valueOf(brightness));
        }
    }

    /** Shows {@code box} beside the focused row, at its scaled top (VAVA: getLocationOnScreen of the row). */
    private void besideRow(LightUi.Row row, View box, View other) {
        other.setVisibility(View.INVISIBLE);
        row.view.post(() -> {
            if (row.view.hasFocus() && panel.view.getVisibility() == View.VISIBLE) {
                LightUi.placeAt(box, LightUi.scaledTop(row, root));
            }
        });
    }

    private void showPanel(boolean show) {
        panel.view.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        if (!show) {
            info.setVisibility(View.INVISIBLE);
            description.view.setVisibility(View.INVISIBLE);
        }
    }

    private void openModeBar() {
        showPanel(false);
        modeBar.view.setVisibility(View.VISIBLE);
        tiles[model].view.requestFocus();
    }

    private void openSlider() {
        showPanel(false);
        settingSlider = true;                // VAVA sets the value before its listener: nothing is sent on open
        slider.seek.setProgress(brightness - 1);
        settingSlider = false;
        slider.value.setText(String.valueOf(brightness));
        slider.view.setVisibility(View.VISIBLE);
        slider.seek.requestFocus();
    }

    private boolean closeBar() {
        View row;
        if (modeBar.view.getVisibility() == View.VISIBLE) {
            modeBar.view.setVisibility(View.GONE);
            row = modeRow.view;
        } else if (slider.view.getVisibility() == View.VISIBLE) {
            slider.view.setVisibility(View.GONE);
            row = brightRow.view;
        } else {
            return false;
        }
        showPanel(true);
        row.requestFocus();
        View f = getCurrentFocus();
        if (f == modeRow.view) besideRow(modeRow, info, description.view);
        else if (f == brightRow.view) besideRow(brightRow, description.view, info);
        return true;
    }

    /** OK on mode tile m; {@code key}: from a key (a refusal shows the toast), else the test hook. */
    private void chooseMode(int m, boolean key) {
        if (closing) return;
        boolean locked = guard.heatLocked();
        if (!session.chooseMode(m, locked, locked && guard.heatLockStarting())) {
            Log.w(HardwareGuard.TAG, "light write request=mode:" + m + " result=refused: heat lock " + guard.heatLockSource());
            if (key) refusedToast();
        } else if (session.holding()) {
            held("request=mode:" + m, key);
        }
    }

    /** The slider moved to b; {@code key}: from a key (a refusal shows the toast), else the test hook. */
    private void slide(int b, boolean key) {
        slider.value.setText(String.valueOf(b));
        if (closing) return;
        boolean locked = guard.heatLocked();
        if (!session.slide(b, locked, locked && guard.heatLockStarting())) {
            Log.w(HardwareGuard.TAG, "light write request=slider:" + b + " result=refused: heat lock " + guard.heatLockSource());
            if (key) refusedToast();
            showValues();                    // the slider goes back to the value in use
        } else if (session.holding()) {
            held("request=slider:" + b, key);
        } else {                             // send now, not at the next 50 ms tick (which goes on from here)
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
    }

    private void held(String req, boolean key) {
        heldReq = req;
        heldByKey = key;
        Log.i(HardwareGuard.TAG, "light press " + req + " held: heat lock starting (" + guard.heatLockSource() + ")");
    }

    /** LightSession's sender: one request to the guard (worker), the shown values follow what was stored. */
    private void send(int m, int b) {
        guard.setLightAsync(m, b, r -> {
            if (r.sent) {
                model = r.model;
                brightness = r.brightness;
            }
            if (!isDestroyed()) showValues();       // a refusal by the guard only logs (its line) and shows what is in use
        });
    }

    /** Only for a key press that was refused. */
    private void refusedToast() {
        if (closing || isFinishing()) return;
        Toast.makeText(this, R.string.light_refused, Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                && event.getRepeatCount() > 0) {
            return true;                // a held OK is one press (VAVA's option click is one per press)
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (barOnly && modeBar.view.getVisibility() == View.VISIBLE) {
            modeBar.view.setVisibility(View.GONE);      // the bar was the whole screen: close, as below
        } else if (closeBar()) {
            return;
        }
        if (closing) return;
        if (session.waiting() > 0) {     // VAVA still sends a slider value after Back: so do we, then close
            closing = true;
            showPanel(false);
            return;
        }
        super.onBackPressed();
    }

    /** True only for an intent that came through the permission-protected alias. */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.LightHook".equals(i.getComponent().getClassName());
    }

    /** The test hook: the same paths as the keys (mode tile OK, slider move). Main thread. */
    private void hook(Intent i) {
        if (!viaHook(i)) return;
        if (i.hasExtra("model")) {
            int m = i.getIntExtra("model", -1);
            if (m < 0 || m >= MODES.length) {
                Log.w(HardwareGuard.TAG, "light write request=mode:" + m + " result=refused: not a light mode");
            } else {
                chooseMode(m, false);
            }
        }
        if (i.hasExtra("brightness")) {
            int b = i.getIntExtra("brightness", -1);
            if (b < LightPlan.MIN || b > LightPlan.MAX) {
                Log.w(HardwareGuard.TAG, "light write request=slider:" + b + " result=refused: not 1..10");
            } else {
                slide(b, false);
            }
        }
    }
}
