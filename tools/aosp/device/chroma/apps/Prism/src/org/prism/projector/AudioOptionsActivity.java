package org.prism.projector;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import org.prism.projector.core.AudioDeviceSession;
import org.prism.projector.core.AudioModeSession;
import org.prism.projector.core.AudioValueSession;
import org.prism.projector.core.SurroundSession;

/**
 * VAVA's Audio Mode (SoundModelFragment) and Output Device (OutPutDeviceFragment) bottom bars. The check and the
 * focus start on the stored value (an unknown value: no check, focus on the first tile). OK writes the tile's value
 * even when it is the one in use and the bar stays open; Back closes it and writes nothing.
 * <ul>
 * <li>Audio Mode: tiles Standard, Movie, News, Sports, Music; OK puts sound_style (1, 4, 6, 3, 5).</li>
 * <li>Output Device: tiles Built-in Speaker, SPDIF, HDMI ARC, Headphone; OK runs VAVA's setDeviceStateLocked
 * sequence ({@link AudioDeviceSession#okSteps}) on the audio worker.</li>
 * </ul>
 *
 * <p>Test hooks (WRITE_SECURE_SETTINGS holders only): {@code .AudioModeHook --ei style N} / {@code --ez undo true},
 * {@code .AudioDeviceHook --ei device N} / {@code --ez undo true}. The undo puts back the value read on open.
 */
public class AudioOptionsActivity extends Activity implements HardwareGuard.Listener {
    static final String WHICH = "org.prism.projector.audio.which";
    static final int MODE = 0, DEVICE = 1, SURROUND = 2;
    private static final String TAG = HardwareGuard.TAG;
    private static final int U = AudioValueSession.UNREAD;

