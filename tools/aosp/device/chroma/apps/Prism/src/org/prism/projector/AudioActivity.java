package org.prism.projector;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import org.prism.projector.core.AudioDeviceSession;
import org.prism.projector.core.AudioModeSession;
import org.prism.projector.core.AudioOutputModeSession;
import org.prism.projector.core.AudioSession;
import org.prism.projector.core.AudioSyncSession;
import org.prism.projector.core.AudioValueSession;
import org.prism.projector.core.SurroundSession;

/**
 * VAVA's Audio menu (GFSettings SoundFragment) as a right side panel over the live picture: Audio Mode, Output
 * Device, Output Mode (SPDIF and HDMI ARC only), Audio-video Sync, Reset, each with its value text and VAVA's
 * forward arrow (none on Reset). OK and Right open a row's screen (Right does nothing on Reset); the description box
 * follows VAVA's position rule ({@link AudioSession#descriptionAt}). Each time the menu is shown (open, and back from
 * one of its screens, as VAVA re-creates the fragment) it reads the values again and applies VAVA's open fix of
 * g_audio__spdif; Prism cannot reach MtkTvConfig, so the fix is logged as skipped and the Output Mode row is shown
 * greyed. OK on Reset opens VAVA's confirm panel (Reset focused): Reset writes VAVA's defaults, runs the Built-in
 * Speaker sequence and closes the menu; Cancel or Back close the panel only.
 *
 * <p>Test hook (tools/projector-check.sh, alias .AudioHook, WRITE_SECURE_SETTINGS holders only): started plainly it
 * opens the menu and logs {@code Prism: status audio ...}; {@code --ez reset true} runs the Reset writes and keeps
 * the menu open; {@code --ez undo true} puts back what that reset replaced.
 */
public class AudioActivity extends Activity implements HardwareGuard.Listener {
    static final String TAG = HardwareGuard.TAG;
    private static final int U = AudioValueSession.UNREAD;
    static final int[] MODE_LABELS = {R.string.audio_mode_standard, R.string.audio_mode_movie,
        R.string.audio_mode_news, R.string.audio_mode_sports, R.string.audio_mode_music};
    static final int[] DEVICE_LABELS = {R.string.audio_device_built_in, R.string.audio_device_spdif,
        R.string.audio_device_arc, R.string.audio_device_headphone};

    static final int[] SURROUND_LABELS = {R.string.audio_surround_none, R.string.audio_surround_dolby,
        R.string.audio_surround_dts, R.string.audio_surround_mstar};    // tile = SurroundSession value

