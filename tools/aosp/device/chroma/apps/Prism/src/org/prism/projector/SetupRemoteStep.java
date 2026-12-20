package org.prism.projector;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.RemotePairSession;

import java.util.Set;

/**
 * Setup step 2 (mockups 02 and 03): the remote. It only listens (AutoPair does the pairing): no scan, no unpair,
 * Bluetooth is never turned off. The rules are {@link RemotePairSession#forSetup}'s, fed by {@link RemoteEvents}: Paired
 * only when a bonded remote is connected as input (HID host), also one already there when the step shows; AutoPair's
 * BT_PAIRED (any device's ACL connection, before the bond and the HID connection) changes nothing, so a bond or HID
 * failure after it still shows here: the failure line, Skip and Retry (focused; the user's decision of 2026-12-16), also
 * after AutoPair's 20 s bond or connect timeout. Paired moves on after 1500 ms. Retry is a screen reset only: back to
 * searching (no bond is removed), a remote connected meanwhile taken as Paired. It starts no scan and no pairing;
 * AutoPair, which keeps searching, makes any new attempt: after a failure a remote's new bonding shows searching again
 * and a remote connected as input shows Paired (AutoPair never sends BT_PAIRING). Paired ignores Back and Menu (the
 * stray IR Back after the hold). The 20 s timers restart when the step comes back after a pause.
 *
 * <p>Picture: the three rings (RemoteArt.Rings) and the close-up of the remote's top (drawable setup_remote_closeup, the
 * user's pick B of 2026-12-17, 270 x 551), its Back and Menu hold rings filling over 3 s while searching
 * (setup_remote_closeup_hold). Paired: the remote alone at (620, 620), the green badge on its top-right corner.
 */