    private HardwareGuard guard;
    private int which;
    private AudioValueSession session;
    private Ui.Tile[] tiles;
    private int[] values;                  // tile -> stored value
    private boolean loaded, busy, closing;
    private Intent pending;
    private int openSystemAudio = U, openArc = U;      // for the device hook's undo

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        Intent i = getIntent();
        which = whichOf(i);
        int[] labels;
        if (which == MODE) {
            session = new AudioModeSession();
            values = AudioModeSession.values();
            labels = AudioActivity.MODE_LABELS;
        } else if (which == SURROUND) {
            session = new SurroundSession();
            values = SurroundSession.values();
            labels = AudioActivity.SURROUND_LABELS;
        } else {
            session = new AudioDeviceSession();
            values = new int[] {0, 1, 2, 3};
            labels = AudioActivity.DEVICE_LABELS;
        }
        CharSequence[] text = new CharSequence[labels.length];
        for (int k = 0; k < text.length; k++) text[k] = getText(labels[k]);
        tiles = new Ui.Tile[text.length];
        Ui.bottomBar(this, text, tiles);
        for (int k = 0; k < tiles.length; k++) {
            final int v = values[k];
            tiles[k].view.setOnClickListener(x -> choose(v));
        }
        tiles[0].view.requestFocus();
        if (b == null && isHook(i)) pending = i;
        load();
    }

    private static int whichOf(Intent i) {
        if (AudioActivity.viaHook(i, "AudioDeviceHook")) return DEVICE;
        if (AudioActivity.viaHook(i, "AudioModeHook")) return MODE;
        int w = i.getIntExtra(WHICH, MODE);
        return w == DEVICE || w == SURROUND ? w : MODE;
    }

    private String key() {
        return which == MODE ? AudioModeSession.KEY : which == SURROUND ? SurroundSession.KEY : AudioDeviceSession.KEY;
    }

    private boolean isHook(Intent i) {
        return which != SURROUND && AudioActivity.viaHook(i, which == MODE ? "AudioModeHook" : "AudioDeviceHook");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (whichOf(intent) != which) {          // one class, two bars: the other bar is a new screen
            closing = true;
            finish();
            startActivity(intent);
            return;
        }
        setIntent(intent);
        if (!isHook(intent)) return;
        if (!loaded) pending = intent; else hook(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);
    }

    @Override
    protected void onStop() {
        guard.stop(this);
        super.onStop();
        if (!isChangingConfigurations() && !isFinishing()) finish();   // one live instance only, as KeystoneActivity
    }

    private void load() {
        final ContentResolver cr = getContentResolver();
        final int def = which == MODE ? AudioModeSession.DEFAULT
                : which == SURROUND ? SurroundSession.DEFAULT : AudioDeviceSession.DEFAULT;
        if (which == SURROUND) SetupTvService.applySurround(this);      // loads the TV library before the first choice
        AudioActivity.worker().post(() -> {
            int v = AudioActivity.readInt(cr, key(), def);
            int sys = AudioActivity.readInt(cr, AudioDeviceSession.SYSTEM_AUDIO, U);
            int arc = AudioActivity.readInt(cr, AudioDeviceSession.ARC, U);
            AudioActivity.main().post(() -> {
                if (isFinishing()) return;
                session.open(v);
                openSystemAudio = sys;
                openArc = arc;
                loaded = true;
                int tile = tileOf(v);
                showCheck(tile);
                if (tile >= 0) tiles[tile].view.requestFocus();
                Log.i(TAG, "audio " + (which == MODE ? "mode" : which == SURROUND ? "surround" : "device") + " screen opened, " + key() + "=" + v
                        + (which == DEVICE ? " hdmiSystemAudio=" + sys + " hdmiArc=" + arc : ""));
                Intent i = pending;
                pending = null;
                if (i != null) hook(i);
            });
        });
    }

    private int tileOf(int v) {
        for (int k = 0; k < values.length; k++) if (values[k] == v) return k;
        return -1;
    }

    private void showCheck(int tile) {
        for (int k = 0; k < tiles.length; k++) tiles[k].check.setVisibility(k == tile ? View.VISIBLE : View.INVISIBLE);
    }

    private void choose(int v) {
        if (!loaded || busy || closing) return;
        write(v, false);
    }

    private void write(int v, boolean undo) {
        if (!session.accepts(v) && !undo) {
            Log.w(TAG, "write " + key() + "=" + v + " result=refused: not one of VAVA's values");
            return;
        }
        busy = true;
        final Context app = getApplicationContext();
        final int sys = openSystemAudio, arc = openArc;
        AudioActivity.worker().post(() -> {
            if (which != DEVICE) {
                AudioActivity.put(app.getContentResolver(), key(), v);
                if (which == SURROUND) SetupTvService.applySurround(app);
            } else if (AudioDeviceSession.labelIndex(v) == v) {
                Log.i(TAG, "audio device " + v + ": VAVA's setDeviceStateLocked");
                AudioActivity.runDevice(app, AudioDeviceSession.okSteps(v), guard);
            } else {
                AudioActivity.put(app.getContentResolver(), AudioDeviceSession.KEY, v);       // undo of an unknown value
            }
            if (undo && which == DEVICE) {       // the HDMI switches as they were on open
                if (sys != U) AudioActivity.put(app.getContentResolver(), AudioDeviceSession.SYSTEM_AUDIO, sys);
                if (arc != U) AudioActivity.put(app.getContentResolver(), AudioDeviceSession.ARC, arc);
            }
            AudioActivity.main().post(() -> {
                busy = false;
                session.written(v);
                showCheck(tileOf(v));
            });
        });
    }

    private void hook(Intent i) {
        if (i.getBooleanExtra("undo", false)) {
            Integer back = session.undoTarget();
            if (back == null) Log.i(TAG, "write " + key() + " undo: nothing to undo");
            else write(back, true);
            return;
        }
        String extra = which == MODE ? "style" : "device";
        if (i.hasExtra(extra)) write(i.getIntExtra(extra, U), false);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                && event.getRepeatCount() > 0) {
            return true;                // a held OK is one press
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;
        super.onBackPressed();
    }
}
