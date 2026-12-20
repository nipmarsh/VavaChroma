package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Toast;

import org.prism.projector.core.ProjectionMode;
import org.prism.projector.core.Undo;

/**
 * Projection mode as a bottom bar over the live picture: the four values of VAVA's projection screen. Keys as on
 * VAVA's screen: OK on a mode uses it and keeps it (one write; OK on the mode in use writes nothing), Left/Right only
 * move the focus, Back just closes (no write). Key repeats are ignored, one write at a time (the guard also spaces
 * writes by 1 s). A failed write shows a short toast; the undo is kept for the test hook only.
 *
 * <p>Test hook (tools/projector-check.sh, through the alias .ProjectionHook that needs WRITE_SECURE_SETTINGS): {@code am start -n org.prism.projector/.ProjectionHook --ei mode N}
 * sets mode N (refused and logged when not one of VAVA's four); {@code --ez undo true} puts the recorded mode back.
 */
public class ProjectionActivity extends Activity implements HardwareGuard.Listener {
    private static final int READ_TRIES = 3;      // first read: tries while the service is there, RETRY_MS apart
    private static final int[] LABELS = {R.string.projection_mode0, R.string.projection_mode1,
        R.string.projection_mode2, R.string.projection_mode3};

    private HardwareGuard guard;
    private final Undo<Integer> undo = new Undo<>();
    private final Ui.Tile[] tiles = new Ui.Tile[LABELS.length];
    private int current = -1;            // the mode in use, -1 until read
    private int requested = -1;          // the last mode asked for (or read)
    private boolean busy;
    private int undosInFlight;           // hook undo writes sent and not answered yet
    private boolean closing;
    private Intent pending;              // a test-hook intent waiting for the first read
    private boolean placingFocus;        // focus is being set by the code, not by the user
    private boolean focusMoved;          // the user moved the focus: the first read leaves it where it is
    private int readFailures;            // first reads that came back without a mode (service still there)
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable readAgain = this::readFirst;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        CharSequence[] labels = new CharSequence[LABELS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getText(LABELS[i]);
        Ui.bottomBar(this, labels, tiles);    // bottom bar over the live picture, tiles left to right = values 0..3
        for (int i = 0; i < tiles.length; i++) {
            final int mode = ProjectionMode.values()[i];
            tiles[i].view.setOnClickListener(v -> choose(mode));
        }
        showModes();
        if (b == null && viaHook(getIntent())) pending = getIntent();     // not again after a re-create
        focusTile(0);                   // until the mode in use is read
        for (Ui.Tile t : tiles) {
            t.view.setOnFocusChangeListener((v, has) -> {
                if (has && !placingFocus) focusMoved = true;
            });
        }
    }