final class SetupRemoteStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;
    static final long NEXT_MS = 1500;
    /** The remote picture, 1080p design px (setup_remote_closeup's 270 x 550.8). */
    private static final int ART_W = 270, ART_H = 551;
    /** Paired: the stage centre (960, 660) moves to (620, 620); the 72 badge sits on the remote's top-right corner. */
    private static final int PAIRED_X = 620, PAIRED_Y = 620, BADGE_X = 680, BADGE_Y = 326;

    private enum State { SEARCHING, PAIRED, FAILED }

    private final SetupActivity host;
    private final Context c;
    private final FrameLayout page;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout stage;        // rings + remote picture, moved between the two mockups' places
    private final View rings;
    private final ImageView remote;
    private final View badge, glow;
    private final TextView sub, big, name;
    private final View nameRow, result;
    private final FrameLayout skip, retry, ok;
    private State state = State.SEARCHING;
    private final Runnable advance;

    private final RemotePairSession session = RemotePairSession.forSetup(SystemClock.elapsedRealtime());
    private RemoteEvents events;      // while the step listens (shown, not in the test hook)
    private boolean animate;          // the hold rings move (not in the test hook: its pictures stay still)

    SetupRemoteStep(SetupActivity host) {
        this.host = host;
        c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_remote_title)), 96, 176, -1, -1);
        sub = SetupUi.sub(c, c.getText(R.string.setup_remote_hint));
        SetupUi.place(c, page, sub, 96, 256, -1, -1);
        stage = new FrameLayout(c);
        rings = new RemoteArt.Rings(c, 1f);
        stage.addView(rings, new FrameLayout.LayoutParams(-1, -1));
        remote = new ImageView(c);
        remote.setScaleType(ImageView.ScaleType.FIT_XY);
        stage.addView(remote, new FrameLayout.LayoutParams(Ui.px(c, ART_W), Ui.px(c, ART_H), Gravity.CENTER));
        SetupUi.place(c, page, stage, 960 - 420, 660 - 420, 840, 840);

        glow = new RemoteArt.BadgeGlow(c);
        SetupUi.place(c, page, glow, BADGE_X - 60, BADGE_Y - 60, 192, 192);
        badge = RemoteArt.badge(c, 1f);
        SetupUi.place(c, page, badge, BADGE_X, BADGE_Y, 72, 72);

        LinearLayout res = new LinearLayout(c);
        res.setOrientation(LinearLayout.VERTICAL);
        big = HomeUi.label(c, c.getText(R.string.setup_remote_connected), 44, 700, Ui.INK_ON);
        big.setIncludeFontPadding(false);
        big.setSingleLine(false);
        big.setEllipsize(null);
        big.setMaxLines(2);
        res.addView(big);
        LinearLayout nr = new LinearLayout(c);
        nr.setOrientation(LinearLayout.HORIZONTAL);
        nr.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(c);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(Ui.GREEN);
        dot.setBackground(gd);
        nr.addView(dot, new LinearLayout.LayoutParams(Ui.px(c, 12), Ui.px(c, 12)));
        name = HomeUi.label(c, "", 28, 400, Ui.INK_DIM);
        name.setIncludeFontPadding(false);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
        np.leftMargin = Ui.px(c, 14);
        nr.addView(name, np);
        LinearLayout.LayoutParams nrp = new LinearLayout.LayoutParams(-2, -2);
        nrp.topMargin = Ui.px(c, 18);
        res.addView(nr, nrp);
        nameRow = nr;
        result = res;
        SetupUi.place(c, page, res, 820, 560, 1000, -1);

        LinearLayout pills = SetupUi.pills(c, page);
        skip = SetupUi.pill(c, c.getText(R.string.setup_skip));
        retry = SetupUi.pill(c, c.getText(R.string.setup_retry));
        ok = SetupUi.pill(c, c.getText(R.string.setup_ok));
        skip.setOnClickListener(v -> host.next());
        retry.setOnClickListener(v -> retry());
        ok.setOnClickListener(v -> host.nextAfterPaired());
        SetupUi.addPill(c, pills, skip);
        SetupUi.addPill(c, pills, retry);                     // the main action on the right, as Alexa's Sign in
        SetupUi.addPill(c, pills, ok);
        advance = host::nextAfterPaired;
        apply();
    }

    /** Retry after a failed pairing: searching again (listening only), or Paired when a remote is already there. */
    private void retry() {
        if (state != State.FAILED) return;
        Log.i(TAG, "setup remote retry");
        session.retry(SystemClock.elapsedRealtime());
        sync();
        lookForRemote();
    }

    /** Shows the session's view: waiting and pairing are both the searching screen. */
    private void sync() {
        RemotePairSession.View v = session.view();
        State s = v == RemotePairSession.View.SUCCESS ? State.PAIRED
                : v == RemotePairSession.View.FAILED ? State.FAILED : State.SEARCHING;
        if (s == state) return;
        Log.i(TAG, "setup remote " + s);
        set(s);
    }

    private void set(State s) {
        state = s;
        String n = events != null ? events.name() : null;
        if (n != null) name.setText(n);
        apply();
        main.removeCallbacks(advance);
        if (s == State.PAIRED) main.postDelayed(advance, NEXT_MS);
    }

    /** Searching: tip, Skip. Paired: result, OK. Failed: the "Couldn't pair" line, Skip and Retry (focused). */
    private void apply() {
        boolean f = state == State.FAILED;
        boolean p = state == State.PAIRED;
        rings.setVisibility(p ? View.INVISIBLE : View.VISIBLE);
        picture(state == State.SEARCHING && animate);
        // box centre (420, 420) moves to (620, 620) on the paired screen
        stage.setTranslationX(p ? Ui.fx(c, PAIRED_X - 960) : 0);
        stage.setTranslationY(p ? Ui.fx(c, PAIRED_Y - 660) : 0);
        badge.setVisibility(p ? View.VISIBLE : View.GONE);
        glow.setVisibility(p ? View.VISIBLE : View.GONE);
        result.setVisibility(p ? View.VISIBLE : View.GONE);
        sub.setVisibility(p ? View.GONE : View.VISIBLE);
        sub.setText(state == State.FAILED ? c.getText(R.string.bt_toast_error) : c.getText(R.string.setup_remote_hint));
        skip.setVisibility(p ? View.GONE : View.VISIBLE);
        retry.setVisibility(f ? View.VISIBLE : View.GONE);
        ok.setVisibility(p ? View.VISIBLE : View.GONE);
        if (page.isAttachedToWindow()) first().requestFocus();
    }

    /** The remote: the hold rings filling in a 3 s loop, or still (three quarters). */
    private void picture(boolean moving) {
        Object now = remote.getTag();
        if (Boolean.valueOf(moving).equals(now)) return;
        remote.setTag(moving);
        if (!moving && remote.getDrawable() instanceof Animatable) ((Animatable) remote.getDrawable()).stop();
        remote.setImageResource(moving ? R.drawable.setup_remote_closeup_hold : R.drawable.setup_remote_closeup);
        if (moving && remote.getDrawable() instanceof Animatable) ((Animatable) remote.getDrawable()).start();
    }

    /** The button the focus starts on: OK when paired, Retry after a failure, else Skip. */
    private View first() {
        return state == State.PAIRED ? ok : state == State.FAILED ? retry : skip;
    }

    /**
     * The remote the projector may already have: the HID connection of each bonded device of the remote kind or with a
     * remote name (an LE remote's class can read uncategorized) is read (profile proxy, read only) and fed to the
     * session, which takes a connected one as Paired.
     */
    private void lookForRemote() {
        if (events == null) return;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null || a.getState() != BluetoothAdapter.STATE_ON) return;
            Set<BluetoothDevice> bonded = a.getBondedDevices();
            if (bonded == null) return;
            for (BluetoothDevice d : bonded) {
                if (RemoteEvents.isRemote(d) || RemotePairSession.isRemoteName(RemoteEvents.nameOf(d))) {
                    events.queryHid(d);
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "setup remote: bonded devices unreadable: " + e);
        }
    }

    @Override
    public View view() {
        return page;
    }

    @Override
    public void shown() {
        String look = host.hookExtra("remote_look");     // test hook: draw a state; no receivers, no reads, no move on
        if (look != null) {
            if ("paired".equals(look)) name.setText(GeneralBtMouse.NAME);
            state = "paired".equals(look) ? State.PAIRED : "failed".equals(look) ? State.FAILED : State.SEARCHING;
            apply();
            first().requestFocus();
            return;
        }
        RemoteEvents.setupStep(c, true);     // AutoPair's pairing screens stay hidden while this step shows the pairing
        animate = true;
        if (events == null) events = new RemoteEvents(c, session, this::sync);
        else session.restartTimers(SystemClock.elapsedRealtime());   // back after a pause: events were missed meanwhile
        events.start();
        Log.i(TAG, "setup remote shown view=" + session.view());
        apply();
        if (state == State.PAIRED) main.postDelayed(advance, NEXT_MS);
        else lookForRemote();
        View f = page.findFocus();          // back after a pause: a focused button that still shows keeps the focus
        if (f == null || !f.isShown()) first().requestFocus();
    }

    @Override
    public void hidden() {
        main.removeCallbacks(advance);
        RemoteEvents.setupStep(c, false);
        if (events != null) events.stop();
        animate = false;
        picture(false);                         // stops the hold animation
    }

    @Override
    public boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        // Paired: the stray IR Back that follows the Back + Menu hold (about 0.6 s after success, as in the overlay,
        // RemotePairSession.BACK_GUARD_MS) and Menu must not take setup back to Language; OK or the 1.5 s move on leave
        if (state == State.PAIRED && (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) Log.i(TAG, "setup remote: key " + k + " ignored (paired)");
            return true;
        }
        // after a failure Left/Right move between Skip and Retry; otherwise one button: the arrows stay on it
        if (state == State.FAILED && e.getAction() == KeyEvent.ACTION_DOWN) {
            View f = page.findFocus();
            if (k == KeyEvent.KEYCODE_DPAD_LEFT && f == retry) { skip.requestFocus(); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT && f == skip) { retry.requestFocus(); return true; }
        }
        return k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_UP
                || k == KeyEvent.KEYCODE_DPAD_DOWN;
    }
}
