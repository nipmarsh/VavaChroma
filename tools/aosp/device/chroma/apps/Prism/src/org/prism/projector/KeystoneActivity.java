package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

import org.prism.projector.core.CommandPacer;
import org.prism.projector.core.KeystoneSession;

/**
 * Keystone correction, as VAVA's screen (GFSettings TCorrectionFragment + TCPresent); the look is
 * {@link KeystoneScreen}, what is sent is {@link KeystoneSession}, the calls are {@link HardwareGuard#setKeystone}.
 * Keys as VAVA's: the screen opens with the top-left point in direction mode (its arrows shown). In direction mode
 * the arrow keys move the point (one call per key, at most one per 100 ms), OK keeps it (SAVE) and leaves direction
 * mode, Back puts the point back (SET + SAVE of the kept values) and leaves direction mode, the screen stays. Outside
 * direction mode the arrows move the focus between the points and the Reset button, OK on a point enters direction
 * mode, OK on Reset resets (enabled only when something is not 0), Back closes. onPause sends VAVA's
 * backToPreviousState (SET, 100 ms, SAVE of the kept values) as VAVA's onPause, but hands both to the guard's serial
 * worker instead of waiting for them on the main thread; onDestroy sends TERMINATE (after them, same worker), as
 * VAVA's onDestroyView.
 *
 * <p>Test hook, needs WRITE_SECURE_SETTINGS (i.e. adb shell). To an open (resumed) screen through the broadcast
 * {@code am broadcast -a org.prism.projector.KEYSTONE_HOOK -p org.prism.projector ...} (result=1 handled, 2 ignored
 * because the screen is closing, 0 no resumed screen): it never pauses the screen, so every pause is a real one and
 * sends VAVA's leave. When no screen is resumed: {@code am start -n org.prism.projector/.KeystoneHook ...} (the alias;
 * it opens or brings the screen first). Extras:
 * {@code --es set "c0,...,c17"} (the 18 coordinates; SET + SAVE), {@code --ei point P --es key up|down|left|right
 * --ei presses N} (OK on point P, N separate presses, OK), {@code --ez reset true} (the Reset button),
 * {@code --ez read true}. Each ends with a read-back and the line {@code keystone hook done op=... readback=...
 * expected=... match=yes|no} (or {@code result=refused: ...}). Other log lines: {@code keystone screen opened,
 * values ...}, {@code keystone write mode=M coordinate=C values=... why=W result=...}, {@code keystone read values=...}.
 */
