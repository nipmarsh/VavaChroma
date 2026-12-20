package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * VAVA's About menu (GFSettings AboutFragment): a right side panel with the six rows in VAVA's order. Device Info and
 * Diskinfo have no screen: while one of them has the focus a description box shows left of the panel (the device's name,
 * serial number, software version and MAC addresses; the storage figures with VAVA's disk graphic). The other rows
 * open their screen: Device Name, Software update (VAVA's Check for Updates; ota_title, user 2026-12-17), Disclaimer,
 * Help.
 *
 * <p>Keys as VAVA's: Up/Down move, OK opens (on Device Info and Diskinfo it does nothing), Right does what OK does on
 * the rows that have a forward arrow (all but those two), Left does nothing, Back closes. Opening the screen reads only;
 * it writes nothing. (AboutFragment's row 6 calls factoryReset but the list has no seventh row: it is not built.)
 *
 * <p>Our start-up reading is logged once as {@code about status ...} (no serial number or MAC address in the log).
 * Opened by an explicit intent; the alias {@code .AboutHook} (WRITE_SECURE_SETTINGS holders only) opens the same screen
 * for tools/projector-check.sh.
 */
public class AboutActivity extends Activity {
    private static final int[] LABELS = {R.string.about_row_device_info, R.string.about_row_device_name,
        R.string.ota_title, R.string.about_row_disk, R.string.about_row_disclaimer, R.string.about_row_help};
    private static final Class<?>[] SCREENS = {null, AboutNameActivity.class, AboutUpdateActivity.class, null,
        AboutDisclaimerActivity.class, AboutHelpActivity.class};
    private static final int DEVICE_INFO = 0, DISK_INFO = 3;

    private Ui.Panel panel;
    private final LinearLayout[] rows = new LinearLayout[LABELS.length];
    private LinearLayout infoBox, diskBox;
    private FrameLayout infoWrap;
    private TextView tvName, tvSerial, tvSoftware, tvEthMac, tvMac;
    private TextView tvTotal, tvRemain, tvUsed, tvSystem;
    private AboutUi.Pie pie;
    private Ui.ChildCover cover;        // the panel hidden while one of our screens is on top

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        panel = Ui.sidePanel(this, R.string.about_title);
        cover = new Ui.ChildCover(this, panel.root);
        FrameLayout root = panel.root;
        buildBoxes(root);
        for (int i = 0; i < LABELS.length; i++) {
            final int index = i;
            LinearLayout row = Ui.row(this, getString(LABELS[i]), true);
            if (i == DEVICE_INFO || i == DISK_INFO) {                 // no forward arrow, no screen
                row.getChildAt(row.getChildCount() - 1).setVisibility(View.INVISIBLE);
            }
            row.setOnClickListener(v -> open(index));
            row.setOnFocusChangeListener((v, has) -> focusChanged(v, index, has));
            rows[i] = row;
            panel.list.addView(row);
        }
        rows[0].requestFocus();
        readDevice();
        measureDisk();
        logStatus();
    }

    private void buildBoxes(FrameLayout root) {
        infoBox = AboutUi.box(this);
        int top = Ui.px(this, 50);
        tvName = AboutUi.boxLine(this, infoBox, top, 0);
        tvSerial = AboutUi.boxLine(this, infoBox, top, 0);
        tvSoftware = AboutUi.boxLine(this, infoBox, top, 0);
        tvEthMac = AboutUi.boxLine(this, infoBox, top, 0);
        tvMac = AboutUi.boxLine(this, infoBox, top, top);
        infoWrap = new FrameLayout(this);                           // the box with its side tab at the right edge
        infoWrap.addView(infoBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams tab = new FrameLayout.LayoutParams(Ui.px(this, 14), Ui.px(this, 66),
                Gravity.TOP | Gravity.END);
        tab.topMargin = Ui.px(this, 60);
        infoWrap.addView(AboutUi.sideTab(this), tab);
        infoWrap.setVisibility(View.INVISIBLE);
        infoBox.setVisibility(View.VISIBLE);       // the wrapper hides it
        root.addView(infoWrap, AboutUi.boxParams(this));

        diskBox = AboutUi.box(this);
        tvTotal = AboutUi.boxLine(this, diskBox, Ui.px(this, 50), 0);
        FrameLayout holder = new FrameLayout(this);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(Ui.px(this, 200), Ui.px(this, 200));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.topMargin = Ui.px(this, 86);
        diskBox.addView(holder, hp);
        pie = AboutUi.diskGraphic(this, holder);
        tvRemain = legend(AboutUi.DOT_REMAIN, 30, 0);
        tvUsed = legend(AboutUi.DOT_USED, 10, 0);
        tvSystem = legend(AboutUi.DOT_SYSTEM, 10, 50);
        root.addView(diskBox, AboutUi.boxParams(this));
    }

    /** A legend line: a 7dp dot 15dp in, then the 13sp text 9dp after it. */
    private TextView legend(int dotColor, int top, int bottom) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Ui.px(this, 14), Ui.px(this, 14));
        dp.setMarginStart(Ui.px(this, 30));
        l.addView(AboutUi.dot(this, dotColor), dp);
        TextView t = new TextView(this);
        t.setTextColor(Ui.INK);
        Ui.text(t, 26);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(Ui.px(this, 18));
        tp.setMarginEnd(Ui.px(this, 30));        // as far from the glass edge as the dot is: a long legend wraps there
        l.addView(t, tp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(this, top);
        lp.bottomMargin = Ui.px(this, bottom);
        diskBox.addView(l, lp);
        return t;
    }

    private void readDevice() {
        tvName.setText(getString(R.string.about_info_name, AboutInfo.deviceName(this)));
        tvSerial.setText(getString(R.string.about_info_serial, AboutInfo.serial(this)));
        tvSoftware.setText(getString(R.string.about_info_software, AboutInfo.softwareVersion()));
        tvEthMac.setText(getString(R.string.about_info_eth_mac, AboutInfo.ethernetMac()));
        tvMac.setText(getString(R.string.about_info_mac, AboutInfo.wifiMac(this)));
    }

    /** VAVA measures the storage when the screen opens and fills the disk box when the numbers arrive. */
    private void measureDisk() {
        new Thread(() -> {
            final AboutInfo.Disk d = AboutInfo.disk(this);
            runOnUiThread(() -> showDisk(d));
        }, "about-disk").start();
    }

    private void showDisk(AboutInfo.Disk d) {
        if (isDestroyed()) return;
        tvTotal.setText(getString(R.string.about_disk_total, size(d.total)));
        tvRemain.setText(getString(R.string.about_disk_remain, size(d.avail)));
        tvUsed.setText(getString(R.string.about_disk_used, size(d.used)));
        tvSystem.setText(getString(R.string.about_disk_system, size(d.system)));
        pie.setDiskInfo(Math.max(0, d.system), Math.max(0, d.used), Math.max(0, d.avail));
        // Placed again with the real texts (a longer legend can wrap to two lines); place() also starts the pie.
        if (rows[DISK_INFO] != null && rows[DISK_INFO].isFocused()) place(rows[DISK_INFO], diskBox, true);
        Log.i(HardwareGuard.TAG, "about disk total=" + d.total + " avail=" + d.avail + " used=" + d.used
                + " system=" + d.system);
    }

    private String size(long v) {
        return v < 0 ? getString(R.string.about_calculating) : android.text.format.Formatter.formatShortFileSize(this, v);
    }

    private void logStatus() {
        Log.i(HardwareGuard.TAG, "about status software=" + AboutInfo.softwareVersion() + " model=" + android.os.Build.MODEL
                + " device_name=" + AboutInfo.deviceName(this) + " serial="
                + (AboutInfo.serial(this).isEmpty() ? "none" : "present") + " rows=" + LABELS.length);
    }

    /** VAVA's AboutFragment.onChildFocusChange: Device Info and Diskinfo show their box at the focused row, others none. */
    private void focusChanged(View row, int index, boolean has) {
        if (!has) {
            infoWrap.setVisibility(View.INVISIBLE);
            diskBox.setVisibility(View.INVISIBLE);
            return;
        }
        infoWrap.setVisibility(View.INVISIBLE);
        diskBox.setVisibility(View.INVISIBLE);
        if (index == DEVICE_INFO) place(row, infoWrap, false);
        else if (index == DISK_INFO) place(row, diskBox, true);
    }

    /** Puts the box beside the panel: its top at the row's top on screen, or (disk) centred on the screen. */
    private void place(final View row, final View box, final boolean bottomAligned) {
        row.postDelayed(() -> {                       // after the first layout and the row's focus scale
            if (!row.isFocused()) return;
            int[] at = new int[2], r0 = new int[2];
            row.getLocationOnScreen(at);
            panel.root.getLocationOnScreen(r0);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
            if (bottomAligned) {
                lp.gravity = Gravity.BOTTOM | Gravity.END;
                lp.topMargin = 0;
                int rootH = panel.root.getHeight();
                // Centred on the screen (user's choice 2026-12-17, option 2), which also centres it on the
                // Diskinfo row. Measured at full height first: a bottom anchor at the row once cut the last line.
                box.measure(View.MeasureSpec.makeMeasureSpec(lp.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                lp.bottomMargin = Math.max(0, (rootH - box.getMeasuredHeight()) / 2);
            } else {
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.bottomMargin = 0;
                lp.topMargin = Math.max(0, at[1] - r0[1]);
            }
            box.setLayoutParams(lp);
            box.setVisibility(View.VISIBLE);
            if (bottomAligned) pie.startAnim();
        }, 50);
    }

    private void open(int index) {
        Class<?> screen = SCREENS[index];
        if (screen == null) return;               // Device Info and Diskinfo: OK does nothing
        cover.opening();
        startActivity(new Intent(this, screen));
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            View f = getCurrentFocus();
            for (int i = 0; i < rows.length; i++) {
                if (rows[i] == f) {
                    if (event.getRepeatCount() == 0) open(i);       // Right = OK on rows with a forward arrow
                    return true;
                }
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;       // Left does nothing
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        cover.paused();                            // our screens are translucent: hide the menu behind them
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        cover.windowFocus(hasFocus);    // the child is gone: the panel again, same row, the list where it was
    }
}
