package org.prism.projector;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;

import org.prism.projector.core.TopMenu;

/**
 * Prism's launcher entry: VAVA's top settings menu (GFSettings MainActivity + MainFragment). A right side panel over
 * the live picture with VAVA's seven icon rows (no title line, no forward chevron, no description box: MainFragment
 * hides the title, shows no forward arrow and its getDescriptionRes is 0): Image, Audio, Network, Bluetooth,
 * Personalization, General, About; then Prism's own eighth row, Toolbox (developer options and network debugging,
 * on every build: user 2026-12-17). Keys as VAVA's: Up/Down move the focus (it stays at the ends); OK opens the row's
 * screen; Right does nothing (VAVA's Right only acts on rows with a forward arrow, and these have none); Left is
 * not consumed (no row to its left, the focus stays); Back closes the menu (VAVA's root Back finishes the app).
 * Nothing is written here. While one of the
 * screens is open this panel is hidden (the screens are translucent overlays) and comes back, with the same row
 * focused, when the screen closes.
 *
 * <p>The row order, icons and screens are {@link TopMenu}'s (positions 0-6 equal VAVA's array_main_menu).
 */
public class MainActivity extends Activity {
    private static final int[] LABEL = {R.string.top_image, R.string.top_audio, R.string.top_network,
        R.string.top_bluetooth, R.string.top_personalization, R.string.top_general, R.string.top_about,
        R.string.top_toolbox};
    private static final int[] ICON = {R.drawable.top_ic_image, R.drawable.top_ic_audio, R.drawable.top_ic_network,
        R.drawable.top_ic_bluetooth, R.drawable.top_ic_personalization, R.drawable.top_ic_general,
        R.drawable.top_ic_about, R.drawable.top_ic_toolbox};
    private static final Class<?>[] SCREEN = {ImageActivity.class, AudioActivity.class, NetworkActivity.class,
        BluetoothActivity.class, PersonalizationActivity.class, GeneralActivity.class, AboutActivity.class,
        ToolboxActivity.class};

    private Ui.Panel panel;
    private MenuGuard menuGuard;        // keeps HardwareGuard's events (temperatures) flowing while the menu is up
    private Ui.ChildCover cover;        // the panel hidden while one of our screens is on top, same row on return

    /**
     * The remote's settings key pressed while this menu or a screen opened from it is on top (the framework's
     * PhoneWindowManager chromaVavaKey; VAVA's FINISH_GFSETTINGS_BROADCAST): the menu closes, with its screens when it
     * is the root of its task. Registered not exported: only Prism itself and the system can send it.
     */
    static final String ACTION_CLOSE = "org.prism.projector.action.CLOSE_SETTINGS";
    private final BroadcastReceiver closeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            close("the settings key");
        }
    };

    /**
     * Back closes the menu as the settings key does. Not super.onBackPressed(): on Android 12+ Back on a task root that
     * is a launcher activity (this one, started by the settings key in its own task) does not finish it, it moves the
     * task to the back (ActivityClientController.onBackPressed; the frameworks patch keeps the old finish only for apps
     * targeting Android 11 or older, and Prism targets 13). That is a task transition: the system plays its own task
     * close animation, which ignores the Overlay theme's windowAnimationStyle @null and flashed over the live picture.
     * Finishing closes the translucent window at once, with no animation, as Back on every screen opened from here does.
     */
    @Override
    public void onBackPressed() {
        close("Back");
    }

    private void close(String why) {
        Log.i(HardwareGuard.TAG, "top menu closed by " + why + ", root=" + isTaskRoot());
        if (isTaskRoot()) {
            finishAndRemoveTask();
        } else {
            finish();
        }
        overridePendingTransition(0, 0);        // no closing animation (the Overlay theme already has none)
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!isTaskRoot()) {
            // Stacked on an old menu task (a launcher's intent differs from the settings key's, so Android adds a new
            // menu on top of the old stack): start fresh in a cleared task instead, so Back never shows stale screens.
            Log.i(HardwareGuard.TAG, "top menu opened on an old task: reopened in a cleared task");
            startActivity(new Intent(getIntent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        panel = Ui.sidePanel(this, 0);
        cover = new Ui.ChildCover(this, panel.root);
        menuGuard = new MenuGuard(this);
        StringBuilder labels = new StringBuilder();
        LinearLayout first = null;
        for (int i = 0; i < TopMenu.COUNT; i++) {
            final int row = i;
            final String label = getString(LABEL[i]);
            LinearLayout r = Ui.iconRow(this, label, ICON[i]);
            r.setOnClickListener(v -> open(row, label));
            panel.list.addView(r);
            if (first == null) first = r;
            labels.append(i == 0 ? "" : "|").append(label);
        }
        first.requestFocus();
        registerReceiver(closeReceiver, new IntentFilter(ACTION_CLOSE), Context.RECEIVER_NOT_EXPORTED);
        // the read-only status line tools/projector-check.sh stage3 top compares with the screen
        Log.i(HardwareGuard.TAG, "top menu opened, " + TopMenu.COUNT + " rows: " + labels);
    }

    private void open(int i, String label) {
        Log.i(HardwareGuard.TAG, "top menu open " + TopMenu.screenName(i) + " (" + label + ")");
        cover.opening();
        try {
            startActivity(new Intent(this, SCREEN[i]));
        } catch (ActivityNotFoundException e) {
            cover.cancel();
            Log.w(HardwareGuard.TAG, "top menu: " + TopMenu.screenName(i) + " is not installed");
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Right: VAVA's acts only on rows with a forward arrow, and these have none. Left is left to the system
        // (the focus stays, as on VAVA's).
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (panel != null) unregisterReceiver(closeReceiver);     // null: finished in onCreate, nothing registered
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        menuGuard.start();
    }

    @Override
    protected void onStop() {
        menuGuard.stop();
        super.onStop();
    }

    @Override
    protected void onPause() {
        super.onPause();
        cover.paused();                 // our screen is translucent: hide the menu behind it
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        cover.windowFocus(hasFocus);    // back from the screen: the menu again, same row, the list where it was
    }
}