public class KeystoneActivity extends Activity implements HardwareGuard.Listener {
    private static final String HOOK = "org.prism.projector.KeystoneHook";
    static final String HOOK_ACTION = "org.prism.projector.KEYSTONE_HOOK";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private HardwareGuard guard;
    private KeystoneSession session;
    private KeystoneScreen screen;
    private boolean reading;         // the first read is running
    private boolean closing;
    private int heldKey;             // arrow key down in direction mode (its arrow is blue), 0 = none
    private Intent pending;          // a hook intent that came before the screen opened

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        screen = new KeystoneScreen(this);
        session = new KeystoneSession(SystemClock::uptimeMillis, new KeystoneSession.Out() {
            @Override
            public void send(KeystoneSession.Write w) {
                if (w.mode == KeystoneSession.READ) {
                    guard.readKeystoneAsync(r -> {
                        session.onRead(r.read);
                        render();
                    });
                } else {
                    guard.keystoneAsync(w, r -> {
                        session.onResult(r.ok, r.text);
                        render();
                    });
                }
            }

            @Override
            public void wakeIn(int ms) {
                handler.removeCallbacks(tick);
                handler.postDelayed(tick, ms);
            }

            @Override
            public void log(String line) {
                Log.i(HardwareGuard.TAG, line);
            }
        });
        for (int i = 0; i < screen.points.length; i++) {
            final int p = i;
            screen.points[i].setOnFocusChangeListener((v, has) -> {
                if (has) session.focus(p);
            });
        }
        screen.reset.setOnFocusChangeListener((v, has) -> {
            if (has) session.focus(-1);
        });
        screen.reset.setOnClickListener(v -> {
            if (session.reset()) render();
        });
        screen.show(-1, 0, false);
        if (b == null && viaHook(getIntent())) pending = getIntent();     // not again after a re-create
    }

    private final Runnable tick = () -> session.tick();

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) take(intent);
    }

    /** Hook requests to a resumed screen: a broadcast, so the screen is not paused by them. */
    private final BroadcastReceiver hookReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            setResultCode(take(i) ? 1 : 2);
        }
    };

    /** A hook request (alias or broadcast). False when ignored because the screen is closing. */
    private boolean take(Intent i) {
        if (closing || isFinishing()) {
            session.hookIgnoredClosing(op(i));
            return false;
        }
        if (session.opened()) {
            hook(i);
        } else {
            if (pending != null) {
                Log.w(HardwareGuard.TAG, "keystone hook: waiting request op=" + op(pending)
                        + " replaced by op=" + op(i) + " (screen not open yet)");
            }
            pending = i;
        }
        return true;
    }

    private static String op(Intent i) {
        return i.hasExtra("set") ? "set" : i.hasExtra("point") ? "press" : i.getBooleanExtra("reset", false) ? "reset"
                : i.getBooleanExtra("read", false) ? "read" : "none";
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(hookReceiver, new IntentFilter(HOOK_ACTION), android.Manifest.permission.WRITE_SECURE_SETTINGS,
                null, Context.RECEIVER_EXPORTED);
    }

    /**
     * VAVA's onPause (TCorrectionFragment.smali:971-980): backToPreviousState, SET + SAVE of the kept values. The
     * session plans them as VAVA makes them (pause, SET, 100 ms, SAVE); they are collected here, pauses included,
     * and handed in one go to the guard's serial worker ({@link HardwareGuard#keystoneChainAsync}), which makes them
     * in that order after the calls already queued, stops at the first failure (no SAVE after a failed SET) and keeps
     * the pacer's gap after them. The main thread never waits (VAVA's did; ours would freeze the keys while SmcService
     * is slow). Hook requests never pause this screen (broadcast).
     */
    @Override
    protected void onPause() {
        unregisterReceiver(hookReceiver);
        final List<KeystoneSession.Write> writes = new ArrayList<>();
        final List<Integer> waits = new ArrayList<>();
        final int[] wait = {0};
        session.leave(new KeystoneSession.Blocking() {
            @Override
            public boolean call(KeystoneSession.Write w) {
                writes.add(w);
                waits.add(wait[0]);
                wait[0] = 0;
                return true;             // queued: the worker checks each result and stops at the first failure
            }

            @Override
            public void sleep(int ms) {
                wait[0] += ms;           // made by the worker, before the next call
            }
        });
        if (!writes.isEmpty()) {
            int[] before = new int[waits.size()];
            for (int i = 0; i < before.length; i++) before[i] = waits.get(i);
            guard.keystoneChainAsync(writes, before, CommandPacer.GAP_MS);
        }
        heldKey = 0;
        render();
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);
        if (guard.available()) open();      // else onServiceChanged(true)
    }

    @Override
    protected void onStop() {
        guard.stop(this);
        super.onStop();
        // One live instance only (singleTop + own affinity since the HDMI MENU fix: the menu path and LiveTV's path
        // could each keep one, and a stale one would write its old values on leave/close). onPause has already sent
        // leave with the values read on open; closed here, it never comes back with them. Not on a rotation.
        if (!isChangingConfigurations() && !isFinishing()) finish();
    }

    @Override
    protected void onDestroy() {
        session.close();                    // VAVA's onDestroyView: TERMINATE with the current setting
        super.onDestroy();
    }

    @Override
    public void onServiceChanged(boolean available) {
        if (available) open();
    }

    /** Reads the setting once, then the session sends STARTUP with it and the top-left point is in direction mode. */
    private void open() {
        if (session.opened() || reading || closing) return;
        reading = true;
        guard.readKeystoneAsync(r -> {
            reading = false;
            if (closing || session.opened()) return;
            if (r.read == null) {
                Log.w(HardwareGuard.TAG, "keystone screen: setting not readable (" + r.text + "), nothing sent");
                return;
            }
            session.open(r.read);
            render();
            Intent i = pending;
            pending = null;
            if (i != null) hook(i);
        });
    }

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null && HOOK.equals(i.getComponent().getClassName());
    }

    /** The test hook (alias or broadcast, both need WRITE_SECURE_SETTINGS). Main thread, after the screen opened. */
    private void hook(Intent i) {
        if (closing) {
            session.hookIgnoredClosing(op(i));
            return;
        }
        if (i.hasExtra("set")) {
            session.hookSet(KeystoneSession.parse(i.getStringExtra("set")));
        } else if (i.hasExtra("point")) {
            session.hookPress(i.getIntExtra("point", -1), KeystoneSession.keyCode(i.getStringExtra("key")),
                    i.getIntExtra("presses", 1));
        } else if (i.getBooleanExtra("reset", false)) {
            session.hookReset();
        } else if (i.getBooleanExtra("read", false)) {
            session.hookRead();
        }
        render();
    }

    /** The screen follows the session: direction mark, dashed edges, Reset enabled, focus on the point in direction mode. */
    private void render() {
        boolean dir = session.opened() && session.directionMode();
        screen.show(dir ? session.point() : -1, dir ? heldKey : 0, session.resetEnabled());
        if (dir) {
            View p = screen.points[session.point()];
            if (!p.isFocused()) p.requestFocus();
        }
    }

    private static boolean arrow(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private static boolean okKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER;
    }

    /** Key codes whose key-down this screen took: their key-up is taken too (no click, no Back). */
    private final java.util.Set<Integer> taken = new java.util.HashSet<>();

    /**
     * VAVA's TCorrectionFragment.onKeyDown/onKeyUp, before the views see the key (as VAVA's activity passes keys to
     * the fragment first): only while a point has the focus (on the Reset button keys work as usual).
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        int p = screen.indexOf(getCurrentFocus());
        if (e.getAction() == KeyEvent.ACTION_UP) {
            if (arrow(k)) {
                session.onKeyUp(k);                      // the next press is step 1 again
                if (heldKey != 0) {
                    heldKey = 0;
                    render();
                }
            }
            if (taken.remove(k)) return true;
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN || p < 0 || !session.opened() || closing) return super.dispatchKeyEvent(e);
        if (session.directionMode()) {
            if (arrow(k)) {
                heldKey = k;
                session.onKeyDown(k);                    // one SET, at most one per 100 ms (VAVA's throttle)
            } else if (okKey(k)) {
                session.ok();                            // keep the point (SAVE), leave direction mode
                heldKey = 0;
            } else if (k == KeyEvent.KEYCODE_BACK) {
                session.back();                          // put the point back, leave direction mode; the screen stays
                heldKey = 0;
            } else {
                return super.dispatchKeyEvent(e);
            }
        } else if (okKey(k)) {
            session.enter(p);                            // direction mode on this point; nothing sent
        } else {
            return super.dispatchKeyEvent(e);            // arrows move the focus, Back closes
        }
        taken.add(k);
        render();
        return true;
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;
        super.onBackPressed();
    }
}
