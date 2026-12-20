package org.prism.projector;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.prism.projector.core.Toolbox;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Settings &gt; Toolbox, Prism's own eighth top row (spec docs/superpowers/specs/2026-12-17-prism-toolbox-design.md).
 * Release 1.0.0 has two rows; the others of the spec (Android 9 backup, device report, system status, Android
 * settings) come later.
 * <ul>
 * <li>Developer options (value On/Off): off, a confirmation, then Global {@code development_settings_enabled=1} and
 *     Android's developer screen (TvSettings' DevelopmentActivity, else the standard action); on, the screen opens.</li>
 * <li>Network debugging. Release: a switch, off by default and after every restart. Off: the warning confirmation
 *     (Cancel focused), then Global {@code adb_enabled=1}, the request file and the doorbell {@code netadb-on}; the row
 *     reads "On · address:5555" once the port is set and the daemon runs (read every 2 s, 10 s at most, else back to
 *     Off with the failure line). On: off at once, no confirmation. A computer that connects must still be accepted
 *     on the projector's screen (Android's own dialog; {@code ro.adb.secure} is never changed). Test builds: always
 *     on, the row only shows the address, OK does nothing.</li>
 * <li>IP address (user 2026-12-20): read only, every build, debugging on or off: the projector's IPv4 address
 *     (Ethernet first, then Wi-Fi), or "Not connected". OK does nothing.</li>
 * </ul>
 * Keys as the other Settings screens: Up/Down move, OK acts, Right = OK on the chevron row, Left nothing, Back
 * closes a card first, then the screen. A card hides the panel (one panel at a time).
 */
