package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.RemotePairSession;

/**
 * The remote pairing overlay, shown where MediaTek's AutoPair would add its own full-screen window (compat
 * AutoPairHook starts it from AutoPairService.showPairingDeviceInfo, with the remote in the extra
 * {@code android.bluetooth.device.extra.DEVICE}). A Prism dark glass card over whatever plays: the remote art of setup's
 * remote step on the left, AutoPair's text on the right (VAVA's strings, every locale).
 *
 * <p>Views ({@link RemotePairSession}): waiting (the tip with the Back and Menu key caps), pairing (AutoPair's
 * "Device NAME auto pairing." status line), success (badge, "Remote Connected Successfully!", Ok; closes
 * {@link RemotePairSession#OVERLAY_SUCCESS_HIDE_MS} later), failed ("Remote control pairing failed", Retry, Cancel).
 * Retry asks AutoPair for a new scan ({@link RemoteEvents#requestScan}); Cancel and Back close (Back on a key-up whose
 * press began here; before a result AutoPair then shows its own result window). Back after success is ignored until the
 * overlay closes itself.
 *
 * <p>Test hook: through the alias {@code .RemotePairHook} (WRITE_SECURE_SETTINGS holders, i.e. adb shell) the string
 * extra {@code fake} (comma list of pairing, acl, bonding, bonded, hid, none, timeout) feeds the session instead of
 * Bluetooth: no receiver, no read, Retry sends nothing (logs "remote rescan skipped (test)"), and success stays on
 * screen (no auto close) so it can be captured and Back tried on it.
 */