    private void focusTile(int i) {
        placingFocus = true;
        tiles[i].view.requestFocus();
        placingFocus = false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!viaHook(intent)) return;
        if (current < 0) pending = intent; else hook(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);
        if (current < 0) {
            readFailures = 0;
            readFirst();
        }
    }

    @Override
    protected void onStop() {
        main.removeCallbacks(readAgain);
        guard.stop(this);
        super.onStop();
    }

    /**
     * The first read. A read without a mode while the service is still there (Settings unreadable, or the service
     * lost between the check and the read) is tried again {@link HardwareGuard#RETRY_MS} later, {@link #READ_TRIES}
     * times in all; until a mode is read OK writes nothing (the mode in use is not known). A lost service is tried
     * again by onServiceChanged(true).
     */
    private void readFirst() {
        if (!guard.available() || current >= 0) return;       // onServiceChanged(true) tries again
        guard.readStatusAsync(false, s -> {
            if (current >= 0 || isDestroyed()) return;
            if (s == null || s.projectionMode < 0) {
                readFailures++;
                boolean again = readFailures < READ_TRIES && !closing;
                Log.w(HardwareGuard.TAG, "projection screen: mode not read (try " + readFailures + "/" + READ_TRIES
                        + (again ? ", again in " + HardwareGuard.RETRY_MS + " ms" : ", giving up: OK writes nothing")
                        + ")");
                main.removeCallbacks(readAgain);
                if (again) main.postDelayed(readAgain, HardwareGuard.RETRY_MS);
                return;
            }
            current = requested = s.projectionMode;      // Settings, as VAVA's screen
            undo.begin(current);
            Log.i(HardwareGuard.TAG, "projection screen opened, mode " + current);
            showModes();
            if (!focusMoved && current < tiles.length) focusTile(current);      // start on the mode in use
            Intent i = pending;
            pending = null;
            if (i != null) hook(i);
        });
    }

    @Override
    public void onServiceChanged(boolean available) {
        if (available && current < 0) {
            readFailures = 0;                // a new connection: the tries start again
            main.removeCallbacks(readAgain);
            readFirst();
        }
    }

    private void showModes() {
        for (int i = 0; i < tiles.length; i++) {
            tiles[i].check.setVisibility(i == current ? View.VISIBLE : View.INVISIBLE);      // the mode in use
        }
    }

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.ProjectionHook".equals(i.getComponent().getClassName());
    }

    /**
     * The test hook. Main thread, after the first read. An undo intent while an undo write is in flight is skipped
     * (logged result=skipped) and commits nothing: the write in flight clears the undo only if it goes through.
     */
    private void hook(Intent i) {
        if (!viaHook(i)) return;
        boolean force = i.getBooleanExtra("force", false);      // write even when equal (the restore must never be skipped)
        if (i.getBooleanExtra("undo", false)) {
            Integer back = undo.peek();       // kept until the write back went through (a failed one can be retried)
            if (undosInFlight > 0) {
                // Checked first: the undo already on its way commits it only if it goes through, so nothing may
                // commit (empty) the undo here; a failed write keeps it for a later undo intent.
                Log.i(HardwareGuard.TAG, "write projection_mode undo result=skipped: an undo to mode " + back
                        + " is in flight");
            } else if (back == null || (back == requested && !force)) {
                undo.commit();
                Log.i(HardwareGuard.TAG, "write projection_mode undo: nothing to undo (mode " + current + ")");
            } else {
                write(back, true, true);
            }
            return;
        }
        if (i.hasExtra("mode")) {
            int mode = i.getIntExtra("mode", -1);
            if (!ProjectionMode.isValid(mode)) {
                Log.w(HardwareGuard.TAG, "write projection_mode=" + mode + " result=refused: not a projection mode");
                return;
            }
            if (mode != requested || force) write(mode, false, false);
            else Log.i(HardwareGuard.TAG, "write projection_mode=" + mode + " result=skipped: already in use");
        }
    }

    private void choose(int mode) {
        if (busy || closing || current < 0) return;
        // OK keeps the mode: nothing for the hook's undo to put back once it is written (a failed write keeps the undo)
        if (mode != current) write(mode, true, false);
        else undo.commit();
    }

    /**
     * One write; {@code commitUndo}: the hook's undo is cleared only when this write went through; {@code isUndo}: the
     * hook's undo write (counted while in flight so a repeated undo intent does not send it twice).
     */
    private void write(int mode, boolean commitUndo, boolean isUndo) {
        if (!ProjectionMode.isValid(mode)) return;
        busy = true;
        requested = mode;
        if (isUndo) undosInFlight++;
        guard.setProjectionModeAsync(mode, r -> {
            busy = false;
            if (isUndo) undosInFlight--;
            // the stored setting is the mode in use, also when it differs from the one asked for (failed write)
            current = ProjectionMode.afterWrite(current, r.setting);
            if (r.ok) {
                if (commitUndo) undo.commit();
            } else {
                requested = current;
                // the reason (r.text, English) is in the guard's log line; the toast is the translated word only
                if (!closing) Toast.makeText(this, R.string.projection_failed, Toast.LENGTH_SHORT).show();
            }
            showModes();
        });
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
        closing = true;                     // Back just closes, as on VAVA's screen: no write
        super.onBackPressed();
    }
}
