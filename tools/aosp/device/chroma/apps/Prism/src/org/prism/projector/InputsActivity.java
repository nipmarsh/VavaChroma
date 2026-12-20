package org.prism.projector;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.InputBar;
import org.prism.projector.core.InputIds;
import org.prism.projector.core.InputSwitchSession;

import java.util.List;

/**
 * VAVA's input bar (LiveTV InputsPanelActivity), answering the same intent (through the alias .InputsBar, enabled in the manifest; also opened by component): action
 * {@code com.android.tv.action.VIEW_INPUTS} with an int extra {@code showSourceId} (our filter has a priority above
 * LiveTV's). The tiles, names, dots and first focus come from {@link InputBar}; the look is {@link InputsUi}. The window
 * is translucent, not dimmed and has no animation; the bar closes when it stops (VAVA's {@code onStop -> finish}) and on
 * Back.
 *
 * <p>OK on a tile (first press only) asks {@link InputSwitchSession#choose}: SWITCH writes general_last_channel
 * (Settings.Global, one write, undoable) and starts LiveTV's TurnkeyUiMainActivity on the passthrough URI, as VAVA's
 * startLiveTV does; CLOSE_ONLY (the playing input, TV on top) only closes; USB opens the file manager, no write. A
 * request with a valid {@code showSourceId} does the same without showing the bar. States come from
 * {@link TvInputManager} only (a {@code TvInputCallback} while open: a state change moves only that tile's dot).
 *
 * <p>Log lines: {@code inputs bar opened, tiles A|B|..., focus=N}; through the alias {@code .InputsHook} (needs
 * WRITE_SECURE_SETTINGS, i.e. adb shell) {@code am start -n org.prism.projector/.InputsHook --ez status true} logs
 * {@code inputs status NAME=TIFID:STATE ... last=VALUE} and opens nothing; {@code --ei pick N} is OK on tile N;
 * {@code --ez undo true} puts general_last_channel back ({@code inputs undo done ok|error}); a decision logs
 * {@code inputs switch n=N target=TIFID decision=D result=ok|error}.
 *
 * <p>OK on a tile (and {@code pick N}) whose port has no signal and no CEC device decides NO_SIGNAL: nothing is written
 * or started, the bar closes (Android 13 black-screen guard, see InputSwitchSession); {@code pick N --ez force true}
 * switches anyway. A {@code showSourceId} request is not checked (callers send it for inputs that just connected).
 */