public class RemotePairActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    static final String HOOK = "org.prism.projector.RemotePairHook";
    static final String EXTRA_FAKE = "fake";
    /** The address the fake events use. */
    static final String FAKE_ADDRESS = "00:00:00:00:FA:CE";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable close = this::finish;
    private RemotePairSession session;
    private RemoteEvents events;
    private boolean hook;
    private String fakeName;
    /** The followed remote (null in the test hook); its bond state tells "bonded" in the status line. */
    private BluetoothDevice device;
    /** Test hook: the fake list's bond is complete. */
    private boolean fakeBonded;

    private RemoteArt.Remote art;
    private View badge, glow;
    private TextView title, big, body;
    private LinearLayout buttons;
    private TextView ok, retry, cancel;
    private RemotePairSession.View shown;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        build();
        begin(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        RemotePairSession.View v = session.view();
        BluetoothDevice d = device(i);
        boolean other = d != null && session.address() != null && !d.getAddress().equals(session.address());
        // a new attempt: after a final view, or for another device; otherwise the open attempt goes on
        if (v == RemotePairSession.View.SUCCESS || v == RemotePairSession.View.FAILED || other || viaHook(i) != hook) {
            if (events != null) events.stop();
            events = null;
            begin(i);
        } else if (events != null) {
            events.readNow(d);
            show();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!isChangingConfigurations() && !isFinishing()) finish();     // never left behind in the background
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(close);
        if (events != null) events.stop();
        super.onDestroy();
    }

    /** Starts an attempt: a new session, fed from Bluetooth (with its state now) or, through the hook, from {@code fake}. */
    private void begin(Intent i) {
        main.removeCallbacks(close);
        hook = viaHook(i);
        device = null;
        fakeBonded = false;
        long now = SystemClock.elapsedRealtime();
        if (hook) {
            String fake = i.getStringExtra(EXTRA_FAKE);
            session = new RemotePairSession(FAKE_ADDRESS, now);
            fakeName = RemotePairSession.REMOTE_NAMES[0];
            Log.i(TAG, "remote overlay (test) fake=" + fake);
            feedFake(fake, now);
        } else {
            BluetoothDevice d = device(i);
            device = d;
            session = new RemotePairSession(d != null ? d.getAddress() : null, now);
            events = new RemoteEvents(this, session, this::show);
            events.start();
            Log.i(TAG, "remote overlay device=" + (d != null ? BluetoothActivity.mask(d.getAddress()) : "none"));
            events.readNow(d);
        }
        shown = null;
        show();
    }

    private static BluetoothDevice device(Intent i) {
        try {
            return i == null ? null : i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True when started through the test alias (the .ProjectionHook pattern): only then are extras read as test input. */
    static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null && HOOK.equals(i.getComponent().getClassName());
    }

    /** The fake events, 1 ms apart (timeout: past AutoPair's 20 s timers). */
    private void feedFake(String fake, long t) {
        if (fake == null) return;
        String a = FAKE_ADDRESS, n = fakeName;
        for (String e : fake.split(",")) {
            t += 1;
            boolean ch;
            switch (e.trim()) {
                case "pairing": ch = session.onPairingStarted(t); break;
                case "acl": ch = session.onAclPaired(t); break;
                case "bonding": ch = session.onBondState(a, n, RemotePairSession.BOND_BONDING, RemotePairSession.BOND_NONE, t); break;
                case "bonded": ch = session.onBondState(a, n, RemotePairSession.BOND_BONDED, RemotePairSession.BOND_BONDING, t); break;
                case "hid": ch = session.onHidState(a, RemotePairSession.HID_CONNECTED, t); break;
                case "none": ch = session.onBondState(a, n, RemotePairSession.BOND_NONE, RemotePairSession.BOND_BONDING, t); break;
                case "timeout":
                    t += Math.max(RemotePairSession.BOND_TIMEOUT_MS, RemotePairSession.CONNECT_TIMEOUT_MS);
                    ch = session.tick(t);
                    break;
                default:
                    Log.w(TAG, "remote fake event unknown: " + e);
                    continue;
            }
            if (ch && "bonded".equals(e.trim())) fakeBonded = true;
            if (ch && "none".equals(e.trim())) fakeBonded = false;
            Log.i(TAG, "remote fake " + e.trim() + " changed=" + ch + " view=" + session.view());
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The card: 1240 wide, centred; the art (420 box, setup's remote at half size) left, the text and buttons right
    // -----------------------------------------------------------------------------------------------------------

    private void build() {
        FrameLayout root = Ui.root(this);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.px(this, 56), Ui.px(this, 48), Ui.px(this, 72), Ui.px(this, 48));
        Ui.noClip(card);
        MediaUi.glass(card, 42);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);

        FrameLayout box = new FrameLayout(this);
        Ui.noClip(box);
        art = new RemoteArt.Remote(this, 0.5f);
        box.addView(art, new FrameLayout.LayoutParams(-1, -1));
        // setup's badge sits at the remote's top right (centre + (70, -210)); here at half size
        glow = new RemoteArt.BadgeGlow(this);
        box.addView(glow, centred(96, 35, -105));
        badge = RemoteArt.badge(this, 0.5f);
        box.addView(badge, centred(36, 35, -105));
        card.addView(box, new LinearLayout.LayoutParams(Ui.px(this, 420), Ui.px(this, 420)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(col);
        title = text(44, 700, Ui.INK_ON, 2);
        title.setText(R.string.remote_overlay_title);
        col.addView(title);
        big = text(32, 600, Ui.INK_ON, 3);
        col.addView(big, margins(24));
        body = text(28, 500, Ui.INK_DIM, 6);
        body.setLineSpacing(Ui.fx(this, 8), 1f);
        col.addView(body, margins(20));
        buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(buttons);
        col.addView(buttons, margins(40));
        ok = RemoteUi.button(this, getText(R.string.remote_overlay_ok));
        retry = RemoteUi.button(this, getText(R.string.remote_overlay_retry));
        cancel = RemoteUi.button(this, getText(R.string.remote_overlay_cancel));
        ok.setOnClickListener(v -> {
            Log.i(TAG, "remote ok");
            finish();
        });
        retry.setOnClickListener(v -> retry());
        cancel.setOnClickListener(v -> {
            Log.i(TAG, "remote cancel");
            finish();
        });
        RemoteUi.addButton(this, buttons, ok);
        RemoteUi.addButton(this, buttons, retry);
        RemoteUi.addButton(this, buttons, cancel);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginStart(Ui.px(this, 48));
        card.addView(col, cp);

        root.addView(card, new FrameLayout.LayoutParams(Ui.px(this, 1240), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
    }

    private FrameLayout.LayoutParams centred(int size, int dx, int dy) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(this, size), Ui.px(this, size), Gravity.CENTER);
        lp.leftMargin = Ui.px(this, 2 * dx);       // a centred child moves by half its margin difference
        lp.topMargin = Ui.px(this, 2 * dy > 0 ? 2 * dy : 0);
        lp.bottomMargin = Ui.px(this, 2 * dy < 0 ? -2 * dy : 0);
        return lp;
    }

    private LinearLayout.LayoutParams margins(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(this, top);
        return lp;
    }

    private TextView text(int size, int weight, int color, int lines) {
        TextView t = MediaUi.label(this, "", size, weight, color);
        t.setSingleLine(false);
        t.setMaxLines(lines);
        t.setIncludeFontPadding(false);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        return t;
    }

    /** Shows the session's view; on success schedules the close (not in the test hook). */
    private void show() {
        RemotePairSession.View v = session.view();
        boolean ok = v == RemotePairSession.View.SUCCESS, failed = v == RemotePairSession.View.FAILED;
        art.rings(!ok);
        badge.setVisibility(ok ? View.VISIBLE : View.GONE);
        glow.setVisibility(ok ? View.VISIBLE : View.GONE);
        big.setVisibility(ok || failed ? View.VISIBLE : View.GONE);
        if (ok) big.setText(R.string.remote_overlay_success);
        if (failed) big.setText(R.string.remote_overlay_failed);
        body.setText(v == RemotePairSession.View.WAITING
                ? RemoteUi.tip(this, R.string.remote_overlay_tip_1, R.string.remote_overlay_tip_2, R.string.remote_overlay_tip_3)
                : status(v));
        this.ok.setVisibility(ok ? View.VISIBLE : View.GONE);
        retry.setVisibility(failed ? View.VISIBLE : View.GONE);
        cancel.setVisibility(failed ? View.VISIBLE : View.GONE);
        buttons.setVisibility(ok || failed ? View.VISIBLE : View.GONE);
        if (v == shown) return;
        shown = v;
        Log.i(TAG, "remote view " + v);
        if (ok) {
            this.ok.requestFocus();
            if (!hook) main.postDelayed(close, RemotePairSession.OVERLAY_SUCCESS_HIDE_MS);
        } else if (failed) {
            retry.requestFocus();
        }
    }

    /** AutoPair's status line: "Device", the remote's name, and how far the attempt is (remote_paired_*). */
    private CharSequence status(RemotePairSession.View v) {
        int end;
        if (v == RemotePairSession.View.SUCCESS) end = R.string.remote_paired_end;
        else if (v == RemotePairSession.View.FAILED) end = R.string.remote_paired_failed;
        else end = bonded() ? R.string.remote_paired_bonded : R.string.remote_paired_pairing;
        String n = hook ? fakeName : events != null ? events.name() : null;
        StringBuilder s = new StringBuilder(getString(R.string.remote_paired_start));
        if (n != null && !n.isEmpty()) s.append(' ').append(n);
        return s.append(' ').append(getString(end)).toString();
    }

    /** The followed remote's bond is complete (Bluetooth's bond state; the fake list's in the test hook). */
    private boolean bonded() {
        if (hook) return fakeBonded;
        try {
            return device != null && device.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Retry: back to waiting and, from a failure, a new AutoPair scan (none in the test hook). */
    private void retry() {
        if (!session.retry(SystemClock.elapsedRealtime())) return;
        fakeBonded = false;
        Log.i(TAG, "remote retry");
        if (hook) Log.i(TAG, "remote rescan skipped (test)");
        else RemoteEvents.requestScan(this);
        show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // closes on the key-up of a press that began in this window: a held or repeated Back (the Back + Menu
            // pairing combo, the IR burst) that reached the window already down never closes it
            if (e.getRepeatCount() == 0 && !backIgnored()) e.startTracking();
            return true;
        }
        // failed: Left/Right move between Retry and Cancel; the arrows never leave the card
        if (session.view() == RemotePairSession.View.FAILED) {
            View f = getCurrentFocus();
            boolean rtl = buttons.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            int toCancel = rtl ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
            int toRetry = rtl ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
            if (keyCode == toCancel && f == retry) { cancel.requestFocus(); return true; }
            if (keyCode == toRetry && f == cancel) { retry.requestFocus(); return true; }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!e.isTracking() || e.isCanceled()) return true;
            if (backIgnored()) return true;
            // before a result AutoPair shows its own result window instead (AutoPairHook: this overlay is gone)
            Log.i(TAG, "remote back view=" + session.view());
            finish();
            return true;
        }
        return super.onKeyUp(keyCode, e);
    }

    /**
     * Back after success: ignored until the overlay closes itself (OVERLAY_SUCCESS_HIDE_MS), so the guard covers the
     * overlay's whole success time; in the test hook (no auto close) the session's guard
     * ({@link RemotePairSession#ignoreBack}).
     */
    private boolean backIgnored() {
        boolean ignored = session.view() == RemotePairSession.View.SUCCESS
                ? !hook || session.ignoreBack(SystemClock.elapsedRealtime())
                : false;
        if (ignored) Log.i(TAG, "remote back ignored (after success)");
        return ignored;
    }
}
