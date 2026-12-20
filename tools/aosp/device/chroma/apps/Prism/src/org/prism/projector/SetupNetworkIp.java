package org.prism.projector;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.StateListDrawable;
import android.net.InetAddresses;
import android.net.IpConfiguration;
import android.net.LinkAddress;
import android.net.StaticIpConfiguration;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.GridNav;
import org.prism.projector.core.NetworkIpSession;
import org.prism.projector.core.SetupNetworkRules;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * IP Settings (mockup 08): DHCP / Static, then address, subnet mask, gateway and DNS as four boxes each, Cancel and Save.
 * OK on a box edits it: Up / Down change its value, digits type it, OK or a side arrow leaves it. Cancel and Back write
 * nothing; Save writes only here (DHCP, or static with the prefix of the entered mask).
 */
final class SetupNetworkIp implements SetupNetworkStep.Sub {
    private static final String TAG = HardwareGuard.TAG;
    private static final String[] KEYS = {NetworkIpSession.IP, NetworkIpSession.MASK, NetworkIpSession.GATEWAY, NetworkIpSession.DNS};
    private static final int[] NAMES = {R.string.network_ip_address, R.string.network_mask, R.string.network_gateway, R.string.network_dns};

    private final SetupNetworkStep step;
    private final Context c;
    private final boolean wired;
    private final IpConfigLink ip;
    private final boolean wasStatic;
    private final Map<String, String> read;
    private final FrameLayout page;
    private final TextView dhcp, stat;
    private final TextView[][] box = new TextView[4][4];
    private final int[][] octet = new int[4][];
    private final FrameLayout cancel, save;
    private boolean staticMode;
    private boolean editing, fresh, saving;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    SetupNetworkIp(SetupNetworkStep step, boolean wired, IpConfigLink ip, Map<String, String> values, boolean isStatic) {
        this.step = step;
        this.c = step.ctx();
        this.wired = wired;
        this.ip = ip;
        this.wasStatic = isStatic;
        this.read = new HashMap<>(values);
        this.staticMode = isStatic;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_ip_settings)), 96, 176, -1, -1);

        LinearLayout seg = new LinearLayout(c);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        int sp = Ui.px(c, 6);
        seg.setPadding(sp, sp, sp, sp);
        seg.setBackground(Ui.shape(0x0DFFFFFF, Ui.fx(c, 38), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x14FFFFFF));
        Ui.noClip(seg);
        dhcp = segItem(c.getText(R.string.setup_dhcp));
        stat = segItem(c.getText(R.string.setup_static));
        dhcp.setOnClickListener(v -> mode(false));
        stat.setOnClickListener(v -> mode(true));
        seg.addView(dhcp, new LinearLayout.LayoutParams(-2, Ui.px(c, 64)));
        seg.addView(stat, new LinearLayout.LayoutParams(-2, Ui.px(c, 64)));
        SetupUi.place(c, page, seg, 96, 300, -1, -1);

        for (int r = 0; r < 4; r++) {
            octet[r] = SetupNetworkRules.octets(values.get(KEYS[r]));
            int y = 420 + r * (84 + 22);
            TextView label = HomeUi.label(c, c.getText(NAMES[r]), 28, 500, Ui.INK_DIM);
            SetupUi.place(c, page, label, 96, y + 26, 260, -1);
            for (int k = 0; k < 4; k++) {
                final int rr = r, kk = k;
                TextView b = box(octet[r][k]);
                b.setOnClickListener(v -> toggleEdit(rr, kk));
                box[r][k] = b;
                SetupUi.place(c, page, b, 96 + 260 + 40 + k * (130 + 10 + 14 + 10), y, 130, 84);
                if (k < 3) {
                    TextView d = HomeUi.label(c, ".", 36, 400, Ui.INK_DIM);
                    d.setGravity(Gravity.CENTER);
                    SetupUi.place(c, page, d, 96 + 260 + 40 + k * 164 + 130 + 10, y + 12, 14, 60);
                }
            }
        }

        LinearLayout pills = SetupUi.pills(c, page);
        cancel = SetupUi.pill(c, c.getText(R.string.network_cancel));
        save = SetupUi.pill(c, c.getText(R.string.network_save));
        cancel.setOnClickListener(v -> step.pop());
        save.setOnClickListener(v -> save());
        SetupUi.addPill(c, pills, cancel);
        SetupUi.addPill(c, pills, save);
        paint();
    }

    private TextView segItem(CharSequence t) {
        TextView s = HomeUi.label(c, t, 26, 600, Ui.INK_DIM);
        s.setGravity(Gravity.CENTER);
        s.setPadding(Ui.px(c, 44), 0, Ui.px(c, 44), 0);
        s.setFocusable(true);
        s.setClickable(true);
        s.setDefaultFocusHighlightEnabled(false);
        return s;
    }

    private TextView box(int v) {
        TextView b = HomeUi.label(c, Integer.toString(v), 34, 600, Ui.INK_ON);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        float r = Ui.fx(c, 22);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_selected}, Ui.shape(Ui.INK_ON, r, Ui.px(c, 3), 0xFFFFFFFF));
        bg.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, r, Ui.px(c, 3), HomeUi.RING_FOCUS));
        bg.addState(new int[] {}, Ui.shape(Ui.FILL, r, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE));
        b.setBackground(bg);
        b.setStateListAnimator(Ui.focusScale(b, HomeUi.FOCUS_SCALE));
        return b;
    }

    /** Segment look, box values and focusability follow the mode; DHCP shows the values in use, dimmed. */
    private void paint() {
        dhcp.setBackground(staticMode ? null : Ui.shape(0x24FFFFFF, Ui.fx(c, 32), 0, 0));
        stat.setBackground(staticMode ? Ui.shape(0x24FFFFFF, Ui.fx(c, 32), 0, 0) : null);
        dhcp.setTextColor(staticMode ? Ui.INK_DIM : Ui.INK_ON);
        stat.setTextColor(staticMode ? Ui.INK_ON : Ui.INK_DIM);
        for (int r = 0; r < 4; r++) {
            for (int k = 0; k < 4; k++) {
                TextView b = box[r][k];
                b.setText(Integer.toString(octet[r][k]));
                b.setFocusable(staticMode);
                b.setClickable(staticMode);
                b.setTextColor(editing && b.isSelected() ? Ui.INK_DARK : (staticMode ? Ui.INK_ON : Ui.INK_OFF));
            }
        }
        paintSave();
    }

    private void paintSave() {
        boolean can = canSave();
        save.setAlpha(can ? 1f : 0.4f);
        save.setFocusable(can);
        save.setClickable(can);
    }

    private void mode(boolean st) {
        staticMode = st;
        editing = false;
        paint();
    }

    private void toggleEdit(int r, int k) {
        if (!staticMode) return;
        editing = !editing;
        fresh = editing;
        box[r][k].setSelected(editing);
        paint();
    }

    private int[] where() {
        View f = page.findFocus();
        for (int r = 0; r < 4; r++) for (int k = 0; k < 4; k++) if (box[r][k] == f) return new int[] {r, k};
        return null;
    }

    private View view(int row, int col) {
        if (row == 0) return col == 0 ? dhcp : stat;
        if (row <= 4) return box[row - 1][col];
        return col == 0 ? cancel : save;
    }

    private int[] sizes() {
        return new int[] {2, staticMode ? 4 : 0, staticMode ? 4 : 0, staticMode ? 4 : 0, staticMode ? 4 : 0, 2};
    }

    private int[] pos() {
        View f = page.findFocus();
        for (int row = 0; row < 6; row++) {
            int n = row == 0 || row == 5 ? 2 : 4;
            for (int col = 0; col < n; col++) if (view(row, col) == f) return new int[] {row, col};
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Save: the only write
    // ---------------------------------------------------------------------------------------------------------

    /** Settings' rule: DHCP is written only when static was in use; static only when a value changed. */
    private boolean canSave() {
        if (saving) return false;           // a write is in flight
        if (!staticMode) return wasStatic;
        for (int r = 0; r < 4; r++) {
            if (!SetupNetworkRules.join(octet[r]).equals(SetupNetworkRules.join(SetupNetworkRules.octets(read.get(KEYS[r]))))) return true;
        }
        return false;
    }

    private void save() {
        if (!canSave()) return;
        final Context app = c.getApplicationContext();
        IpConfiguration ipc = ip.base();
        if (!staticMode) {
            // VAVA setStaticIp(false): DHCP at once, then back; a failed write shows the save-failure toast
            if (step.blocked("ip_assignment=dhcp")) {
                step.pop();
                return;
            }
            ipc.setIpAssignment(IpConfiguration.IpAssignment.DHCP);
            ipc.setStaticIpConfiguration(null);
            Log.i(TAG, "setup network write ip_assignment=dhcp");
            ip.write(ipc, "ip_assignment=dhcp", ok -> {
                if (!ok) NetworkActivity.plainToast(app, app.getString(R.string.network_unknown_error));
            });
            step.pop();
            return;
        }
        Map<String, String> m = new HashMap<>();
        for (int r = 0; r < 4; r++) m.put(KEYS[r], SetupNetworkRules.join(octet[r]));
        NetworkIpSession s = new NetworkIpSession();
        s.open(wasStatic, read);
        s.switchOn();
        for (String k : KEYS) s.put(k, m.get(k));
        s.finishSteps();
        NetworkIpSession.SaveResult res = s.save();
        if (res.write != NetworkIpSession.Write.STATIC) {
            if (res.error != null) {
                NetworkActivity.plainToast(c, c.getString(NetworkIpActivity.errorText(res.error)));
                NetworkActivity.plainToast(c, c.getString(wired ? R.string.network_invalid_ip : R.string.network_static_ip_failed));
            }
            return;
        }
        if (step.blocked("ip_assignment=static prefix=" + res.prefix)) {
            step.pop();
            return;
        }
        StaticIpConfiguration sc = new StaticIpConfiguration.Builder()
                .setIpAddress(new LinkAddress(InetAddresses.parseNumericAddress(res.ip), res.prefix))
                .setGateway(InetAddresses.parseNumericAddress(res.gateway))
                .setDnsServers(Collections.singletonList(InetAddresses.parseNumericAddress(res.dns)))
                .build();
        ipc.setIpAssignment(IpConfiguration.IpAssignment.STATIC);
        ipc.setStaticIpConfiguration(sc);
        Log.i(TAG, "setup network write ip_assignment=static prefix=" + res.prefix);
        saving = true;
        paintSave();
        ip.write(ipc, "ip_assignment=static prefix=" + res.prefix, ok -> main.post(() -> {
            saving = false;
            paintSave();
            if (!ok) NetworkActivity.plainToast(app, app.getString(R.string.network_unknown_error));
            else if (page.isAttachedToWindow()) step.pop();         // the page waits for the result, as Settings
        }));
    }

    // ---------------------------------------------------------------------------------------------------------

    @Override
    public View view() {
        return page;
    }

    @Override
    public void hidden() {
    }

    @Override
    public void shown() {
        View f = page.findFocus();          // back after a pause: the focused box or button stays
        if (f != null && f.isShown()) return;
        (staticMode ? box[0][0] : dhcp).requestFocus();
    }

    @Override
    public boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        int[] at = where();
        if (editing && at != null) {
            View b = box[at[0]][at[1]];
            int delta = k == KeyEvent.KEYCODE_DPAD_UP ? 1 : k == KeyEvent.KEYCODE_DPAD_DOWN ? -1 : 0;
            if (delta != 0) {
                if (down) {
                    octet[at[0]][at[1]] = SetupNetworkRules.step(octet[at[0]][at[1]], delta);
                    fresh = true;
                    paint();
                }
                return true;
            }
            if (k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9) {
                if (down) {
                    String n = SetupNetworkRules.type(Integer.toString(octet[at[0]][at[1]]), fresh, k - KeyEvent.KEYCODE_0);
                    octet[at[0]][at[1]] = Integer.parseInt(n);
                    fresh = false;
                    paint();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    editing = false;
                    b.setSelected(false);
                    paint();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    editing = false;
                    b.setSelected(false);
                    paint();
                    move(k == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : 'R');
                }
                return true;
            }
            return false;          // OK toggles through the click
        }
        char dir = k == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 'R'
                : k == KeyEvent.KEYCODE_DPAD_UP ? 'U' : k == KeyEvent.KEYCODE_DPAD_DOWN ? 'D' : 0;
        if (dir == 0) return false;
        if (down) move(dir);
        return true;
    }

    private void move(char dir) {
        int[] p = pos();
        if (p == null) {
            shown();
            return;
        }
        int[] n = GridNav.move(sizes(), p[0], p[1], dir);
        if (n != null) view(n[0], n[1]).requestFocus();
    }
}
