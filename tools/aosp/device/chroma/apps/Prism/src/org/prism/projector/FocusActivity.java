package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import org.prism.projector.core.FocusSession;

/**
 * Electronic focus, as VAVA's screen (GFSettings ElectricFocusFragment): full-screen black with test patterns; each
 * Left/Right key-down (a held key's repeats too) is one motor step, Left = (1,1,1), Right = (1,2,1); the arrow
 * lights while its key is down; Up/Down do nothing; Back just closes and keeps the focus (VAVA sends nothing on
 * open, close or Back). Pacing and counting: {@link FocusSession} (never more calls than VAVA's screen for the
 * same hold); the call itself: {@link HardwareGuard#focusStep}.
 *
 * <p>Test hook, only through the alias .FocusHook (needs WRITE_SECURE_SETTINGS, i.e. adb shell):
 * {@code am start -n org.prism.projector/.FocusHook --ei steps N} (N in -20..20, sent one by one; + = Right) and
 * {@code --ez undo true} (the opposite of the net steps since this screen opened). Log lines:
 * {@code focus screen opened}, {@code focus hook ...}, and the guard's {@code focus step dir=+1|-1 n=N result=...}.
 */
public class FocusActivity extends Activity implements HardwareGuard.Listener {
    private HardwareGuard guard;
    private FocusSession session;
    private Ui.FocusScreen screen;
    private boolean opened;          // the service was there once: keys and hook requests are taken from then on
    private boolean closing;
    private Intent pending;          // a hook intent that came before the screen opened

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        screen = Ui.focusScreen(this, getString(R.string.focus_line));
        session = new FocusSession(SystemClock::uptimeMillis, new FocusSession.Out() {
            @Override
            public void send(int dir, int n, boolean fromHook) {
                guard.focusStepAsync(FocusSession.keyCode(dir), n, r -> session.onResult(r.called, r.ok));
            }

            @Override
            public void log(String line) {
                Log.i(HardwareGuard.TAG, line);
            }
        });
        if (b == null && viaHook(getIntent())) pending = getIntent();     // not again after a re-create
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!viaHook(intent)) return;
        if (opened) hook(intent); else pending = intent;
    }

    @Override
    protected void onStart() {
        super.onStart();
        session.resume();
        guard.start(this);
        if (guard.available()) open();      // else onServiceChanged(true)
    }

    @Override
    protected void onStop() {
        session.stop("screen left");        // nothing more is sent while another window is in front
        screen.left.setSelected(false);
        screen.right.setSelected(false);
        guard.stop(this);
        super.onStop();
        if (!isChangingConfigurations() && !isFinishing()) finish();   // one live instance only, as KeystoneActivity
    }

    @Override
    public void onServiceChanged(boolean available) {
        if (available) open();
    }

    private void open() {
        if (opened || closing) return;
        opened = true;
        Log.i(HardwareGuard.TAG, "focus screen opened");
        Intent i = pending;
        pending = null;
        if (i != null) hook(i);
    }

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.FocusHook".equals(i.getComponent().getClassName());
    }

    /** The test hook. Main thread, after the screen opened. */
    private void hook(Intent i) {
        if (!viaHook(i) || closing) return;
        if (i.getBooleanExtra("undo", false)) {
            session.hookUndo();
        } else if (i.hasExtra("steps")) {
            session.hookSteps(i.getIntExtra("steps", 0));
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? screen.left : screen.right).setSelected(true);
                if (opened && !closing) session.onKeyDown(keyCode, event.getRepeatCount());
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;                // consumed, nothing sent (as VAVA's screen)
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? screen.left : screen.right).setSelected(false);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;                     // Back keeps the focus, as on VAVA's screen: no step, no undo
        session.stop("screen closed");
        super.onBackPressed();
    }
}