public class InputsActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final String EXTRA = "showSourceId";
    private static final String HOOK = "org.prism.projector.InputsHook";

    private static final String TV_PKG = "com.mediatek.wwtv.tvcenter";
    private static final String TV_MAIN = "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity";
    private static final String FILES_PKG = "org.prism.projector";
    private static final String FILES_MAIN = "org.prism.projector.FilesActivity";

    /** The latest session that switched (the process outlives the finished activity), for the hook's undo. */
    private static InputSwitchSession lastSwitch;

    private GeneralStore store;
    private InputSwitchSession session;
    private boolean acted;
    private InputBar bar;
    private InputsUi.Bar ui;
    private TvInputManager tim;
    private TvInputManager.TvInputCallback callback;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        overridePendingTransition(0, 0);
        store = new SettingsStore(getApplicationContext().getContentResolver());
        tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim == null) {                       // no TV input service (as HomeActivity checks): nothing to show
            Log.w(TAG, "inputs: no TvInputManager");
            finish();
            return;
        }
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (tim == null) return;
        handle(intent);
    }

    /** A fresh session per intent (undo only ever reverses the latest one). */
    private void handle(Intent intent) {
        if (viaHook(intent) && intent.getBooleanExtra("status", false)) {
            status();
            finish();
            return;
        }
        if (viaHook(intent) && intent.getBooleanExtra("undo", false)) {
            undo();
            finish();
            return;
        }
        session = new InputSwitchSession(store);        // a new session per intent: undo reverses only the latest
        acted = false;
        session.open();
        if (pickViaHook(intent)) return;
        Object o = sourceExtra(intent);
        InputSwitchSession.Decision d = session.fromExtra(o);
        switch (d) {
            case SHOW_BAR:
                show();
                break;
            default:
                act(o instanceof Integer ? (Integer) o : InputIds.NONE, d);
                break;
        }
    }

    /** Not readable: a value of no known kind, which fromExtra refuses (only an Integer or nothing is accepted). */
    private static final Object UNREADABLE = new Object();

    /**
     * The raw showSourceId extra, read once. This screen is exported without a permission (VIEW_INPUTS), so the
     * Bundle comes from any app: reading it can throw (BadParcelableException, a class we do not have, a bad parcel).
     * Then the request is refused (closes, nothing written), never a crash.
     */
    private static Object sourceExtra(Intent intent) {
        if (intent == null) return null;
        try {
            Bundle x = intent.getExtras();
            return x == null ? null : x.get(EXTRA);
        } catch (RuntimeException e) {
            Log.w(TAG, "inputs: extras unreadable, refused: " + e);
            return UNREADABLE;
        }
    }

    /**
     * Hook extra {@code pick N}: the same path as OK on tile N (needs the alias' permission), with the same no-signal
     * check on freshly read states. {@code --ez force true} skips that check (device tests that reproduce the black
     * screen on purpose).
     */
    private boolean pickViaHook(Intent intent) {
        if (!viaHook(intent) || !intent.hasExtra("pick")) return false;
        int n = intent.getIntExtra("pick", InputIds.NONE);
        boolean noSignal = !intent.getBooleanExtra("force", false) && noSignalNow(n);
        act(n, session.choose(n, tvOnTop(), noSignal));
        return true;
    }

    /** InputBar.noSignal on states read now (the bar is not shown for a hook pick); an unreadable list counts as no. */
    private boolean noSignalNow(int n) {
        try {
            fill();                         // the list as it is now (a CEC device may have registered since)
            return bar.noSignal(n);
        } catch (RuntimeException e) {
            Log.w(TAG, "inputs noSignal: " + e);
            return false;
        }
    }

    /**
     * Carries out a decision once: SWITCH starts LiveTV on the passthrough URI of the input (general_last_channel was
     * written by the session first), CLOSE_ONLY and REFUSED only close, OPEN_FILES starts the file manager (no write).
     */
    private void act(int n, InputSwitchSession.Decision d) {
        if (acted) return;      // a second press or request while the first is going out: nothing more
        acted = true;
        String target = session.target();
        boolean ok = d != InputSwitchSession.Decision.REFUSED;
        try {
            if (d == InputSwitchSession.Decision.SWITCH) {
                lastSwitch = session;
                startActivity(new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(target))
                        .setClassName(TV_PKG, TV_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (d == InputSwitchSession.Decision.OPEN_FILES) {
                startActivity(new Intent().setClassName(FILES_PKG, FILES_MAIN));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "inputs start failed: " + e);
            ok = false;
            if (d == InputSwitchSession.Decision.SWITCH) {
                Log.w(TAG, "inputs undo after failed start " + (session.undo() ? "ok" : "error"));
            }
        }
        Log.i(TAG, "inputs switch n=" + n + " target=" + target + " decision=" + d + " result=" + (ok ? "ok" : "error"));
        finish();
    }

    /** Hook {@code undo true}: puts back general_last_channel as the latest switch found it (once). */
    private void undo() {
        boolean ok = lastSwitch != null && lastSwitch.undo();
        Log.i(TAG, "inputs undo done " + (ok ? "ok" : "error"));
    }

    /** Is the TV app's task right under ours (our own task skipped)? Anything else, or an error, is no. */
    private boolean tvOnTop() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            for (ActivityManager.RunningTaskInfo t : am.getRunningTasks(3)) {
                ComponentName top = t.topActivity;
                if (t.id == getTaskId() || (top != null && getPackageName().equals(top.getPackageName()))) continue;
                return top != null && top.getPackageName().equals(TV_PKG);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "inputs tvOnTop: " + e);
        }
        return false;
    }

    /** OK on a tile, first press only (a held key repeats with a count above 0 and is dropped). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) && ui != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                for (InputsUi.Tile t : ui.tiles) {
                    if (t.view.hasFocus()) {
                        act(t.number, session.choose(t.number, tvOnTop(), bar != null && bar.noSignal(t.number)));
                        break;
                    }
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        if (i == null) return false;
        ComponentName c = i.getComponent();
        return c != null && HOOK.equals(c.getClassName());
    }

    private int stateOf(String tifId) {
        try {
            return tim.getInputState(tifId);
        } catch (RuntimeException e) {
            return -1;      // not registered (yet): no dot
        }
    }

    /** Tiles from the TV input list: custom labels, CEC devices (inputs whose parent is a port), states. */
    private void fill() {
        bar = new InputBar(true);
        for (int n : InputIds.BAR) bar.setState(InputIds.tifId(n), stateOf(InputIds.tifId(n)));
        List<TvInputInfo> list = tim.getTvInputList();
        for (TvInputInfo info : list) {
            String id = info.getId();
            CharSequence custom = info.loadCustomLabel(this);
            if (InputIds.number(id) != InputIds.NONE) {
                bar.setCustomLabel(id, custom == null ? null : custom.toString());
                continue;
            }
            String parent = info.getParentId();
            if (parent != null && InputIds.number(parent) != InputIds.NONE) {
                CharSequence name = custom != null ? custom : info.loadLabel(this);
                bar.setCecDevice(parent, id, name == null ? null : name.toString(), stateOf(id));
            }
        }
    }

    private void show() {
        if (callback != null) tim.unregisterCallback(callback);     // a second bar request: one callback only
        // Registered before the states are read, so a change in between is not lost (draw() waits for the ui).
        callback = new TvInputManager.TvInputCallback() {
            @Override
            public void onInputStateChanged(String inputId, int state) {
                if (bar != null && ui != null && bar.setState(inputId, state)) draw();
            }

            // A CEC device or port registered after the bar read the list: read it again (see HomeActivity).
            @Override
            public void onInputAdded(String inputId) {
                refill();
            }

            @Override
            public void onInputRemoved(String inputId) {
                refill();
            }

            @Override
            public void onInputUpdated(String inputId) {
                refill();
            }
        };
        tim.registerCallback(callback, new Handler(Looper.getMainLooper()));
        fill();
        List<InputBar.Tile> tiles = bar.tiles();
        int[] numbers = new int[tiles.size()];
        for (int i = 0; i < numbers.length; i++) numbers[i] = tiles.get(i).number;
        ui = InputsUi.bar(this, numbers);
        draw();
        int focus = bar.firstFocus(GeneralStore.intOf(store.get(GeneralStore.GLOBAL, InputSwitchSession.LAST), InputIds.NONE));
        ui.tiles[focus].view.requestFocus();
        StringBuilder names = new StringBuilder();
        for (InputBar.Tile t : tiles) names.append(names.length() == 0 ? "" : "|").append(t.name);
        Log.i(TAG, "inputs bar opened, tiles " + names + ", focus=" + focus);
    }

    private void refill() {
        if (ui == null) return;
        fill();
        draw();
    }

    private void draw() {
        List<InputBar.Tile> tiles = bar.tiles();
        for (int i = 0; i < ui.tiles.length; i++) ui.tiles[i].bind(tiles.get(i).name, tiles.get(i).connected);
    }

    /** The hook's status line: each bar input's own TIF state (USB has none), then general_last_channel. Writes nothing. */
    private void status() {
        StringBuilder s = new StringBuilder("inputs status");
        for (int n : InputIds.BAR) {
            String id = InputIds.tifId(n);
            s.append(' ').append(InputIds.vavaName(n)).append('=').append(id).append(':').append(stateOf(id));
        }
        s.append(" last=").append(store.get(GeneralStore.GLOBAL, InputSwitchSession.LAST));
        Log.i(TAG, s.toString());
    }

    @Override
    protected void onStop() {
        finish();       // VAVA's bar never stays behind another app
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (tim != null && callback != null) tim.unregisterCallback(callback);
        callback = null;
        super.onDestroy();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
