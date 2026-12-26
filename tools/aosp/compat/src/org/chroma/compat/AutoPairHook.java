package org.chroma.compat;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * MediaTek's AutoPair (com.mediatek.autopair, uid system) hands its pairing screens to Prism: where it would add its
 * own full-screen overlay window, Prism's org.prism.projector/.RemotePairActivity opens instead; AutoPair keeps doing
 * the pairing. On Retry, Prism asks for a new scan through the broadcast org.chroma.compat.AUTOPAIR_RESCAN, which this
 * class turns into AutoPair's own scan start. compat/hook-autopair.py adds the calls (patch-vava-apks.sh).
 *
 * <p>What AutoPair does (build/vsmali/AutoPair/com/mediatek/autopair, baksmali of the A9 APK):
 * <ul>
 * <li>AutoPairService.smali:1354 showPairingDeviceInfo(DeviceInfo): handler message 0x11 (MSG_UPDATE_START_PAIRE,
 *     sent by AutoPairBluetoothDevice.createBond, AutoPairBluetoothDevice.smali:671), AutoPairService$2.smali:102.
 *     Inflates bond_start into mView, sets iv_pair_start / tv_pair_start / iv_pair_result, adds the window
 *     (updateDisplay(true), TYPE_SYSTEM_ALERT 0x7d3, FLAG_NOT_FOCUSABLE :1561) unless
 *     isTopActivity(this, "com.smc.gf.bootwizard") (:221). Hook: {@link #handOff} just before that updateDisplay(true)
 *     (smali line 222): AutoPair's window and fields are then built but not added; true = return-void.
 * <li>AutoPairService.smali:1032 showPairedDeviceInfo(DeviceInfo, String) (message 1) and :1186
 *     showPairfailedDeviceInfo(DeviceInfo, String) (message 2): both use iv_pair_start / iv_pair_result without a null
 *     check (:1127, :1295), set by showPairingDeviceInfo before the hand-off point. showPairfailedDeviceInfo first
 *     removes mView from the window manager (removeViewImmediate, :1205), which throws for a view never added. Hook:
 *     {@link #handedOffPaired} / {@link #handedOffFailed} first: true = return-void (Prism shows the result); false
 *     ({@link #prismKeeps}: only a failure after a hand-off to the overlay, once the overlay is gone: Back before the
 *     result, a crash, onStop): it adds AutoPair's window first (updateDisplay(true, mView)), so AutoPair's own result
 *     path runs exactly as when its window had been shown from the start.
 * <li>Timing of a success (why a success is always Prism's): AutoPair broadcasts com.smc.action.BT_PAIRED on the ACL
 *     connection (AutoPairBluetoothDevice.smali:1300, handleDeviceAclConnected) and starts the HID connection on
 *     BONDED (:663, message 0x10000002); its message 1 comes only from OpenConnectionCallback.succeeded()
 *     (AutoPairBluetoothDevice$1.smali:143), called by BluetoothInputDeviceConnector.onInputAdded (:396) once the input
 *     device exists. Setup's remote step and the overlay show success on the HID connection (BT_PAIRED alone shows
 *     nothing since 2026-12-17: it is any device's ACL connection, before the bond); setup moves on 1.5 s later (its
 *     hidden() then sends ACTION_SETUP_STEP off), the overlay closes 1 s later. AutoPair's own success can come after
 *     either: it must not then add its window (bug of 2026-12-17, v9 first setup). Both result methods return before
 *     their resets of is_bonedsucced / is_startbond when Prism keeps the result; those are read only in
 *     updateDisplay's hide branch under mShow, false while the window was never added, so skipping them changes
 *     nothing.
 * <li>AutoPairService.smali:553 hidePairedDeviceInfo (message 3) calls updateDisplay(false, mView), and updateDisplay
 *     (:1488) does nothing on hide while mShow is false (:1623): mShow is only set when the window was
 *     added, so neither needs a guard.
 * <li>AutoPairService.smali:1797 onCreate: creates mBTAutoPair (field AutoPairService.mBTAutoPair,
 *     AutoPairBluetoothDevice) and calls its init(). Hook: {@link #register} before its return-void.
 * <li>Scan start: AutoPairBluetoothDevice.startScan() (AutoPairBluetoothDevice.smali:3285) runs on AutoPair's own
 *     handler thread, field mInternalHandler (android.os.Handler), for message MSG_START_SCAN = 0x10000000
 *     (AutoPairBluetoothDevice$InternalHandler.smali:614-650, it first removes pending 0x10000000);
 *     MSG_STOP_SCAN = 0x10000001 calls stopScan() (:572-608). AutoPair itself sends STOP when classic discovery
 *     starts and START 1 s (0x3e8) after it finishes (AutoPairBluetoothDevice.smali:1182-1258); its onScanFailed sends
 *     START again at once (AutoPairBluetoothDevice$2.smali:71), so a START while its scan already runs would loop on
 *     SCAN_FAILED_ALREADY_STARTED: the rescan sends STOP, then START 1 s later, AutoPair's own pair of messages.
 *     startScan() calls AutoPair's static setDiscoverableTimeout() itself, only when it has no LE scanner yet
 *     (:3339, the first scan after Bluetooth came on; it fails harmlessly on A13, R 3.3); our code never calls it.
 * <li>State: AutoPairStateMachine.getInstance().getState() (AutoPairStateMachine.smali:93, :294), enum
 *     AutoPairStateMachine$PairState {WAITPAIR, BONDING, UNBONDING, CONNECTTING}; AutoPair only acts on a scan result
 *     in WAITPAIR (AutoPairBluetoothDevice$InternalHandler.smali:73). The rescan runs only in WAITPAIR.
 *     OpenConnectionCallback.succeeded() sends message 1 (through mInternalHandler, then the service's handler) and
 *     only then changes to WAITPAIR: WAITPAIR can be read while the success is still on its way.
 * <li>End of a hand-off to setup ({@link #handOffEnds}): one result per attempt, so the hand-off ends with the result
 *     Prism keeps (a second one within {@link #DUPLICATE_MS}, e.g. a timer and a bond callback of the same attempt, is
 *     kept too: {@link #duplicateOfKept}; AutoPair's failure path without its window would throw), or when setup's step
 *     is hidden while AutoPair waits for a remote (checked {@link #IDLE_END_MS} after the step went; a result within
 *     {@link #DUPLICATE_MS} of that end, the success still on its way, is kept too; state unreadable: once the
 *     hand-off is {@link #STALE_MS} old, {@link #idleWaiting}). A failed {@link #handOff} clears both. Otherwise a later attempt that skips {@link #handOff} (VAVA's wizard on top) would have its
 *     results silently dropped.
 * </ul>
 * AutoPair's classes are read by reflection (they are in the app's own dex; this layer is compiled without them).
 */
public final class AutoPairHook {
    private static final String TAG = "ChromaCompat";
    static final String PRISM = "org.prism.projector";
    static final String OVERLAY = "org.prism.projector.RemotePairActivity";
    /** Prism's first setup: while its remote step is on screen it shows the pairing itself. */
    static final String SETUP = "org.prism.projector.SetupActivity";
    static final String ACTION_RESCAN = "org.chroma.compat.AUTOPAIR_RESCAN";
    static final String SENDER_PERMISSION = "android.permission.BLUETOOTH_PRIVILEGED";
    static final int MSG_START_SCAN = 0x10000000;
    static final int MSG_STOP_SCAN = 0x10000001;
    static final long RESCAN_DELAY_MS = 1000;
    static final String EXTRA_DEVICE = "android.bluetooth.device.extra.DEVICE";

    static final String ACTION_SETUP_STEP = "org.chroma.compat.AUTOPAIR_SETUP_STEP";
    static final String EXTRA_ON = "on";
    static final String ACTION_HEADPHONES = "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED";
    /** A result this soon after the start is trusted to the overlay even before it is the top activity. */
    static final long START_GRACE_MS = 2000;
    /** A second result this soon after the one setup kept belongs to the same attempt (AutoPair's timers are 20 s). */
    static final long DUPLICATE_MS = 30000;
    /** After setup's step went, its hand-off ends this much later if AutoPair is still waiting for a remote. */
    static final long IDLE_END_MS = 5000;
    /** AutoPair's state unreadable: the hand-off to setup ends this long after it began (past both 20 s timers). */
    static final long STALE_MS = 60000;

    /** The current attempt was handed to Prism: AutoPair's own result windows stay shut while Prism shows it. */
    private static volatile boolean handed;
    /** Handed to setup's remote step (true) or to the overlay (false). */
    private static volatile boolean toSetup;
    private static volatile long handedAt;
    /** When the result of a setup hand-off was kept (the hand-off then ended), -1 when none since the last hand-off. */
    private static volatile long keptAt = -1;
    /** Setup's "Connect remote" step is on screen (Prism's broadcast ACTION_SETUP_STEP); honoured only with setup on top. */
    private static volatile boolean setupStep;

    private AutoPairHook() {}

    /**
     * Called in AutoPairService.showPairingDeviceInfo just before AutoPair adds its window. True: Prism shows this attempt
     * (setup's remote step when it is on screen, else the overlay) and AutoPair adds nothing. False: Prism's overlay
     * cannot be started (missing, disabled, error): AutoPair's own code runs unchanged. (VAVA's wizard on top never gets
     * here: AutoPair's own check skips the window before this point.)
     */
    public static boolean handOff(Object service, Object deviceInfo) {
        try {
            Context c = (Context) service;
            if (setupRemoteStepOnTop(c)) {
                hand(true);
                Log.i(TAG, "autopair UI left to Prism setup (its remote step)");
                return true;
            }
            Intent i = new Intent().setComponent(new ComponentName(PRISM, OVERLAY))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (c.getPackageManager().resolveActivity(i, 0) == null) {
                Log.i(TAG, "autopair UI: Prism overlay not available, AutoPair's own shown");
                unhand();
                return false;
            }
            Object d = deviceInfo == null ? null : deviceInfo.getClass().getMethod("getDevice").invoke(deviceInfo);
            if (d instanceof android.os.Parcelable) i.putExtra(EXTRA_DEVICE, (android.os.Parcelable) d);
            c.startActivity(i);
            hand(false);
            Log.i(TAG, "autopair UI handed to Prism");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "autopair UI: hand-off failed, AutoPair's own shown: " + t);
            unhand();
            return false;
        }
    }

    /** Not handed: AutoPair's own window shows this attempt and its results are its own (none taken as a duplicate). */
    private static void unhand() {
        handed = false;
        keptAt = -1;
    }

    private static void hand(boolean setup) {
        toSetup = setup;
        handedAt = SystemClock.elapsedRealtime();
        keptAt = -1;
        handed = true;
    }

    /** Called first in showPairedDeviceInfo (AutoPair's success): see {@link #handedOff}. */
    public static boolean handedOffPaired(Object service) {
        return handedOff(service, true);
    }

    /** Called first in showPairfailedDeviceInfo (AutoPair's failure): see {@link #handedOff}. */
    public static boolean handedOffFailed(Object service) {
        return handedOff(service, false);
    }

    /**
     * Whether Prism keeps a result of the current attempt (true: AutoPair shows nothing). Not handed: never (Prism was
     * not available, AutoPair's own windows). Handed to setup: always, also once setup has moved on (its step shows
     * Paired only on the HID connection and every failure while it is on screen; a result after it moved on belongs to
     * an attempt the user skipped, and AutoPair's window must not cover the next steps). Handed to the overlay: a
     * success always (the overlay showed it on the HID connection, before AutoPair's own, and closes itself after 1 s);
     * a failure while the overlay still shows the attempt, else AutoPair's own (the overlay never closes itself on a
     * failure: gone means it was left before the result).
     */
    static boolean prismKeeps(boolean handed, boolean toSetup, boolean success, boolean overlayShows) {
        if (!handed) return false;
        return toSetup || success || overlayShows;
    }

    /**
     * Whether a hand-off ends now (handed cleared). Only a hand-off to setup: with the result Prism kept, or with setup's
     * step no longer shown while AutoPair waits for a remote (no attempt in flight). The overlay's ends at the next
     * {@link #handOff} or at AutoPair's own result ({@link #handedOff}).
     */
    static boolean handOffEnds(boolean handed, boolean toSetup, boolean resultKept, boolean stepShown,
            boolean autoPairWaiting) {
        if (!handed || !toSetup) return false;
        return resultKept || (!stepShown && autoPairWaiting);
    }

    /**
     * For the idle end: AutoPair waits for a remote (WAITPAIR), or its state is unreadable (null) and the hand-off began
     * at least {@link #STALE_MS} ago.
     */
    static boolean idleWaiting(String state, long sinceHandOffMs) {
        return "WAITPAIR".equals(state) || (state == null && sinceHandOffMs >= STALE_MS);
    }

    /** A result after setup's kept one with no hand-off since, within {@link #DUPLICATE_MS}: the same attempt's. */
    static boolean duplicateOfKept(boolean handed, long keptAt, long now) {
        return !handed && keptAt >= 0 && now - keptAt >= 0 && now - keptAt < DUPLICATE_MS;
    }

    /**
     * True while Prism keeps the result ({@link #prismKeeps}). Otherwise the hand-off ends here: AutoPair's window is
     * added now and false lets AutoPair's own result code run on it, so the user always gets the result.
     */
    private static boolean handedOff(Object service, boolean success) {
        if (!handed) {
            if (!duplicateOfKept(false, keptAt, SystemClock.elapsedRealtime())) return false;
            Log.i(TAG, "autopair UI: " + (success ? "success" : "failure") + " after setup's kept result, kept too");
            return true;
        }
        Context c = (Context) service;
        boolean overlayShows = false;
        if (!toSetup && !success) {
            ComponentName top;
            overlayShows = SystemClock.elapsedRealtime() - handedAt < START_GRACE_MS
                    || ((top = top(c)) != null && OVERLAY.equals(top.getClassName()));
        }
        if (prismKeeps(true, toSetup, success, overlayShows)) {
            Log.i(TAG, "autopair UI: " + (success ? "success" : "failure") + " kept by Prism "
                    + (toSetup ? "setup" + (setupRemoteStepOnTop(c) ? "" : " (step no longer shown)") : "overlay"));
            if (handOffEnds(true, toSetup, true, false, false)) {
                keptAt = SystemClock.elapsedRealtime();
                handed = false;
            }
            return true;
        }
        handed = false;
        try {
            Object view = field(service, "mView");
            Method add = service.getClass().getDeclaredMethod("updateDisplay", boolean.class,
                    android.widget.LinearLayout.class);
            add.setAccessible(true);
            add.invoke(service, true, view);
            Log.i(TAG, "autopair UI: Prism no longer shows the attempt, AutoPair's own result shown");
            return false;
        } catch (Throwable t) {
            // without its window AutoPair's failure path would throw (removeViewImmediate): stay quiet instead
            Log.w(TAG, "autopair UI: own window not added, result not shown: " + t);
            return true;
        }
    }

    private static boolean setupRemoteStepOnTop(Context c) {
        if (!setupStep) return false;
        ComponentName top = top(c);
        return top != null && SETUP.equals(top.getClassName());
    }

    /**
     * Called at the end of AutoPairService.onCreate: Prism's Retry asks for a new scan through ACTION_RESCAN; setup's
     * remote step says when it is on screen through ACTION_SETUP_STEP.
     */
    public static void register(final Object service) {
        try {
            Context c = (Context) service;
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent i) {
                    if (ACTION_SETUP_STEP.equals(i.getAction())) {
                        setupStep = i.getBooleanExtra(EXTRA_ON, false);
                        Log.i(TAG, "autopair: setup remote step " + (setupStep ? "shown" : "hidden"));
                        if (!setupStep) endIdleSetupHandOff(service);
                    } else if (ACTION_HEADPHONES.equals(i.getAction())) {
                        // stop, then a start that scanWait puts off until the headphones are gone
                        if (i.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, 0)
                                == android.bluetooth.BluetoothProfile.STATE_CONNECTED) rescan(service);
                    } else {
                        rescan(service);
                    }
                }
            }, filter(), SENDER_PERMISSION, null);
        } catch (Throwable t) {
            Log.w(TAG, "autopair rescan receiver not registered: " + t);
        }
    }

    /**
     * Setup's step went: {@link #IDLE_END_MS} later, if no new hand-off came, the step is still gone and AutoPair waits
     * for a remote, the hand-off to setup ends ({@link #handOffEnds}).
     */
    private static void endIdleSetupHandOff(final Object service) {
        if (!handed || !toSetup) return;
        final long at = handedAt;
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (handedAt != at || !handed || setupStep) return;
                String st = state(service);
                long since = SystemClock.elapsedRealtime() - at;
                if (st == null && since < STALE_MS) {        // unreadable: try again once the hand-off is stale
                    h.postDelayed(this, STALE_MS - since);
                    return;
                }
                if (handOffEnds(handed, toSetup, false, setupStep, idleWaiting(st, since))) {
                    // a success still on its way (message 1 is sent just before WAITPAIR, through two handlers) is
                    // then taken as a duplicate of this attempt, not shown by AutoPair over a later step
                    keptAt = SystemClock.elapsedRealtime();
                    handed = false;
                    Log.i(TAG, "autopair UI: setup step gone, no attempt in flight (" + st + "): hand-off ended");
                }
            }
        }, IDLE_END_MS);
    }

    /** AutoPairStateMachine's state name (WAITPAIR, BONDING, UNBONDING, CONNECTTING), or null when unreadable. */
    private static String state(Object service) {
        try {
            ClassLoader l = service.getClass().getClassLoader();
            Class<?> sm = Class.forName("com.mediatek.autopair.AutoPairStateMachine", false, l);
            Object m = sm.getMethod("getInstance").invoke(null);
            Object st = m == null ? null : sm.getMethod("getState").invoke(m);
            return st instanceof Enum ? ((Enum<?>) st).name() : String.valueOf(st);
        } catch (Throwable t) {
            Log.w(TAG, "autopair state unreadable: " + t);
            return null;
        }
    }

    /** ScanCallback.SCAN_FAILED_ALREADY_STARTED. */
    static final int SCAN_FAILED_ALREADY_STARTED = 1;

    /**
     * First call of AutoPairBluetoothDevice.startScan (hook-autopair.py mask 4). True while a classic discovery runs
     * (another screen looks for devices): AutoPair then puts its start off by 2 s instead of setting its LE scan up.
     * During a discovery this controller refuses the LE scan commands (COMMAND_DISALLOWED) and the Android 13 stack
     * aborts on that answer, which also disconnected the remote (UI walk B1, 2026-12-19). AutoPair itself already
     * stops its scan when a discovery starts and starts it 1 s after one ends; only a start already queued (its retry
     * loop, a 2 s re-check, Prism's rescan) could land inside one. False on any error: AutoPair's own code runs.
     */
    public static boolean scanWait() {
        try {
            android.bluetooth.BluetoothAdapter a = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (a == null) return false;
            boolean discovery = a.isDiscovering();
            boolean wait = discovery || (headphones(a) && remotePaired(a));
            if (wait && logWait()) {
                Log.i(TAG, "autopair scan put off: " + (discovery ? "a discovery runs" : "headphones are connected"));
            }
            return wait;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Headphones and a paired remote: no search for a new remote. AutoPair's scan never ends (balanced: a quarter of the
     * radio's time), and the sound of the headphones goes over the same radio (cuts seen on 2026-12-25).
     */
    private static boolean headphones(android.bluetooth.BluetoothAdapter a) {
        return a.getProfileConnectionState(android.bluetooth.BluetoothProfile.A2DP)
                == android.bluetooth.BluetoothProfile.STATE_CONNECTED;
    }

    private static boolean remotePaired(android.bluetooth.BluetoothAdapter a) {
        for (android.bluetooth.BluetoothDevice d : a.getBondedDevices()) {
            if (isRemote(d.getName())) return true;
        }
        return false;
    }

    /** The two names AutoPair searches for (AutoPairConfig.mPairedDeviceName). */
    static boolean isRemote(String name) {
        return "VAVA Remote".equals(name) || "PROJECTOR-RCU-B1".equals(name);
    }

    private static volatile long lastWaitLog;

    /** At most one "put off" line a minute (the re-check runs every 2 s during a discovery). */
    private static boolean logWait() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastWaitLog < 60000) return false;
        lastWaitLog = now;
        return true;
    }

    /**
     * First call of AutoPairBluetoothDevice$2.onScanFailed (mask 4): false = AutoPair does not start its scan again.
     * SCAN_FAILED_ALREADY_STARTED means its scan (same callback) runs: AutoPair's at-once retry then failed the same
     * way forever, ~140 times a second (78 % of the log, ~17 % CPU; UI walk S20). Other errors keep AutoPair's retry.
     */
    public static boolean scanRetry(int errorCode) {
        return retries(errorCode);
    }

    static boolean retries(int errorCode) {
        return errorCode != SCAN_FAILED_ALREADY_STARTED;
    }

    /** AutoPair's own scan start (stop, then start 1 s later, on its handler thread), only while it waits for a remote. */
    static void rescan(Object service) {
        try {
            String state = state(service);
            if (!"WAITPAIR".equals(state)) {
                Log.i(TAG, "autopair rescan ignored (" + state + ")");
                return;
            }
            Object bt = field(service, "mBTAutoPair");
            Object h = bt == null ? null : field(bt, "mInternalHandler");
            if (!(h instanceof Handler)) {
                Log.i(TAG, "autopair rescan ignored (no scan handler)");
                return;
            }
            Handler handler = (Handler) h;
            handler.removeMessages(MSG_START_SCAN);
            handler.sendEmptyMessage(MSG_STOP_SCAN);
            handler.sendEmptyMessageDelayed(MSG_START_SCAN, RESCAN_DELAY_MS);
            Log.i(TAG, "autopair rescan");
        } catch (Throwable t) {
            Log.w(TAG, "autopair rescan failed: " + t);
        }
    }

    private static IntentFilter filter() {
        IntentFilter f = new IntentFilter(ACTION_RESCAN);
        f.addAction(ACTION_SETUP_STEP);
        f.addAction(ACTION_HEADPHONES);
        return f;
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException ignored) {
                // superclass next
            }
        }
        throw new NoSuchFieldException(name);
    }

    /** The top activity, as AutoPair's own isTopActivity reads it (getRunningTasks(1); AutoPair holds REAL_GET_TASKS). */
    private static ComponentName top(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningTaskInfo> t = am.getRunningTasks(1);
            return t == null || t.isEmpty() ? null : t.get(0).topActivity;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
