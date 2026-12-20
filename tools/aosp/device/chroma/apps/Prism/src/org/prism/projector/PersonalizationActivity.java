package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import org.prism.projector.core.PersonalizationKeyToneSession;
import org.prism.projector.core.PersonalizationTimedSession;

/**
 * VAVA's Personalization menu (GFSettings custom/CustomFragment): a right-hand panel over the live picture with four
 * rows, in VAVA's order: Screensaver (chevron), Timed Screensaver (value and chevron), Key Tone (switch) and
 * amazon alexa (chevron; launches another app). No description box (VAVA's getDescriptionRes is 0 here).
 *
 * <p>Keys as in VAVA: Up/Down move the focus; OK on a row runs it after the row's ripple; Right does the same at once
 * on a row that has a chevron and nothing on Key Tone (and is always consumed); Left does nothing; Back closes with
 * no write. Nothing is written when the screen opens or closes. While one of its screens is open the panel is hidden
 * behind it and comes back, refreshed, when that screen closes.
 *
 * <p>The amazon alexa row starts {@code Intent(com.zeasn.avscore.action.AVS_SETTING)} exactly as VAVA does. VAVA shows
 * the row always and toasts "App not installed" when starting fails; we show it only when some activity answers that
 * action ({@link #HIDE_ALEXA_WHEN_MISSING}, the user's rule) and keep VAVA's toast for a failed start.
 *
 * <p>Test hook (tools/projector-check.sh stage3 personalization, alias {@code .KeyToneHook}, WRITE_SECURE_SETTINGS
 * holders only): {@code --ei keytone 0|1} sets the key tone, {@code --ez undo true} puts back the value read when the
 * screen opened (writes only if it differs; {@code --ez force true} writes anyway).
 */
public class PersonalizationActivity extends Activity {
    /** The user asked for the row to show only when the app exists; VAVA has no such check (it always shows it). */
    static final boolean HIDE_ALEXA_WHEN_MISSING = true;

    private Ui.Panel panel;
    private PersonalizationUi.Row rowSaver, rowTimed, rowTone, rowAlexa, rowHome;
    private PersonalizationKeyToneSession keyTone;
    private PersonalizationTimedSession timed;
    private Ui.ChildCover cover;        // the panel hidden while one of our screens is on top
    private boolean closing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        keyTone = new PersonalizationKeyToneSession(new PersonalizationSettings.KeyTone(this));
        timed = new PersonalizationTimedSession(new PersonalizationSettings.Timed(this));
        panel = Ui.sidePanel(this, R.string.pers_title);
        cover = new Ui.ChildCover(this, panel.root);
        rowSaver = new PersonalizationUi.Row(this, getString(R.string.pers_screensaver), true, false, false, true);
        rowTimed = new PersonalizationUi.Row(this, getString(R.string.pers_timed), true, false, false, true);
        rowTone = new PersonalizationUi.Row(this, getString(R.string.pers_key_tone), true, true, false, false);
        rowAlexa = new PersonalizationUi.Row(this, getString(R.string.pers_alexa), true, false, false, true);
        // The 5th row is not in VAVA's own menu: our compat patch (SettingsHook.addInterfaceItem) adds it last, with the
        // current home screen as value. OK / Right open Prism's Interface screen.
        rowHome = new PersonalizationUi.Row(this, getString(R.string.pers_interface), true, false, false, true);
        PersonalizationUi.Row[] rows = {rowSaver, rowTimed, rowTone, rowAlexa, rowHome};
        for (PersonalizationUi.Row r : rows) panel.list.addView(r);
        rowSaver.setOnClickListener(v -> rowSaver.startAnim(this::openSaver));
        rowTimed.setOnClickListener(v -> rowTimed.startAnim(this::openTimed));
        rowTone.setOnClickListener(v -> rowTone.startAnim(this::flipKeyTone));
        rowAlexa.setOnClickListener(v -> rowAlexa.startAnim(this::launchAlexa));
        rowHome.setOnClickListener(v -> rowHome.startAnim(this::openHomeChoice));