    private HardwareGuard guard;
    private Ui.Panel panel;
    private Ui.Description description;
    private final AudioSession session = new AudioSession();
    private int lastIndex;                 // VAVA's lastPosition: the row focused or clicked last
    private boolean outputShown;
    private boolean childOpen;
    private View focusedOnHide;      // the row focused when a child screen hid the menu
    private boolean loading;
    private int hdmiSystemAudio = U, hdmiArc = U;    // read on open, only for the hook's undo
    private int resetHdmiSystemAudio = U, resetHdmiArc = U;
    private View confirm;
    private boolean closing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        panel = Ui.sidePanel(this, R.string.audio_title);
        description = Ui.description(panel);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent, "AudioHook") && session.values() != null && !loading) hook(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);           // temperatures keep arriving while the menu is open
    }

    @Override
    protected void onStop() {
        guard.stop(this);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        childOpen = false;
        if (confirm == null) Ui.reveal(sideView(), focusedOnHide);      // not row 0: lastIndex must stay
        focusedOnHide = null;
        load();                      // VAVA reads everything again each time the menu is shown
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (childOpen) {             // our screen is translucent: only it shows, like VAVA's fragment replace
            focusedOnHide = getCurrentFocus();
            sideView().setVisibility(View.INVISIBLE);
            description.hide();
        }
    }

    private View sideView() {
        return (View) panel.scroll.getParent();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Reading (SoundFragment.initData)
    // ---------------------------------------------------------------------------------------------------------

    private void load() {
        if (loading) return;
        loading = true;
        final ContentResolver cr = getContentResolver();
        worker().post(() -> {
            int style = readInt(cr, AudioModeSession.KEY, AudioModeSession.DEFAULT);
            int device = readInt(cr, AudioDeviceSession.KEY, AudioDeviceSession.DEFAULT);
            int sync = readInt(cr, AudioSyncSession.KEY, AudioSyncSession.DEFAULT);
            int sys = readInt(cr, AudioDeviceSession.SYSTEM_AUDIO, U);
            int arc = readInt(cr, AudioDeviceSession.ARC, U);
            int surround = SurroundSession.effect(readInt(cr, SurroundSession.KEY, SurroundSession.DEFAULT));
            int spdif = guard.audioReadSpdif();
            openFix(spdif);
            AudioSession.Values v = new AudioSession.Values(style, device, sync, spdif, surround);
            Log.i(TAG, "status audio " + v + " hdmiSystemAudio=" + sys + " hdmiArc=" + arc);
            main().post(() -> {
                loading = false;
                if (isFinishing()) return;
                session.open(v);
                hdmiSystemAudio = sys;
                hdmiArc = arc;
                showRows();
                Log.i(TAG, "audio screen opened, " + v);
                Intent i = getIntent();
                if (viaHook(i, "AudioHook") && (i.hasExtra("reset") || i.hasExtra("undo"))) {
                    setIntent(new Intent(this, AudioActivity.class));      // run once, not again on the next show
                    hook(i);
                }
            });
        });
    }

    /**
     * VAVA's open fix (SoundFragment.initData): g_audio__spdif neither 2 (PCM) nor 4 (RAW) is set to 2 once. Prism has
     * no MtkTvConfig transport: unreadable means the fix is skipped (logged), and a fix is never sent.
     */
    private static void openFix(int spdif) {
        if (spdif == U) {
            Log.i(TAG, "audio open fix g_audio__spdif: skipped (unreadable; VAVA writes 2 when it is neither 2 nor 4)");
            return;
        }
        int fix = AudioOutputModeSession.openFix(spdif);
        if (fix == U) Log.i(TAG, "audio open fix g_audio__spdif=" + spdif + ": nothing to do");
        else Log.w(TAG, "write g_audio__spdif=" + fix + " result=refused: no MtkTvConfig transport (VAVA's open fix, stored " + spdif + ")");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Rows
    // ---------------------------------------------------------------------------------------------------------

    private void showRows() {
        AudioSession.Values v = session.values();
        panel.list.removeAllViews();
        List<Integer> rows = AudioSession.rows(v.device);
        outputShown = AudioDeviceSession.showsOutputMode(v.device);
        for (int i = 0; i < rows.size(); i++) {
            final int row = rows.get(i);
            final int index = i;
            boolean enabled = row != AudioSession.OUTPUT_MODE || v.spdif != U;      // no transport: greyed
            LinearLayout r = Ui.row(this, getString(label(row)), enabled);
            TextView value = rowValue(r, enabled);
            value.setText(valueText(row, v));
            if (row == AudioSession.RESET) forward(r).setVisibility(View.INVISIBLE);   // VAVA: showForward false
            if (enabled) {
                r.setOnClickListener(x -> open(index, row));
                r.setOnFocusChangeListener((x, has) -> {
                    if (!has) {
                        description.hide();
                        return;
                    }
                    lastIndex = index;
                    int d = AudioSession.descriptionAt(index, outputShown);
                    if (d == AudioSession.NO_DESCRIPTION) description.hide();
                    else description.focus(x, descriptionRes(d));
                });
                r.setTag(row);
            }
            panel.list.addView(r);
        }
        if (confirm != null) return;
        boolean[] on = new boolean[rows.size()];
        for (int i = 0; i < on.length; i++) on[i] = rows.get(i) != AudioSession.OUTPUT_MODE || v.spdif != U;
        int f = AudioSession.focusOnReturn(lastIndex, on);     // never the greyed Output Mode row
        if (f >= 0) panel.list.getChildAt(f).requestFocus();
    }

    private static int label(int row) {
        switch (row) {
            case AudioSession.MODE: return R.string.audio_mode;
            case AudioSession.SURROUND: return R.string.audio_surround;
            case AudioSession.DEVICE: return R.string.audio_device;
            case AudioSession.OUTPUT_MODE: return R.string.audio_output_mode;
            case AudioSession.SYNC: return R.string.audio_sync;
            default: return R.string.audio_reset;
        }
    }

    private static int descriptionRes(int row) {
        switch (row) {
            case AudioSession.MODE: return R.string.audio_desc_mode;
            case AudioSession.DEVICE: return R.string.audio_desc_device;
            default: return R.string.audio_desc_sync;
        }
    }

    private String valueText(int row, AudioSession.Values v) {
        switch (row) {
            case AudioSession.MODE: return getString(MODE_LABELS[AudioModeSession.labelTile(v.style)]);
            case AudioSession.SURROUND: return getString(SURROUND_LABELS[v.surround]);
            case AudioSession.DEVICE: return getString(DEVICE_LABELS[AudioDeviceSession.labelIndex(v.device)]);
            case AudioSession.OUTPUT_MODE:
                if (v.spdif == U) return "";
                return getString(AudioOutputModeSession.shown(v.spdif) == AudioOutputModeSession.RAW
                        ? R.string.audio_output_raw : R.string.audio_output_pcm);
            case AudioSession.SYNC: return String.valueOf(v.sync);       // VAVA: sync + ""
            default: return "";
        }
    }

    /**
     * The row value text (28 px secondary ink, primary while focused, 12 px before the chevron), added to a
     * {@link Ui#row} just before its chevron. Greyed rows use the dim ink.
     */
    static TextView rowValue(LinearLayout row, boolean enabled) {
        Context c = row.getContext();
        TextView t = new TextView(c);
        Ui.text(t, 28);
        t.setSingleLine(true);
        if (enabled) {
            t.setTextColor(Ui.valueInk());
        } else {
            t.setTextColor(Ui.INK_OFF);
        }
        t.setDuplicateParentStateEnabled(true);
        // The value takes the spacer's place and the room left after the label: a long value ("Altavoz incorporado")
        // ends with "…" instead of running into the label and pushing the chevron out (UI walk S13).
        t.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.getChildAt(row.getChildCount() - 2).setLayoutParams(new LinearLayout.LayoutParams(0, 1, 0f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp.setMarginStart(Ui.px(c, 16));
        row.addView(t, row.getChildCount() - 1, lp);
        return t;
    }

    /** A {@link Ui#row}'s forward chevron (its last child). */
    static View forward(LinearLayout row) {
        return row.getChildAt(row.getChildCount() - 1);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Keys and screens (SoundFragment.onChildClick / onRightKeyClick)
    // ---------------------------------------------------------------------------------------------------------

    private void open(int index, int row) {
        if (closing || confirm != null) return;
        lastIndex = index;
        if (row == AudioSession.RESET) {
            showConfirm();
            return;
        }
        Intent i;
        switch (row) {
            case AudioSession.MODE:
                i = new Intent(this, AudioOptionsActivity.class).putExtra(AudioOptionsActivity.WHICH, AudioOptionsActivity.MODE);
                break;
            case AudioSession.SURROUND:
                i = new Intent(this, AudioOptionsActivity.class).putExtra(AudioOptionsActivity.WHICH, AudioOptionsActivity.SURROUND);
                break;
            case AudioSession.DEVICE:
                i = new Intent(this, AudioOptionsActivity.class).putExtra(AudioOptionsActivity.WHICH, AudioOptionsActivity.DEVICE);
                break;
            case AudioSession.OUTPUT_MODE:
                i = new Intent(this, AudioOutputModeActivity.class);
                break;
            default:
                i = new Intent(this, AudioSyncActivity.class);
                break;
        }
        childOpen = true;
        startActivity(i);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (confirm != null) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            return super.onKeyDown(keyCode, event);
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {          // RightBaseFragment: true whatever the row
            View f = getCurrentFocus();
            if (f != null && f.getTag() instanceof Integer && event.getRepeatCount() == 0) {
                int row = (Integer) f.getTag();
                if (AudioSession.rightOpens(row)) open(panel.list.indexOfChild(f), row);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (confirm != null) {
            closeConfirm();          // ConfirmWindow: Back = Cancel
            return;
        }
        if (closing) return;
        closing = true;              // Back just closes: no write (VAVA writes nothing on Back)
        super.onBackPressed();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Reset confirm (VAVA ConfirmWindow): the menu hides; a small glass card in the middle of the screen (720 wide,
    // rounded 48): the tip 28 px primary ink, then the items Reset, Cancel as pills (white 10 %, the white pill with
    // dark text while focused). Reset has the focus.
    // ---------------------------------------------------------------------------------------------------------

    private void showConfirm() {
        sideView().setVisibility(View.INVISIBLE);
        description.hide();
        FrameLayout w = new FrameLayout(this);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(card, 48);
        int pad = Ui.px(this, 48);
        card.setPadding(pad, pad, pad, Ui.px(this, 36));
        Ui.noClip(card);   // the focused button grows past the padding (like the General and Network confirms)
        TextView tip = new TextView(this);
        tip.setText(R.string.audio_reset_tip);
        tip.setTextColor(Ui.INK_ON);
        tip.setGravity(Gravity.CENTER);
        Ui.text(tip, 28, 500);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.bottomMargin = Ui.px(this, 40);
        card.addView(tip, tp);
        View reset = confirmItem(card, R.string.audio_reset);
        View cancel = confirmItem(card, R.string.audio_cancel);
        reset.setOnClickListener(x -> {
            if (confirm == null) return;
            closeConfirm();
            reset(true);
        });
        cancel.setOnClickListener(x -> closeConfirm());
        w.addView(card, new FrameLayout.LayoutParams(Ui.px(this, 720), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        panel.root.addView(w, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        confirm = w;
        reset.requestFocus();
    }

    private View confirmItem(LinearLayout parent, int text) {
        TextView item = new TextView(this);
        item.setText(text);
        item.setGravity(Gravity.CENTER);
        Ui.text(item, 30, 600);
        item.setTextColor(Ui.buttonInk());
        item.setFocusable(true);
        item.setClickable(true);
        item.setBackground(Ui.buttonBg(this, Ui.fx(this, 44)));
        item.setStateListAnimator(Ui.focusScale(item, Ui.ROW_SCALE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 88));
        lp.bottomMargin = Ui.px(this, 12);
        parent.addView(item, lp);
        return item;
    }

    private void closeConfirm() {
        if (confirm == null) return;
        panel.root.removeView(confirm);
        confirm = null;
        Ui.reveal(sideView(), lastIndex >= 0 && lastIndex < panel.list.getChildCount() ? panel.list.getChildAt(lastIndex) : null);
    }

    /**
     * VAVA's Reset: ConfirmWindow.resetSound (three Settings values), then SoundFragment.onConfirm:
     * setDeviceStateLocked(0) and the menu closes ({@code finish}; the hook keeps it open for its undo).
     */
    private void reset(boolean finish) {
        if (session.values() == null) return;
        session.resetting();
        resetHdmiSystemAudio = hdmiSystemAudio;
        resetHdmiArc = hdmiArc;
        if (finish) closing = true;
        final Context app = getApplicationContext();
        final int[] r = AudioSession.resetValues();
        worker().post(() -> {
            ContentResolver cr = app.getContentResolver();
            Log.i(TAG, "audio reset (VAVA resetSound, then Built-in Speaker)");
            put(cr, AudioModeSession.KEY, r[0]);
            put(cr, AudioDeviceSession.KEY, r[1]);
            put(cr, AudioSyncSession.KEY, r[2]);
            put(cr, SurroundSession.KEY, r[3]);
            SetupTvService.applySurround(app);
            runDevice(app, AudioDeviceSession.steps(AudioDeviceSession.BUILT_IN), guard);
            Log.i(TAG, "audio reset done");
            main().post(() -> {
                if (finish) finish();
                else load();
            });
        });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Test hook
    // ---------------------------------------------------------------------------------------------------------

    /** True only for an intent that came through the permission-protected alias {@code alias}. */
    static boolean viaHook(Intent i, String alias) {
        return i != null && i.getComponent() != null
                && ("org.prism.projector." + alias).equals(i.getComponent().getClassName());
    }

    private void hook(Intent i) {
        if (i.getBooleanExtra("undo", false)) {
            AudioSession.Values back = session.undoReset();
            if (back == null) {
                Log.i(TAG, "audio hook undo: nothing to undo");
                return;
            }
            final Context app = getApplicationContext();
            final int sys = resetHdmiSystemAudio, arc = resetHdmiArc;
            worker().post(() -> {
                ContentResolver cr = app.getContentResolver();
                put(cr, AudioModeSession.KEY, back.style);
                put(cr, AudioSyncSession.KEY, back.sync);
                put(cr, SurroundSession.KEY, back.surround);
                SetupTvService.applySurround(app);
                if (AudioDeviceSession.labelIndex(back.device) == back.device) {
                    runDevice(app, AudioDeviceSession.okSteps(back.device), guard);
                } else {
                    put(cr, AudioDeviceSession.KEY, back.device);
                }
                if (sys != U) put(cr, AudioDeviceSession.SYSTEM_AUDIO, sys);
                if (arc != U) put(cr, AudioDeviceSession.ARC, arc);
                Log.i(TAG, "audio hook undo done");
                main().post(this::load);
            });
            return;
        }
        if (i.getBooleanExtra("reset", false)) {
            Log.i(TAG, "audio hook reset");
            reset(false);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Shared by the audio screens: one worker thread, Settings with a logged read-back, VAVA's device sequence
    // ---------------------------------------------------------------------------------------------------------

    private static Handler worker;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** VAVA's AudioUtils.speakerRunnable: unmute the main speaker 2 s after OPEN_BT_VOICE. */
    private static Runnable speakerLater;

    static synchronized Handler worker() {
        if (worker == null) {
            HandlerThread t = new HandlerThread("Prism-audio");
            t.start();
            worker = new Handler(t.getLooper());
        }
        return worker;
    }

    static Handler main() {
        return MAIN;
    }

    /** Settings.Global int, {@code def} when missing, UNREAD when unreadable. */
    static int readInt(ContentResolver cr, String key, int def) {
        try {
            String s = Settings.Global.getString(cr, key);
            if (s == null) return def;
            return Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            Log.w(TAG, "status " + key + "=unreadable (" + e + ")");
            return U;
        }
    }

    /** Settings.Global.putInt, then reads it back; logs {@code write KEY=V result=ok setting=V}. Worker thread. */
    static boolean put(ContentResolver cr, String key, int v) {
        boolean ok;
        String why = "";
        try {
            ok = Settings.Global.putInt(cr, key, v);
            if (!ok) why = " (putInt returned false)";
        } catch (RuntimeException e) {
            ok = false;
            why = " (" + e + ")";
        }
        int back = readInt(cr, key, U);
        ok = ok && back == v;
        Log.i(TAG, "write " + key + "=" + v + " result=" + (ok ? "ok" : "failed" + why) + " setting="
                + (back == U ? "unreadable" : String.valueOf(back)));
        return ok;
    }

    /** Runs VAVA's device steps in order. Worker thread only. */
    static void runDevice(Context app, List<AudioDeviceSession.Step> steps, HardwareGuard guard) {
        ContentResolver cr = app.getContentResolver();
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceSession.Step s : steps) {
            switch (s.op) {
                case AudioDeviceSession.Step.PUT:
                    put(cr, s.key, s.a);
                    break;
                case AudioDeviceSession.Step.OFF_IF_ON:
                    if (readInt(cr, s.key, 0) == 1) {
                        put(cr, s.key, 0);
                        SystemClock.sleep(AudioDeviceSession.SYSTEM_AUDIO_GAP_MS);
                    }
                    break;
                case AudioDeviceSession.Step.WIRED:
                    try {
                        am.setWiredDeviceConnectionState(s.a, s.b, "", "");
                        Log.i(TAG, "write audio " + s + " result=ok");
                    } catch (RuntimeException e) {
                        Log.w(TAG, "write audio " + s + " result=failed: " + e);
                    }
                    break;
                case AudioDeviceSession.Step.MUTE:
                    guard.audioSetMute(s.a, s.b != 0);
                    break;
                case AudioDeviceSession.Step.BT_CLOSE:
                    if (btVoice(app, false)) cancelSpeakerLater();
                    break;
                case AudioDeviceSession.Step.BT_OPEN_THEN_SPEAKER:
                    if (btVoice(app, true)) {
                        cancelSpeakerLater();
                        speakerLater = () -> guard.audioSetMute(AudioDeviceSession.PATH_MAIN_SPEAKER, false);
                        worker().postDelayed(speakerLater, AudioDeviceSession.SPEAKER_AFTER_BT_MS);
                    } else {
                        guard.audioSetMute(AudioDeviceSession.PATH_MAIN_SPEAKER, false);
                    }
                    break;
                default:
                    break;
            }
        }
    }

    private static void cancelSpeakerLater() {
        if (speakerLater != null) worker().removeCallbacks(speakerLater);
        speakerLater = null;
    }

    /**
     * VAVA's switchBtVoiceState: when a bonded Bluetooth device of an audio class is connected, broadcast
     * OPEN_BT_VOICE / CLOSE_BT_VOICE with that device and return true; else false. Needs BLUETOOTH_CONNECT: when
     * refused it counts as no device (logged), like VAVA's own catch.
     */
    private static boolean btVoice(Context app, boolean open) {
        BluetoothDevice found = null;
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad != null && ad.getConnectionState() == BluetoothAdapter.STATE_CONNECTED) {
                for (BluetoothDevice d : ad.getBondedDevices()) {
                    BluetoothClass c = d.getBluetoothClass();
                    if (d.isConnected() && c != null && AudioDeviceSession.isBtAudio(
                            c.hasService(BluetoothClass.Service.RENDER), c.getDeviceClass())) {
                        found = d;
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "audio bt voice: no Bluetooth check (" + e + "), counted as no device");
            return false;
        }
        if (found == null) {
            Log.i(TAG, "audio bt voice " + (open ? "open" : "close") + ": no connected Bluetooth audio device");
            return false;
        }
        Intent i = new Intent(open ? "android.bluetooth.device.action.OPEN_BT_VOICE"
                : "android.bluetooth.device.action.CLOSE_BT_VOICE");
        i.putExtra(BluetoothDevice.EXTRA_DEVICE, found);
        // VAVA sent it to anyone; it carries a paired device (address, name), so only apps allowed to see Bluetooth
        // devices may receive it, as Android 13 sends its own BluetoothDevice broadcasts (receiver permission).
        app.sendBroadcast(i, android.Manifest.permission.BLUETOOTH_CONNECT);
        Log.i(TAG, "write audio bt voice " + (open ? "open" : "close") + " result=sent");
        return true;
    }
}