public class ToolboxActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final int DEV = 0, NET = 1, IP = 2;

    private Ui.Panel panel;
    private Ui.ChildCover cover;
    private Ui.Description description;
    private GeneralRows.Row devRow, netRow, ipRow;
    private ImageUi.Confirm confirm;
    private final Ui.Cover confirmCover = new Ui.Cover();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean debuggable, busy;
    private long onSince;
    private int failedText;         // the line in the description box until the focus moves (0: none)

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        debuggable = PrismApp.debuggable();
        panel = Ui.sidePanel(this, R.string.tb_title);
        cover = new Ui.ChildCover(this, panel.root);
        description = Ui.description(panel);

        devRow = GeneralRows.forward(this, getString(R.string.tb_row_developer), "");
        devRow.view.setOnClickListener(v -> devClick());
        devRow.view.setOnFocusChangeListener((v, has) -> focusChanged(v, DEV, has));
        panel.list.addView(devRow.view);

        Toolbox.Net n = netState();
        if (n == Toolbox.Net.TEST) {
            netRow = GeneralRows.forward(this, getString(R.string.tb_row_netadb), "");
            ImageUi.hideChevron(netRow.view);           // shows only: nothing to open
        } else {
            netRow = GeneralRows.toggle(this, getString(R.string.tb_row_netadb), n == Toolbox.Net.ON);
        }
        netRow.view.setOnClickListener(v -> netClick());
        netRow.view.setOnFocusChangeListener((v, has) -> focusChanged(v, NET, has));
        panel.list.addView(netRow.view);

        ipRow = GeneralRows.forward(this, getString(R.string.tb_row_address), "");
        ImageUi.hideChevron(ipRow.view);                // shows only: nothing to open
        ipRow.view.setOnFocusChangeListener((v, has) -> focusChanged(v, IP, has));
        panel.list.addView(ipRow.view);

        refresh();
        devRow.view.requestFocus();
        Log.i(TAG, "toolbox opened build=" + (debuggable ? "test" : "release") + " net=" + n);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // -----------------------------------------------------------------------------------------------------------
    // values

    private boolean devOn() {
        try {
            return Toolbox.devOn(Settings.Global.getInt(getContentResolver(), Toolbox.DEV_KEY, 0));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Toolbox.Net netState() {
        return Toolbox.net(debuggable, SystemProperties.get(Toolbox.PORT_PROP, ""),
                SystemProperties.get(Toolbox.DAEMON_PROP, ""));
    }

    private void refresh() {
        devRow.display.setText(devOn() ? R.string.tb_on : R.string.tb_off);
        Toolbox.Net n = netState();
        if (netRow.toggle != null) {
            if (!busy && !netRow.toggle.animating()) netRow.toggle.set(n == Toolbox.Net.ON);
        } else {
            String a = Toolbox.address(address());
            netRow.display.setText(a == null ? getString(R.string.tb_on) : getString(R.string.tb_on_address, a));
        }
        String ip = Toolbox.shownIp(address());
        ipRow.display.setText(ip == null ? getString(R.string.tb_no_address) : ip);
    }

    /** The projector's IPv4 address (Ethernet first, then Wi-Fi), or null. */
    private static String address() {
        List<String[]> l = new ArrayList<>();
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp() || i.isLoopback()) continue;
                for (InetAddress a : Collections.list(i.getInetAddresses())) {
                    if (a instanceof Inet4Address) l.add(new String[] {i.getName(), a.getHostAddress()});
                }
            }
        } catch (Exception e) {
            return null;
        }
        return Toolbox.pickAddress(l);
    }

    private void focusChanged(View row, int which, boolean has) {
        if (!has) return;
        if (failedText != 0 && which == NET) {
            description.focus(row, failedText);
            return;
        }
        failedText = 0;
        if (which == DEV) description.focus(row, R.string.tb_desc_developer);
        else if (which == IP) description.focus(row, R.string.tb_desc_address);
        else description.focus(row, debuggable ? R.string.tb_desc_netadb_test : R.string.tb_desc_netadb);
    }

    /** A failure line in the description box of {@code row}, until the focus moves to the other row. */
    private void fail(GeneralRows.Row row, int text) {
        failedText = text;
        if (row.view.isFocused()) description.focus(row.view, text);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Developer options

    private void devClick() {
        if (confirm != null) return;
        if (Toolbox.devClick(devOn()) == Toolbox.DevAction.OPEN) {
            openDeveloper();
            return;
        }
        openConfirm(R.string.tb_developer_confirm, () -> {
            try {
                Settings.Global.putInt(getContentResolver(), Toolbox.DEV_KEY, 1);
                Log.i(TAG, "toolbox write developer options on");
            } catch (RuntimeException e) {
                Log.w(TAG, "toolbox developer options not written: " + e);
                fail(devRow, R.string.tb_open_failed);
                return;
            }
            refresh();
            openDeveloper();
        });
    }

    private void openDeveloper() {
        Intent[] tries = {
            new Intent().setComponent(new ComponentName("com.android.tv.settings",
                    "com.android.tv.settings.system.development.DevelopmentActivity")),
            new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        };
        for (Intent i : tries) {
            if (i.resolveActivity(getPackageManager()) == null) continue;
            cover.opening();
            try {
                startActivity(i);
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                cover.cancel();
            }
        }
        Log.w(TAG, "toolbox developer screen not found");
        fail(devRow, R.string.tb_open_failed);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Network debugging (release builds)

    private void netClick() {
        if (confirm != null || netRow.toggle == null) return;
        switch (Toolbox.netClick(netState(), busy || netRow.toggle.animating())) {
            case CONFIRM_ON:
                openConfirm(R.string.tb_netadb_confirm, this::netOn);
                break;
            case TURN_OFF:
                netOff();
                break;
            default:
                break;
        }
    }

    private void netOn() {
        failedText = 0;
        busy = true;
        netRow.toggle.toggle(() -> { });
        boolean asked;
        try {
            Settings.Global.putInt(getContentResolver(), Toolbox.ADB_KEY, 1);
            asked = request(Toolbox.NETADB_ON);
        } catch (RuntimeException e) {
            Log.w(TAG, "toolbox network debugging: " + e);
            asked = false;
        }
        Log.i(TAG, "toolbox write network debugging on requested=" + asked);
        if (!asked) {
            netFailed();
            return;
        }
        onSince = SystemClock.elapsedRealtime();
        main.postDelayed(poll, Toolbox.POLL_MS);
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            switch (Toolbox.afterOn(netState(), SystemClock.elapsedRealtime() - onSince)) {
                case ON:
                    busy = false;
                    netRow.toggle.set(true);
                    Log.i(TAG, "toolbox network debugging on");
                    break;
                case FAILED:
                    netFailed();
                    break;
                default:
                    main.postDelayed(this, Toolbox.POLL_MS);
                    break;
            }
        }
    };

    /** Not on in time (or not asked): everything back to off, the failure line. */
    private void netFailed() {
        main.removeCallbacks(poll);
        Log.w(TAG, "toolbox network debugging could not be turned on");
        turnOffQuietly();
        busy = false;
        netRow.toggle.set(false);
        fail(netRow, R.string.tb_netadb_failed);
    }

    private void netOff() {
        failedText = 0;
        main.removeCallbacks(poll);
        busy = true;
        netRow.toggle.toggle(() -> {
            busy = false;
            refresh();
        });
        turnOffQuietly();
        Log.i(TAG, "toolbox write network debugging off");
    }

    private void turnOffQuietly() {
        try {
            Settings.Global.putInt(getContentResolver(), Toolbox.ADB_KEY, 0);
        } catch (RuntimeException e) {
            Log.w(TAG, "toolbox network debugging: " + e);
        }
        request(Toolbox.NETADB_OFF);
    }

    /**
     * {@code /data/chroma/tool/in/REQUEST} holding exactly the word (REQUEST.tmp, 0600, sync, rename), then the
     * doorbell back to idle and to the word (a property trigger fires only on a change). False when not written.
     */
    private static boolean request(String word) {
        byte[] b = Toolbox.content(word);
        if (b == null) return false;
        File tmp = new File(Toolbox.DIR, Toolbox.TMP);
        File req = new File(Toolbox.DIR, Toolbox.FILE);
        try {
            tmp.delete();
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                tmp.setReadable(false, false);
                tmp.setWritable(false, false);
                tmp.setReadable(true, true);
                tmp.setWritable(true, true);
                out.write(b);
                out.getFD().sync();
            }
            if (!tmp.renameTo(req)) throw new IOException("rename");
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            Log.w(TAG, "toolbox request file: " + e);
            return false;
        }
        try {
            SystemProperties.set(Toolbox.PROP, Toolbox.IDLE);
            SystemProperties.set(Toolbox.PROP, word);
            return true;
        } catch (RuntimeException e) {
            req.delete();
            Log.w(TAG, "toolbox doorbell: " + e);
            return false;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // the confirmation card: question, the action pill over Cancel; Cancel has the focus (OK alone changes nothing)

    private void openConfirm(int question, Runnable yes) {
        FrameLayout root = panel.root;
        confirmCover.hideChildren(root);        // one panel at a time: the card alone, the focused row remembered
        panel.list.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        confirm = ImageUi.confirm(root, getText(question), getText(R.string.tb_turn_on), getText(R.string.about_cancel));
        confirm.ok.setOnClickListener(v -> {
            closeConfirm();
            yes.run();
        });
        confirm.cancel.setOnClickListener(v -> closeConfirm());
        confirm.cancel.requestFocus();
    }

    private void closeConfirm() {
        if (confirm == null) return;
        panel.root.removeView(confirm.view);
        confirm = null;
        panel.list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        confirmCover.show();
    }

    // -----------------------------------------------------------------------------------------------------------
    // keys and the child screen

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (confirm == null && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && getCurrentFocus() == devRow.view) {
            if (event.getRepeatCount() == 0) devClick();          // Right = OK on the chevron row
            return true;
        }
        if (confirm == null && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;      // Left does nothing
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (confirm != null) {
            closeConfirm();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        cover.paused();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        cover.windowFocus(hasFocus);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(poll);
        super.onDestroy();
    }
}
