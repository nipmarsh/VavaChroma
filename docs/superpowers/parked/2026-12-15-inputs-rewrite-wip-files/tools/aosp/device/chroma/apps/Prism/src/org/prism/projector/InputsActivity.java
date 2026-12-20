package org.prism.projector;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.InputBar;
import org.prism.projector.core.InputIds;
import org.prism.projector.core.InputSwitchSession;

import java.util.List;

/**
 * VAVA's input bar (LiveTV InputsPanelActivity), answering the same intent (through the alias .InputsBar, disabled until Task 5; for now opened by component): action
 * {@code com.android.tv.action.VIEW_INPUTS} with an int extra {@code showSourceId} (our filter has a priority above
 * LiveTV's). The tiles, names, dots and first focus come from {@link InputBar}; the look is {@link InputsUi}. The window
 * is translucent, not dimmed and has no animation; the bar closes when it stops (VAVA's {@code onStop -> finish}) and on
 * Back.
 *
 * <p>This build is read only: the session gets a store that refuses every write, so a request with an input number is
 * refused and logged (nothing is written or switched) and OK on a tile does nothing. States come from
 * {@link TvInputManager} only ({@code getTvInputList}, {@code getInputState}, a {@code TvInputCallback} while open: a
 * state change moves only that tile's dot).
 *
 * <p>Log lines: {@code inputs bar opened, tiles A|B|..., focus=N}; through the alias {@code .InputsHook} (needs
 * WRITE_SECURE_SETTINGS, i.e. adb shell) {@code am start -n org.prism.projector/.InputsHook --ez status true} logs
 * {@code inputs status NAME=TIFID:STATE ... last=VALUE} and opens nothing.
 */
public class InputsActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final String EXTRA = "showSourceId";
    private static final String HOOK = "org.prism.projector.InputsHook";

    private GeneralStore store;
    private InputSwitchSession session;
    private InputBar bar;
    private InputsUi.Bar ui;
    private TvInputManager tim;
    private TvInputManager.TvInputCallback callback;

    /** Settings through the real tables, but with every write refused: this build only reads. */
    private static final class ReadOnlyStore implements GeneralStore {
        private final GeneralStore real;

        ReadOnlyStore(GeneralStore real) {
            this.real = real;
        }

        @Override
        public String get(String table, String key) {
            return real.get(table, key);
        }

        @Override
        public boolean put(String table, String key, String value) {
            Log.w(TAG, "inputs write " + key + "=" + value + " refused: this build is read only");
            return false;
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        overridePendingTransition(0, 0);
        store = new ReadOnlyStore(new SettingsStore(getContentResolver()));
        session = new InputSwitchSession(store);
        tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    /** A fresh session per intent (undo only ever reverses the latest one). */
    private void handle(Intent intent) {
        if (viaHook(intent) && intent.getBooleanExtra("status", false)) {
            status();
            finish();
            return;
        }
        session.open();
        Bundle x = intent == null ? null : intent.getExtras();
        InputSwitchSession.Decision d = session.fromExtra(x == null ? null : x.get(EXTRA));
        switch (d) {
            case SHOW_BAR:
                show();
                break;
            case SWITCH:
                Log.i(TAG, "inputs switch not enabled yet");
                finish();
                break;
            default:
                Log.w(TAG, "inputs request refused (" + d + "): nothing written, nothing switched");
                finish();
                break;
        }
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