        timed.open();
        keyTone.open();                                          // reads only: VAVA writes nothing on open
        rowTone.sw.setChecked(keyTone.isOn());
        rowTimed.setValue(timedLabel(timed.index()));
        rowHome.setValue(HomeScreens.label(this));
        rowSaver.requestFocus();
        Log.i(PersonalizationSettings.TAG, "personalization screen opened, no writes on open (VAVA writes none)");
        if (b == null && viaHook(getIntent())) hook(getIntent());     // not again after a re-create
    }

    /** The text of the Timed Screensaver value and rows: VAVA formats every choice but Close with "%s minutes". */
    String timedLabel(int index) {
        if (index == 0) return getString(R.string.pers_close);
        int m = PersonalizationTimedSession.minutes(index);
        if (m == 1) return getString(R.string.pers_one_minute);       // not "1 minutes" (UI walk N3)
        return String.format(getString(R.string.pers_minutes), String.valueOf(m));
    }

    private void openSaver() {
        startChild(new Intent(this, PersonalizationScreensaverActivity.class));
    }

    private void openTimed() {
        startChild(new Intent(this, PersonalizationTimedActivity.class));
    }

    private void startChild(Intent i) {
        if (cover.isOpen() || closing) return;
        cover.opening();
        startActivity(i);
    }

    /** OK on Key Tone: the switch animates for 200 ms, then VAVA writes 1 or 0 (every time). */
    private void flipKeyTone() {
        rowTone.sw.toggle(() -> keyTone.set(rowTone.sw.isChecked()));
    }

    /** Opens Prism's own Interface screen (it writes the choice and runs the downloads itself). */
    private void openHomeChoice() {
        startChild(new Intent(this, PersonalizationInterfaceActivity.class));
    }

    /** VAVA's CustomFragment.onChildClick / onRightKeyClick for amazon alexa. */
    private void launchAlexa() {
        try {
            startActivity(new Intent(PersonalizationSettings.AVS_ACTION));
            Log.i(PersonalizationSettings.TAG, "alexa row: started " + PersonalizationSettings.AVS_ACTION);
        } catch (Exception e) {
            Log.w(PersonalizationSettings.TAG, "alexa row: not started: " + e);
            PersonalizationUi.toast(this, getString(R.string.pers_app_not_installed));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        cover.paused();                                          // the child screen covers this one: hide the panel
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        cover.windowFocus(hasFocus);    // the child is gone: the panel again, same row, the list where it was
    }

    @Override
    protected void onResume() {
        super.onResume();
        timed.refresh();
        keyTone.refresh();
        rowTimed.setValue(timedLabel(timed.index()));
        rowHome.setValue(HomeScreens.label(this));
        rowTone.sw.setChecked(keyTone.isOn());
        boolean show = !HIDE_ALEXA_WHEN_MISSING || PersonalizationSettings.alexaPresent(this);
        rowAlexa.setVisibility(show ? View.VISIBLE : View.GONE);
        Log.i(PersonalizationSettings.TAG, PersonalizationSettings.statusLine(this));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Test hook
    // -----------------------------------------------------------------------------------------------------------

    /** True only for an intent that came through the permission-protected alias. */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.KeyToneHook".equals(i.getComponent().getClassName());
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
            boolean ok = keyTone.undo(force);
            rowTone.sw.setChecked(keyTone.isOn());
            Log.i(PersonalizationSettings.TAG, "keytone hook undo result=" + (ok ? "ok" : "failed") + " (value " + (keyTone.isOn() ? 1 : 0) + ")");
            return;
        }
        if (i.hasExtra("keytone")) {
            int v = i.getIntExtra("keytone", -1);
            if (v != 0 && v != 1) {
                Log.w(PersonalizationSettings.TAG, "keytone hook value=" + v + " refused: not 0 or 1");
                return;
            }
            if ((v == 1) == keyTone.isOn() && !force) {
                Log.i(PersonalizationSettings.TAG, "keytone hook value=" + v + " skipped: already in use");
                return;
            }
            boolean ok = keyTone.set(v == 1);
            rowTone.sw.setChecked(keyTone.isOn());
            Log.i(PersonalizationSettings.TAG, "keytone hook value=" + v + " result=" + (ok ? "ok" : "failed"));
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // RightBaseFragment.onKeyDown: Right acts as OK, without the ripple, on a row that shows its chevron; always consumed
            if (event.getRepeatCount() == 0) {
                View f = getCurrentFocus();
                if (f == rowSaver) openSaver();
                else if (f == rowTimed) openTimed();
                else if (f == rowAlexa) launchAlexa();
                else if (f == rowHome) openHomeChoice();
            }
            return true;
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() > 0) {
            return true;                                         // a held OK is one press
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;                                          // Back just closes: nothing is written
        super.onBackPressed();
    }
}
