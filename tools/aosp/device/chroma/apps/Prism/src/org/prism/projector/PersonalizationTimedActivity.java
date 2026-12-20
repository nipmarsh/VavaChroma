package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import org.prism.projector.core.PersonalizationTimedSession;

/**
 * VAVA's Timed Screensaver list (GFSettings custom/TimingScreenSaverFragment): the same right-hand panel with five
 * choices (Close, 1, 2, 5 and 10 minutes), a check mark on the one in use, the focus starting on it. No description box.
 * OK on a choice runs after the row's ripple and writes (see {@link PersonalizationTimedSession}): the choice number,
 * the screen-off time and the screensaver state. Right does nothing (but is consumed), Left nothing, Back closes with
 * no write. Nothing is written on open.
 *
 * <p>Test hook (alias {@code .TimedHook}, WRITE_SECURE_SETTINGS holders only): {@code --ei index 0..4} chooses that
 * entry (refused outside 0..4) without starting the screensavers' own settings screens, {@code --ez undo true} puts
 * back the four raw values read when the screen opened ({@code --ez force true}: writes them even when equal).
 */
public class PersonalizationTimedActivity extends Activity {
    private PersonalizationTimedSession session;
    private PersonalizationSettings.Timed store;
    private PersonalizationUi.Row[] rows;
    private boolean closing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new PersonalizationSettings.Timed(this);
        session = new PersonalizationTimedSession(store);
        Ui.Panel panel = Ui.sidePanel(this, R.string.pers_timed);
        rows = new PersonalizationUi.Row[PersonalizationTimedSession.count()];
        for (int i = 0; i < rows.length; i++) {
            PersonalizationUi.Row r = new PersonalizationUi.Row(this, label(i), false, false, true, false);
            rows[i] = r;
            final int position = i;
            r.setOnClickListener(v -> r.startAnim(() -> choose(position)));
            panel.list.addView(r);
        }
        int index = session.open();                            // reads only
        showCheck(index);
        rows[index].requestFocus();                            // findFocus(index)
        Log.i(PersonalizationSettings.TAG, "timed screensaver screen opened, index=" + session.openIndex()
                + " screen_off_timeout=" + session.openTimeout() + " (no writes on open, as VAVA)");
        if (b == null && viaHook(getIntent())) hook(getIntent());
    }

    private String label(int index) {
        if (index == 0) return getString(R.string.pers_close);
        int m = PersonalizationTimedSession.minutes(index);
        if (m == 1) return getString(R.string.pers_one_minute);       // not "1 minutes" (UI walk N3)
        return String.format(getString(R.string.pers_minutes), String.valueOf(m));
    }

    private void showCheck(int index) {
        for (int i = 0; i < rows.length; i++) rows[i].setChecked(i == index);
    }

    private void choose(int position) {
        if (closing) return;
        session.choose(position);
        showCheck(session.index());
    }

    // -----------------------------------------------------------------------------------------------------------
    // Test hook
    // -----------------------------------------------------------------------------------------------------------

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.TimedHook".equals(i.getComponent().getClassName());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) hook(intent);
    }

    private void hook(Intent i) {
        boolean force = i.getBooleanExtra("force", false);
        if (i.getBooleanExtra("undo", false)) {
            boolean ok = session.undo(force);
            showCheck(session.index());
            Log.i(PersonalizationSettings.TAG, "timed hook undo result=" + (ok ? "ok" : "failed"));
            return;
        }
        if (i.hasExtra("index")) {
            int p = i.getIntExtra("index", -1);
            if (!PersonalizationTimedSession.isValidIndex(p)) {
                Log.w(PersonalizationSettings.TAG, "timed hook index=" + p + " refused: not 0..4");
                return;
            }
            store.launchSettings = false;                       // the hook never opens other apps' screens
            boolean ok;
            try {
                ok = session.choose(p);
            } finally {
                store.launchSettings = true;
            }
            showCheck(session.index());
            Log.i(PersonalizationSettings.TAG, "timed hook index=" + p + " result=" + (ok ? "ok" : "failed"));
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return true;                                        // RightBaseFragment: consumed, no row here has a chevron
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() > 0) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showCheck(session.refresh());
    }
}
