package org.prism.projector;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.DeadObjectException;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.smc.android.aidl.IFanService;
import com.smc.android.aidl.IMotorService;
import com.smc.android.aidl.IProjectorService;
import com.smc.android.aidl.ISmcService;
import com.smc.android.aidl.MotorFocusParameters;
import com.smc.android.aidl.TrapezoidSetting;

import com.mediatek.twoworlds.tv.TVNative;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.prism.projector.core.AudioDeviceSession;
import org.prism.projector.core.CoolDown;
import org.prism.projector.core.FanHold;
import org.prism.projector.core.AudioSyncSession;
import org.prism.projector.core.AudioValueSession;
import org.prism.projector.core.FocusSession;
import org.prism.projector.core.FocusStep;
import org.prism.projector.core.HeatLock;
import org.prism.projector.core.KeystoneSession;
import org.prism.projector.core.HeatGate;
import org.prism.projector.core.LightDim;
import org.prism.projector.core.LightPlan;
import org.prism.projector.core.LightPresets;
import org.prism.projector.core.ImageValues;
import org.prism.projector.core.ProjectionMode;
import org.prism.projector.core.TemperatureReply;
import org.prism.projector.core.VavaFanCurve;

/**
 * The only door to VAVA's SmcService (ServiceManager "SmcService" → ISmcService → IProjectorService /
 * IFanService / IMotorService). Reads of stored values, event registration, and two writes: {@link #setProjectionMode}
 * (Task 6) and {@link #focusStep} (Task 7: one motor focus step, exactly VAVA's focus screen's call).
 * Task 8 adds the keystone calls of VAVA's keystone screen: {@link #setKeystone} / {@link #resetKeystone}
 * (IProjectorService.setTrapzoidCorrection, modes 0/1/3/5 only, limited by KeystoneLimits).
 * Task 9 adds {@link #setLight}: VAVA's light preset command (setGeneralStrCmd with a LightPresets row only),
 * refused while the heat lock is on.
 * The cool-down before a restart ({@link CoolDownGate}) adds {@link #holdFansAsync} / {@link #releaseFansAsync}:
 * MonitorService's own fan call (IFanService.setFanSpeed on fans 2 and 4) at {@link CoolDown#FAN_PERCENT}, never
 * lowered, and VAVA's value given back ({@link FanHold}), decided from VAVA's fan curve followed from the readings
 * ({@link VavaFanCurve}), never from the fan read (getFanSpeed answers RPM, setFanSpeed takes a percent).
 * It also dims the light to {@link LightDim#LEVEL} during the cool-down and gives it back ({@link #dimLightAsync},
 * {@link #restoreLightAsync}, {@link #restorePendingLight}): through {@link #setLight} only (the light screen's
 * slider and mode requests), never another light call.
 * No request that goes down to the MCU/DDP through the vendor projector HAL (versions, MCU temperature, fan
 * duty/RPM, saved DC index: VAVA's own apps never call those). tools/tests/test_smc_interface.py ImportRule lists
 * what may be called here.
 *
 * <p>Temperatures come passively: MonitorService sends {@code AT+Temperature?} every 5 s and SmcService gives the
 * reply (event what=0) to every registered client, us included.
 *
 * <p>Every service call runs on one worker thread, one at a time; results and events reach listeners on the main
 * thread. Every reading is logged as {@code Prism: status <name>=<value>}. When SmcService dies
 * (DeadObjectException or the binder no longer alive), the guard forgets it, resets the heat lock, tells the
 * listeners, sends nothing, and looks for the service again every {@link #RETRY_MS} while a screen is open. Any
 * other error is logged and that reading is shown as unreadable; it never counts as a death.
 */
public final class HardwareGuard {
    static final String TAG = EventClient.TAG;
    private static final String SERVICE = "SmcService";
    static final long RETRY_MS = 2000;

    /** What {@link #readStatus} returns. A field is null (or -1 for projectionMode) when it could not be read. */
    public static final class Status {
        public int[] fanSpeeds;
        /** The mode in use: Settings.Global projection_mode, missing = 0 (VAVA's screen does the same). -1 when unreadable. */
        public int projectionMode = -1;
        /** IProjectorService.getProjectionMirrorType: this HAL always says 0, so it is logged (INFO) and never used. */
        public int projectionGetter = -1;
        /** TrapezoidSetting in parcel order: CoordinatesIndex, then the 18 coordinates (MiddleX/Y at 9, 10). */
        public int[] keystone;
    }

    /** Main-thread callbacks; all optional. */
    public interface Listener {
        default void onServiceChanged(boolean available) {}
        /** {cw, dmd, red, green, blue, env}, negative = sensor error or missing. */
        default void onTemperatures(int[] values) {}
    }

    static final String[] KEYSTONE_NAMES = {"CoordinatesIndex", "TopLeftX", "TopLeftY", "TopMiddleX", "TopMiddleY",
        "TopRightX", "TopRightY", "LeftMiddleX", "LeftMiddleY", "MiddleX", "MiddleY", "RightMiddleX", "RightMiddleY",
        "BottomLeftX", "BottomLeftY", "BottomMiddleX", "BottomMiddleY", "BottomRightX", "BottomRightY"};

    private static HardwareGuard instance;

    public static synchronized HardwareGuard get(Context context) {
        if (instance == null) instance = new HardwareGuard(context.getApplicationContext());
        return instance;
    }

    /** At most one projection write per this long (writes wait their turn, in order). */
    static final long WRITE_GAP_MS = 1000;
    static final String PROJECTION_KEY = "projection_mode";

    /** What a projection write did. */
    public static final class WriteResult {
        public final int mode;
        public final boolean ok;
        public final int readBack;       // getProjectionMirrorType after the write: logged only (always 0 on this HAL), -1 when unreadable
        public final int setting;        // Settings.Global projection_mode, -1 when unreadable
        public final String text;

        WriteResult(int mode, boolean ok, int readBack, int setting, String text) {
            this.mode = mode;
            this.ok = ok;
            this.readBack = readBack;
            this.setting = setting;
            this.text = text;
        }
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final EventClient client;
    // Changed on the worker only (readings, reset); the worker's light send holds it; any thread reads heat.view()
    private final HeatGate heat = new HeatGate(SystemClock::elapsedRealtime);
    private final List<Listener> listeners = new ArrayList<>();      // main thread only
    private Runnable deathListener;                                    // main thread only

    // worker thread only
    private IBinder smcBinder;
    private IProjectorService projector;
    private IFanService fan;
    private IMotorService motor;       // null when SmcService gave none: focus steps are then refused
    private boolean registered;
    private boolean wanted;          // a screen is open: keep the event registration and retry after a death
    private final IBinder.DeathRecipient death = this::onBinderDied;
    private final Runnable reconnect = this::connect;
    /**
     * After the last screen closes, the temperature events are kept this long (user 2026-12-20: a light change
     * right after opening the light menu was held or refused while the heat lock waited for 3 fresh readings, so
     * it took two tries). Reopening a screen within this time finds the lock already open. Worker thread.
     */
    static final long LINGER_MS = 10 * 60 * 1000;
    private final Runnable release = this::releaseEvents;

    /** The linger time is over with no screen open: unregister from SmcService. Worker thread. */
    private void releaseEvents() {
        wanted = false;
        worker.removeCallbacks(reconnect);
        unregister();
    }

    private volatile boolean available;
    private boolean warningSignal;     // worker thread only: the last TempWarningActivity check (logged on change)
    // main thread only
    private int[] lastTemperatures;
    private long lastTemperatureMs = -1;

    private FanHold[] fanHolds;        // worker thread only: the cool-down's fans, null when none is held
    private final VavaFanCurve curve = new VavaFanCurve();   // worker thread only: fed every reading (onInfo)
    private long lastWriteRanMs;       // worker thread only (SystemClock.elapsedRealtime), 0 = none yet
    private int[] lastKeystoneRead;    // worker thread only: the last getTrapzoidCorrection (parcel order), or null

    private HardwareGuard(Context context) {
        this.context = context;
        HandlerThread t = new HandlerThread("Prism-guard");
        t.start();
        worker = new Handler(t.getLooper());
        // Events other apps asked for (fan, DC index, versions) still reach every client: only logged here.
        client = new EventClient(new EventClient.Sink() {
            @Override
            public void onGeneralInfo(String text) {
                onInfo(text);
            }

            @Override
            public void onFanAndTemperature(boolean rpm, int fan0, int fan1, int fan2, int temperature) {
                log(rpm ? "fanRpm" : "fanDuty", fan0 + "," + fan1 + "," + fan2 + "," + temperature);
            }

            @Override
            public void onSavedDcIndex(int systemMode, int dcIndex) {
                log("savedDcIndex", systemMode + "," + dcIndex);
            }

            @Override
            public void onOtherEvent(int what, String text) {
                log("event" + what, text);
            }
        });
        worker.post(this::connect);
    }

    static void log(String name, Object value) {
        Log.i(TAG, "status " + name + "=" + value);
    }

    static String join(int[] v) {
        if (v == null) return "null";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) b.append(',');
            b.append(v[i]);
        }
        return b.toString();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Service connection (worker thread)
    // ---------------------------------------------------------------------------------------------------------

    private boolean connect() {
        if (projector != null) return true;
        try {
            IBinder b = ServiceManager.checkService(SERVICE);
            if (b == null || !b.isBinderAlive()) return retry();
            ISmcService smc = ISmcService.Stub.asInterface(b);
            IProjectorService p = smc.getIProjectorService();
            IFanService f = smc.getIFanService();
            IMotorService m = smc.getIMotorService();      // a getter only: nothing reaches the motor
            if (p == null) return retry();
            b.linkToDeath(death, 0);
            smcBinder = b;
            projector = p;
            fan = f;
            motor = m;
        } catch (RemoteException | RuntimeException e) {
            // nothing to forget yet; only getI*Service was asked, so a retry sends nothing to the hardware
            Log.w(TAG, "SmcService not reachable: " + e);
            return retry();
        }
        available = true;
        main.post(() -> {
            log("service", "available");
            for (Listener l : new ArrayList<>(listeners)) l.onServiceChanged(true);
        });
        if (wanted) register();
        return true;
    }

    private boolean retry() {
        if (wanted) {
            worker.removeCallbacks(reconnect);
            worker.postDelayed(reconnect, RETRY_MS);
        }
        return false;
    }

    private void onBinderDied() {
        worker.post(() -> lost(null));
    }

    /** True when {@code e} means SmcService is gone: then the guard forgets it (on the worker). */
    private boolean deadOn(Exception e) {
        IBinder b = smcBinder;
        boolean dead = e instanceof DeadObjectException || b == null || !b.isBinderAlive();
        if (dead) {
            if (Looper.myLooper() == worker.getLooper()) lost(e); else worker.post(() -> lost(e));
        }
        return dead;
    }

    /** The service is gone: forget it, tell the screens, look for it again. Worker thread. */
    private void lost(Exception why) {
        if (projector == null && smcBinder == null) return;
        if (smcBinder != null) {
            try {
                smcBinder.unlinkToDeath(death, 0);
            } catch (RuntimeException ignored) {
                // already dead
            }
        }
        smcBinder = null;
        projector = null;
        fan = null;
        motor = null;
        registered = false;    // the dead service's client list died with it
        available = false;
        heat.reset();          // worker thread (lost runs there)
        main.post(() -> {
            lastTemperatures = null;
            lastTemperatureMs = -1;
            log("service", "not available" + (why == null ? "" : " (" + why + ")"));
            logLock();
            if (deathListener != null) deathListener.run();
            for (Listener l : new ArrayList<>(listeners)) l.onServiceChanged(false);
        });
        retry();
    }

    private void register() {
        if (registered || projector == null) return;
        try {
            projector.addClient(client);
            registered = true;
            log("events", "registered");
        } catch (RemoteException | RuntimeException e) {
            if (!deadOn(e)) log("events", "not registered (" + e + ")");
        }
    }

    private void unregister() {
        if (!registered || projector == null) {
            registered = false;
            return;
        }
        try {
            projector.removeClient(client);
            log("events", "unregistered");
        } catch (RemoteException | RuntimeException e) {
            if (!deadOn(e)) Log.w(TAG, "removeClient: " + e);
        }
        registered = false;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------------------------

    public boolean available() {
        return available;
    }

    /** Called (main thread) each time the service dies. */
    public void setDeathListener(Runnable r) {
        deathListener = r;
    }

    /** A screen opens: register for events (and keep looking for the service while it is missing). Main thread. */
    public void start(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
        worker.post(() -> {
            worker.removeCallbacks(release);     // a screen within the linger time: keep the registration
            wanted = true;
            // already connected / registered: say so again (a fresh connect logs it itself), so every screen open is self-describing
            boolean was = projector != null, wasRegistered = registered;
            if (connect()) {
                if (was) log("service", "available");
                if (wasRegistered) log("events", "registered");
                register();
            }
        });
    }

    /** A screen closes: when none is left, unregister from SmcService {@link #LINGER_MS} later. Main thread. */
    public void stop(Listener l) {
        listeners.remove(l);
        if (!listeners.isEmpty()) return;
        worker.post(() -> {
            worker.removeCallbacks(release);
            worker.postDelayed(release, LINGER_MS);
        });
    }

    /**
     * Reads the projector's state: projection mode (Settings.Global, as VAVA's screen; the HAL getter is only logged),
     * keystone (SmcService's stored values), and, with
     * {@code withFans}, the fan speeds (IFanService.getFanSpeeds, which MonitorService itself polls). Blocking
     * binder calls, never on the main thread (refused there). Null when the service is not available.
     */
    public Status readStatus(boolean withFans) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "readStatus on the main thread refused", new IllegalStateException());
            return null;
        }
        IProjectorService p = projector;
        IFanService f = fan;
        if (p == null) {
            log("service", "not available");
            return null;
        }
        Status s = new Status();
        try {
            s.projectionMode = Settings.Global.getInt(context.getContentResolver(), PROJECTION_KEY, 0);
            log("projectionMode", s.projectionMode);
        } catch (RuntimeException e) {
            log("projectionMode", "unreadable (" + e + ")");
        }
        try {
            s.projectionGetter = p.getProjectionMirrorType();
            log("projectionGetter", s.projectionGetter);      // INFO only
        } catch (RemoteException | RuntimeException e) {
            if (deadOn(e)) return null;
            log("projectionGetter", "unreadable (" + e + ")");
        }
        try {
            s.keystone = keystone(p.getTrapzoidCorrection());
            if (s.keystone != null) lastKeystoneRead = s.keystone.clone();
            log("keystone", join(s.keystone));
            if (s.keystone != null) {
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < s.keystone.length; i++) {
                    if (i > 0) b.append(',');
                    b.append(KEYSTONE_NAMES[i]).append(':').append(s.keystone[i]);
                }
                log("keystoneNamed", b);
                log("keystoneMiddle", s.keystone[9] + "," + s.keystone[10]);
            }
        } catch (RemoteException | RuntimeException e) {
            if (deadOn(e)) return null;
            log("keystone", "unreadable (" + e + ")");
        }
        if (withFans && f != null) {
            try {
                s.fanSpeeds = f.getFanSpeeds();
                log("fanSpeeds", join(s.fanSpeeds));
            } catch (RemoteException | RuntimeException e) {
                if (deadOn(e)) return null;
                log("fanSpeeds", "unreadable (" + e + ")");
            }
        }
        return s;
    }

    /** {@link #readStatus} on the worker; {@code done} gets the result (or null) on the main thread. */
    public void readStatusAsync(boolean withFans, Consumer<Status> done) {
        worker.post(() -> {
            Status s = readStatus(withFans);
            main.post(() -> done.accept(s));
        });
    }

    /**
     * Sets the projection mode the way VAVA's projection screen does (ProjectionFragment.onOptionClick): first
     * Settings.Global {@code projection_mode} = mode, then IProjectorService.setProjectionMirrorType(mode). Then
     * reads the Settings value back: ok when it equals the mode (the HAL getter is only logged: this HAL always says
     * 0). Worker thread only (refused on the main thread). The value must be one of VAVA's four. Every write is logged
     * as {@code Prism: write projection_mode=N result=...} with the stored value and the getter.
     */
    public WriteResult setProjectionMode(int mode) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "setProjectionMode on the main thread refused", new IllegalStateException());
            return new WriteResult(mode, false, -1, -1, "refused: main thread");
        }
        if (!ProjectionMode.isValid(mode)) return done(new WriteResult(mode, false, -1, -1, "refused: not a projection mode"));
        IProjectorService p = projector;
        if (p == null) return done(new WriteResult(mode, false, -1, -1, "refused: service not available"));
        // the gap is kept here, on the worker, from the time the last write actually ran
        long wait = lastWriteRanMs + WRITE_GAP_MS - SystemClock.elapsedRealtime();
        if (lastWriteRanMs > 0 && wait > 0) SystemClock.sleep(wait);
        android.content.ContentResolver cr = context.getContentResolver();
        String previous = null;
        try {
            previous = Settings.Global.getString(cr, PROJECTION_KEY);
        } catch (RuntimeException e) {
            return done(new WriteResult(mode, false, -1, -1, "refused: cannot read the current setting: " + e));
        }
        try {
            if (!Settings.Global.putInt(cr, PROJECTION_KEY, mode)) {
                lastWriteRanMs = SystemClock.elapsedRealtime();
                return done(new WriteResult(mode, false, -1, -1, "failed: Settings.Global.putInt returned false (nothing sent to the hardware)"));
            }
            p.setProjectionMirrorType(mode);
        } catch (RemoteException | RuntimeException e) {
            // the hardware kept its old mode: put the old Settings value back so both agree
            boolean back = true;
            try {
                Settings.Global.putString(cr, PROJECTION_KEY, previous);
            } catch (RuntimeException e2) {
                back = false;
                Log.e(TAG, "projection_mode: previous value not put back: " + e2);
            }
            lastWriteRanMs = SystemClock.elapsedRealtime();
            deadOn(e);
            return done(new WriteResult(mode, false, -1, -1, "failed: " + e + (back ? " (setting put back to " + previous + ")" : " (SETTING NOT PUT BACK, was " + previous + ")")));
        }
        lastWriteRanMs = SystemClock.elapsedRealtime();
        // The Settings write and the binder call went through. ok = the Settings value read back equals the mode;
        // the getter is logged for information only (this HAL always answers 0).
        int getter = -1, setting = -1;
        boolean died = false;
        try {
            getter = p.getProjectionMirrorType();
        } catch (RemoteException | RuntimeException e) {
            died = deadOn(e);
        }
        try {
            setting = Settings.Global.getInt(cr, PROJECTION_KEY, -1);
        } catch (RuntimeException ignored) {
            // stays -1
        }
        boolean ok = setting == mode;
        return done(new WriteResult(mode, ok, getter, setting, (ok ? "ok" : "failed: stored value differs") + " setting=" + setting + " getter=" + getter
                + (died ? " (service died after the write)" : "")));
    }

    private static WriteResult done(WriteResult r) {
        Log.i(TAG, "write projection_mode=" + r.mode + " result=" + r.text);
        return r;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Audio: VAVA's two calls to the MediaTek factory audio HAL (HIDL), with VAVA's parcels. Allow-list (also in
    // tools/tests/test_smc_interface.py AudioHal): set_mute (0x14) on the four paths VAVA's Output Device uses,
    // set_speaker_delay (6) with VAVA's values 0..250 in steps of 25. Nothing else is sent to this HAL.
    // g_audio__spdif (MtkTvConfig) has no transport in Prism: it is reported unreadable and never written.
    // ---------------------------------------------------------------------------------------------------------

    static final String AUDIO_HAL = "vendor.mediatek.tv.mtktvfactory@1.0::IMtkTvFApiAudio";
    static final int HIDL_AUDIO_SET_SPEAKER_DELAY = 6;     // a_hidl_mtktvfapi_aud_adv_set_speaker_delay(int32)
    static final int HIDL_AUDIO_SET_MUTE = 0x14;           // a_hidl_mtktvfapi_aud_adv_set_mute(int32 path, bool)
    private final Object audioLock = new Object();
    private android.os.IHwBinder audioHal;                 // guarded by audioLock; null until found or after a failure

    /** MtkTvFApiAudio.setMute(path, mute) as VAVA's AudioUtils sends it. Not on the main thread. */
    public String audioSetMute(int path, boolean mute) {
        String what = "audio mute path=" + path + " on=" + mute;
        if (!AudioDeviceSession.isMutePath(path)) return audioDone(what, "refused: not one of VAVA's paths");
        return audioCall(what, HIDL_AUDIO_SET_MUTE, path, mute ? 1 : 0, true);
    }

    /** MtkTvFApiAudio.setSoundSpeakerDelay(delay) as VAVA's sync bar sends it (progress x 25). Not on the main thread. */
    public String audioSetSpeakerDelay(int delay) {
        String what = "audio speaker_delay=" + delay;
        if (!AudioSyncSession.isDelay(delay)) return audioDone(what, "refused: not one of VAVA's delays");
        return audioCall(what, HIDL_AUDIO_SET_SPEAKER_DELAY, delay, 0, false);
    }

    /** MtkTvConfig g_audio__spdif: no transport in Prism (MediaTek's JNI only), so always unreadable. */
    public int audioReadSpdif() {
        log("audioSpdif", "unreadable (no MtkTvConfig transport in Prism)");
        return AudioValueSession.UNREAD;
    }

    private String audioCall(String what, int code, int a, int b, boolean withBool) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, what + " on the main thread refused", new IllegalStateException());
            return "refused: main thread";
        }
        synchronized (audioLock) {
            android.os.HwParcel request = new android.os.HwParcel();
            android.os.HwParcel reply = new android.os.HwParcel();
            try {
                if (audioHal == null) audioHal = android.os.HwBinder.getService(AUDIO_HAL, "default");
                request.writeInterfaceToken(AUDIO_HAL);
                request.writeInt32(a);
                if (withBool) request.writeBool(b != 0);
                audioHal.transact(code, request, reply, 0);
                reply.verifySuccess();
                request.releaseTemporaryStorage();
                return audioDone(what, "ok ret=" + reply.readInt32());
            } catch (RemoteException | RuntimeException e) {
                audioHal = null;           // looked up again next time
                return audioDone(what, "failed: " + e);
            } finally {
                request.release();
                reply.release();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Wake reason: VAVA's HomeActivity reads one MediaTek register at boot (IMtkTvFApiSystem read_reg, bank 0x0e,
    // offset 0x39, value & 0xff) to tell a CEC wake from a button wake. This is that one fixed read: no argument,
    // no other code of this HAL. It is not a register-read primitive (tools/tests/test_smc_interface.py WakeRegister).
    // ---------------------------------------------------------------------------------------------------------

    static final String SYSTEM_HAL = "vendor.mediatek.tv.mtktvfactory@1.0::IMtkTvFApiSystem";
    static final int HIDL_SYSTEM_WAKE_READ = 0x19;         // a_hidl_a_mtktvfapi_sys_read_reg(int32, int32)
    private final Object wakeLock = new Object();
    private android.os.IHwBinder wakeHal;                  // guarded by wakeLock; null until found or after a failure

    /** The boot wake reason (register 0x0e/0x39, low byte), or -1 when it cannot be read. Not on the main thread. */
    public int bootWakeReason() {
        return readWakeReason();
    }

    private int readWakeReason() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "wake reason read on the main thread refused", new IllegalStateException());
            return -1;
        }
        synchronized (wakeLock) {
            android.os.HwParcel request = new android.os.HwParcel();
            android.os.HwParcel reply = new android.os.HwParcel();
            try {
                if (wakeHal == null) wakeHal = android.os.HwBinder.getService(SYSTEM_HAL, "default");
                request.writeInterfaceToken(SYSTEM_HAL);
                request.writeInt32(0x0e);
                request.writeInt32(0x39);
                wakeHal.transact(HIDL_SYSTEM_WAKE_READ, request, reply, 0);
                reply.verifySuccess();
                request.releaseTemporaryStorage();
                int value = reply.readInt32() & 0xff;
                int ret = reply.readInt32();
                Log.i(TAG, "read wake reason value=0x" + Integer.toHexString(value) + " ret=" + ret);
                return value;
            } catch (RemoteException | RuntimeException e) {
                wakeHal = null;            // looked up again next time
                Log.w(TAG, "read wake reason failed: " + e);
                return -1;
            } finally {
                request.release();
                reply.release();
            }
        }
    }

    private static String audioDone(String what, String result) {
        Log.i(TAG, "write " + what + " result=" + result);
        return result;
    }

    /**
     * {@link #setProjectionMode} on the worker (writes run in the order asked, one at a time, at least
     * {@link #WRITE_GAP_MS} apart, counted on the worker from the previous write); {@code done} gets the result on
     * the main thread. Main thread.
     */
    public void setProjectionModeAsync(int mode, Consumer<WriteResult> done) {
        worker.post(() -> {
            WriteResult r = setProjectionMode(mode);
            main.post(() -> done.accept(r));
        });
    }

    /** What one focus step did. {@code called}: setMotorFocus was invoked (it counts as a call, whatever the end);
     *  {@code ok}: it returned (VAVA ignores the value, it is only logged). */
    public static final class FocusResult {
        public final boolean called;
        public final boolean ok;
        public final String text;

        FocusResult(boolean called, boolean ok, String text) {
            this.called = called;
            this.ok = ok;
            this.text = text;
        }
    }

    /**
     * One motor focus step, exactly as VAVA's focus screen sends it (GFSettings ElectricFocusFragment.onKeyDown):
     * {@code IMotorService.setMotorFocus(MotorFocusParameters(FocusStep.forKey(keyCode)))}, Left = (1,1,1),
     * Right = (1,2,1). Nothing else is sent (no autoCorrect, no GPIO read, nothing on open or close). Worker thread
     * only (refused on the main thread); any other key is refused. The caller (FocusSession, through its
     * CommandPacer) keeps at most one step in flight. {@code n} is the screen's call number, only for the log line
     * {@code Prism: focus step dir=+1|-1 n=N result=ok value=V} (or {@code result=failed: ...}); a refusal
     * logs {@code focus step refused ...} and is not a call.
     *
     * <p>No heat lock here: the design's heat rule covers light changes only ("No brightness change during a heat
     * warning"), and VAVA's focus screen has none either.
     */
    public FocusResult focusStep(int keyCode, int n) {
        int dir = FocusSession.direction(keyCode);
        String d = dir > 0 ? "+1" : "-1";
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "focusStep on the main thread refused", new IllegalStateException());
            return focusRefused("main thread", keyCode);
        }
        int[] step = FocusStep.forKey(keyCode);
        if (step == null || dir == 0) return focusRefused("not a focus key", keyCode);
        IMotorService m = motor;
        if (m == null) return focusRefused(projector == null ? "service not available" : "motor service not available", keyCode);
        MotorFocusParameters params = new MotorFocusParameters();
        params.motorMode = step[0];
        params.direction = step[1];
        params.circleNumber = step[2];
        try {
            int value = m.setMotorFocus(params);
            Log.i(TAG, "focus step dir=" + d + " n=" + n + " result=ok value=" + value);
            return new FocusResult(true, true, "ok value=" + value);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "focus step dir=" + d + " n=" + n + " result=failed: " + e);
            deadOn(e);
            return new FocusResult(true, false, "failed: " + e);
        }
    }

    private static FocusResult focusRefused(String why, int keyCode) {
        Log.w(TAG, "focus step refused: " + why + " (key " + keyCode + ")");
        return new FocusResult(false, false, "refused: " + why);
    }

    /** {@link #focusStep} on the worker; {@code done} gets the result on the main thread. Main thread. */
    public void focusStepAsync(int keyCode, int n, Consumer<FocusResult> done) {
        worker.post(() -> {
            FocusResult r = focusStep(keyCode, n);
            main.post(() -> done.accept(r));
        });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Keystone (Task 8): exactly the calls of VAVA's keystone screen (GFSettings TCPresent), see KeystoneSession
    // ---------------------------------------------------------------------------------------------------------

    /** What a keystone request did. {@code read}: the setting read (readKeystone only), else null. */
    public static final class KeystoneResult {
        public final boolean ok;
        public final String text;
        public final int[] read;

        KeystoneResult(boolean ok, String text, int[] read) {
            this.ok = ok;
            this.text = text;
            this.read = read;
        }
    }

    /**
     * IProjectorService.getTrapzoidCorrection, 19 values in parcel order (null when unreadable). Worker thread only.
     * Logged as {@code keystone read values=...}. Remembered: the values read are the only ones outside VAVA's
     * limits that {@link #setKeystone} lets through (they are passed through, never "corrected").
     */
    public KeystoneResult readKeystone() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "readKeystone on the main thread refused", new IllegalStateException());
            return new KeystoneResult(false, "refused: main thread", null);
        }
        IProjectorService p = projector;
        if (p == null) {
            Log.w(TAG, "keystone read refused: service not available");
            return new KeystoneResult(false, "refused: service not available", null);
        }
        try {
            int[] v = keystone(p.getTrapzoidCorrection());
            if (v != null) lastKeystoneRead = v.clone();
            Log.i(TAG, "keystone read values=" + join(v));
            return new KeystoneResult(v != null, v != null ? "ok" : "failed: null setting", v);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "keystone read failed: " + e);
            deadOn(e);
            return new KeystoneResult(false, "failed: " + e, null);
        }
    }

    /**
     * One {@code IProjectorService.setTrapzoidCorrection(mode, setting)}, as VAVA's keystone screen sends it: mode
     * STARTUP 0, TERMINATE 1, SET 3 or SAVE 5; {@code values} = the whole setting (19 ints, parcel order);
     * {@code coordinate} = the coordinate a key moved (SET only; it must be inside {@link
     * org.prism.projector.core.KeystoneLimits} and its Y pairs within the span) or -1 for a whole setting (each value
     * inside the limits or as last read). The rules are {@link KeystoneSession#refusal}. Worker thread only. Logged as
     * {@code keystone write mode=M coordinate=C values=... why=W result=ok|failed: ...|refused: ...}.
     */
    public KeystoneResult setKeystone(int mode, int coordinate, int[] values, String why) {
        String head = "keystone write mode=" + mode + " coordinate=" + coordinate + " values=" + join(values) + " why=" + why;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, head + " result=refused: main thread", new IllegalStateException());
            return new KeystoneResult(false, "refused: main thread", null);
        }
        String no = KeystoneSession.refusal(mode, coordinate, values, lastKeystoneRead);
        IProjectorService p = projector;
        if (no == null && p == null) no = "service not available";
        if (no != null) {
            Log.w(TAG, head + " result=refused: " + no);
            return new KeystoneResult(false, "refused: " + no, null);
        }
        TrapezoidSetting t = new TrapezoidSetting();
        t.CoordinatesIndex = values[0];
        t.TopLeftX = values[1];
        t.TopLeftY = values[2];
        t.TopMiddleX = values[3];
        t.TopMiddleY = values[4];
        t.TopRightX = values[5];
        t.TopRightY = values[6];
        t.LeftMiddleX = values[7];
        t.LeftMiddleY = values[8];
        t.MiddleX = values[9];
        t.MiddleY = values[10];
        t.RightMiddleX = values[11];
        t.RightMiddleY = values[12];
        t.BottomLeftX = values[13];
        t.BottomLeftY = values[14];
        t.BottomMiddleX = values[15];
        t.BottomMiddleY = values[16];
        t.BottomRightX = values[17];
        t.BottomRightY = values[18];
        try {
            p.setTrapzoidCorrection(mode, t);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, head + " result=failed: " + e);
            deadOn(e);
            return new KeystoneResult(false, "failed: " + e, null);
        }
        Log.i(TAG, head + " result=ok");
        return new KeystoneResult(true, "ok", null);
    }

    /**
     * VAVA's Reset button (TCPresent.resetConfig): SET of all zeros, 100 ms (its saveValue's Thread.sleep), SAVE of
     * all zeros. Nothing else. Worker thread only.
     */
    public KeystoneResult resetKeystone() {
        int[] zeros = new int[KeystoneSession.SIZE];
        KeystoneResult r = setKeystone(KeystoneSession.SET, -1, zeros, "reset");
        if (!r.ok) return r;
        SystemClock.sleep(KeystoneSession.SAVE_DELAY_MS);
        return setKeystone(KeystoneSession.SAVE, -1, zeros, "reset");
    }

    /**
     * One request of the keystone screen on the worker: {@link KeystoneSession#READ} = {@link #readKeystone},
     * {@link KeystoneSession#RESET} = {@link #resetKeystone}, else {@link #setKeystone}. {@code done} gets the result
     * on the main thread. Main thread.
     */
    public void keystoneAsync(KeystoneSession.Write w, Consumer<KeystoneResult> done) {
        worker.post(() -> {
            endKeystoneHold();
            KeystoneResult r;
            if (w.mode == KeystoneSession.READ) r = readKeystone();
            else if (w.mode == KeystoneSession.RESET) r = resetKeystone();
            else r = setKeystone(w.mode, w.coordinate, w.values, w.why);
            main.post(() -> done.accept(r));
        });
    }

    /**
     * Image > Reset's keystone steps, as VAVA's ConfirmWindow.resetProjector: getTrapzoidCorrection, then STARTUP with
     * the values read, SET of zeros, TERMINATE of zeros ({@link KeystoneSession#imageResetSteps}), each through
     * {@link #setKeystone} (its allow-list), no SAVE and no sleep. Stops at the first failure, as VAVA's single try
     * block. Worker thread only.
     */
    public KeystoneResult resetKeystoneLikeVava() {
        KeystoneResult read = readKeystone();
        if (!read.ok) return read;
        for (KeystoneSession.Write w : KeystoneSession.imageResetSteps(read.read)) {
            KeystoneResult r = setKeystone(w.mode, w.coordinate, w.values, w.why);
            if (!r.ok) return r;
        }
        return new KeystoneResult(true, "ok", null);
    }

    /**
     * VAVA's ConfirmWindow.resetProjector on the worker: {@link #resetKeystoneLikeVava}, then, only if all of it
     * succeeded, projection_mode = 0 and setProjectionMirrorType(0) ({@link #setProjectionMode}), as VAVA's one try
     * block does. {@code done} gets the keystone result and the projection result (null when not attempted) on the
     * main thread. Main thread.
     */
    public void resetProjectorLikeVavaAsync(java.util.function.BiConsumer<KeystoneResult, WriteResult> done) {
        worker.post(() -> {
            endKeystoneHold();
            KeystoneResult k = resetKeystoneLikeVava();
            WriteResult w = k.ok ? setProjectionMode(0) : null;
            main.post(() -> done.accept(k, w));
        });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Light (Task 9): exactly VAVA's light screens' writes, one preset row, never a current value
    // ---------------------------------------------------------------------------------------------------------

    /** What one light write did. {@code sent}: the AT+SetCurrent command went to the service. */
    public static final class LightResult {
        public final boolean ok;
        public final boolean sent;
        public final int model;
        public final int brightness;     // the stored brightness the row stands for, -1 when refused before planning
        public final String text;

        LightResult(boolean ok, boolean sent, int model, int brightness, String text) {
            this.ok = ok;
            this.sent = sent;
            this.model = model;
            this.brightness = brightness;
            this.text = text;
        }
    }

    private static final String[] LIGHT_KEYS = {LightPlan.KEY_MODEL, LightPlan.KEY_BRIGHTNESS, LightPlan.KEY_CUSTOMER};

    /**
     * One light request, the way VAVA's light screens write it (see {@link LightPlan}):
     * <ul>
     * <li>{@code (model 0|1|2, LightPlan.STORED)}: OK on a mode tile (LSMBottomFragment.onOptionClick);</li>
     * <li>{@code (2, 1..10)}: the brightness slider, live, at most one write per 150 ms (LightSession).</li>
     * </ul>
     * Settings.Global keys before the command, then {@code IProjectorService.setGeneralStrCmd(cmd)} with {@code cmd =
     * LightPresets.command(LightPresets.indexFor(model, brightness))} (built once, logged and sent as is; the last heat
     * check and the call under one hold of the heat lock), then the keys after it. Nothing else: VAVA's
     * checkByPass picture work (MTK TvConfig) is not done here. Refused on the main thread, without the service, for
     * anything that is not one of these requests, and while the heat lock is on (checked again just before the
     * command). When the command is not sent, the keys already written are put back. Worker thread only.
     * Logged as {@code Prism: light write request=... model=M brightness=B row=R cmd=AT+SetCurrent=...
     * result=... settings=light_model=..,light_brightness=..,light_brightness_customer=..}.
     */
    public LightResult setLight(int model, int brightness) {
        String req = "request=" + (brightness == LightPlan.STORED ? "mode:" + model : "slider:" + brightness)
                + " model=" + model + " brightness=" + (brightness == LightPlan.STORED ? "stored" : String.valueOf(brightness));
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.e(TAG, "setLight on the main thread refused", new IllegalStateException());
            return lightDone(new LightResult(false, false, model, -1, "refused: main thread"), req, null, null);
        }
        if (!LightPlan.valid(model, brightness)) {
            return lightDone(new LightResult(false, false, model, -1, "refused: not a light request"), req, null, null);
        }
        IProjectorService p = projector;
        if (p == null) return lightDone(new LightResult(false, false, model, -1, "refused: service not available"), req, null, null);
        checkWarningSignal();              // VAVA's heat warning screen in front locks too (checked just before)
        String why = heatLockSource();
        if (why != null) return lightDone(new LightResult(false, false, model, -1, "refused: heat lock " + why), req, null, null);
        android.content.ContentResolver cr = context.getContentResolver();
        String[] previous = new String[LIGHT_KEYS.length];
        LightPlan plan;
        try {
            for (int i = 0; i < LIGHT_KEYS.length; i++) previous[i] = Settings.Global.getString(cr, LIGHT_KEYS[i]);
            plan = LightPlan.of(model, brightness,
                    Settings.Global.getInt(cr, LightPlan.KEY_CUSTOMER, LightPlan.DEFAULT_BRIGHTNESS));
        } catch (RuntimeException e) {
            return lightDone(new LightResult(false, false, model, -1, "refused: cannot read the current settings: " + e), req, null, null);
        }
        final String cmd = LightPresets.command(LightPresets.indexFor(plan.model, plan.brightness));   // built once: logged and sent
        req = "request=" + plan.request() + " model=" + plan.model + " brightness=" + plan.brightness + " row=" + plan.index()
                + " sequence=" + plan.sequence();
        try {
            for (int i = 0; i < plan.beforeCount(); i++) {
                if (!Settings.Global.putInt(cr, plan.beforeKey(i), plan.beforeValue(i))) {
                    String back = putBack(cr, previous);
                    return lightDone(new LightResult(false, false, plan.model, plan.brightness,
                            "failed: Settings.Global.putInt " + plan.beforeKey(i) + " returned false (nothing sent; " + back + ")"), req, cmd, cr);
                }
            }
            // The last check and the command under one hold of the heat lock (HeatGate.whileOpen): no reading can
            // change it in between (a hot one may have come while the keys were written). Readings are applied on
            // this worker too; the main thread only reads heat.view(), so it never waits for this binder call.
            why = heat.whileOpen(src -> {
                if (src != null) return src;
                p.setGeneralStrCmd(cmd);     // the same string as logged
                return null;
            });
            if (why != null) {
                String back = putBack(cr, previous);
                return lightDone(new LightResult(false, false, plan.model, plan.brightness, "refused: heat lock " + why + " (" + back + ")"), req, cmd, cr);
            }
        } catch (RemoteException | RuntimeException e) {
            String back = putBack(cr, previous);
            deadOn(e);
            return lightDone(new LightResult(false, false, plan.model, plan.brightness, "failed: " + e + " (" + back + ")"), req, cmd, cr);
        }
        // sent: the light now runs this row, so the keys after it are written whatever happens (no put-back)
        String after = "";
        try {
            for (int i = 0; i < plan.afterCount(); i++) {
                if (!Settings.Global.putInt(cr, plan.afterKey(i), plan.afterValue(i))) after += " " + plan.afterKey(i) + " not written";
            }
        } catch (RuntimeException e) {
            after += " " + e;
        }
        return lightDone(new LightResult(after.isEmpty(), true, plan.model, plan.brightness,
                after.isEmpty() ? "ok" : "failed: command sent but" + after), req, cmd, cr);
    }

    /** Puts the light keys back as they were (a missing key stays a missing value, written as null). */
    private static String putBack(android.content.ContentResolver cr, String[] previous) {
        try {
            for (int i = 0; i < LIGHT_KEYS.length; i++) Settings.Global.putString(cr, LIGHT_KEYS[i], previous[i]);
            return "settings put back";
        } catch (RuntimeException e) {
            Log.e(TAG, "light settings: previous values not put back: " + e);
            return "SETTINGS NOT PUT BACK, were " + java.util.Arrays.toString(previous);
        }
    }

    private static LightResult lightDone(LightResult r, String req, String cmd, android.content.ContentResolver cr) {
        StringBuilder s = new StringBuilder("light write ").append(req);
        if (cmd != null) s.append(" cmd=").append(cmd.trim());
        s.append(" result=").append(r.text);
        if (cr != null) {
            s.append(" settings=");
            for (int i = 0; i < LIGHT_KEYS.length; i++) {
                String v;
                try {
                    v = Settings.Global.getString(cr, LIGHT_KEYS[i]);
                } catch (RuntimeException e) {
                    v = "unreadable";
                }
                s.append(i > 0 ? "," : "").append(LIGHT_KEYS[i]).append('=').append(v);
            }
        }
        if (r.ok) Log.i(TAG, s.toString()); else Log.w(TAG, s.toString());
        return r;
    }

    /** {@link #setLight} on the worker; {@code done} gets the result on the main thread. Main thread. */
    public void setLightAsync(int model, int brightness, Consumer<LightResult> done) {
        worker.post(() -> {
            LightResult r = setLight(model, brightness);
            main.post(() -> done.accept(r));
        });
    }

    /**
     * The keystone screen's leave (VAVA's onPause backToPreviousState) on the worker, after any call already there
     * (the worker is serial, so it still comes after every write the screen made and before its TERMINATE), without
     * the main thread waiting for it: VAVA makes these calls on its main thread, but here a slow SmcService or a busy
     * worker would freeze the keys (up to ~3 s, near the input ANR). {@code writes[i]} is made {@code waitBeforeMs[i]}
     * ms after the previous one ended (VAVA's 100 ms before the SAVE); the first failed call stops the chain (a failed
     * SET: no SAVE, as VAVA's). Then the worker waits {@code waitAfterMs} more, so the next keystone call keeps the
     * pacer's gap. Main thread.
     */
    public void keystoneChainAsync(List<KeystoneSession.Write> writes, int[] waitBeforeMs, int waitAfterMs) {
        final List<KeystoneSession.Write> ws = new ArrayList<>(writes);
        final int[] waits = waitBeforeMs.clone();
        worker.post(() -> {
            for (int i = 0; i < ws.size(); i++) {
                KeystoneSession.Write w = ws.get(i);
                if (i < waits.length && waits[i] > 0) SystemClock.sleep(waits[i]);
                KeystoneResult r = setKeystone(w.mode, w.coordinate, w.values, w.why);
                if (!r.ok) {
                    if (i + 1 < ws.size()) Log.w(TAG, "keystone stopped: " + w.why + " mode=" + w.mode + " failed, "
                            + (ws.size() - i - 1) + " call(s) after it not sent");
                    break;
                }
            }
            if (waitAfterMs > 0) SystemClock.sleep(waitAfterMs);
        });
    }

    /** {@link #readKeystone} on the worker; {@code done} gets the result on the main thread. Main thread. */
    public void readKeystoneAsync(Consumer<KeystoneResult> done) {
        worker.post(() -> {
            KeystoneResult r = readKeystone();
            main.post(() -> done.accept(r));
        });
    }

    /** The stored light values {light_model, light_brightness, light_brightness_customer}, VAVA's defaults (1, 9, 9)
     *  for a missing key. Any thread (Settings only, no service call). */
    public int[] readLight() {
        android.content.ContentResolver cr = context.getContentResolver();
        return new int[] {
            Settings.Global.getInt(cr, LightPlan.KEY_MODEL, LightPlan.DEFAULT_MODEL),
            Settings.Global.getInt(cr, LightPlan.KEY_BRIGHTNESS, LightPlan.DEFAULT_BRIGHTNESS),
            Settings.Global.getInt(cr, LightPlan.KEY_CUSTOMER, LightPlan.DEFAULT_BRIGHTNESS)};
    }

    // ---------------------------------------------------------------------------------------------------------
    // The light during the cool-down (CoolDownGate; LightDim has the rules; worker thread)
    // ---------------------------------------------------------------------------------------------------------

    /** Retries a restore the heat lock or a missing service refused, on each reading while the lock is open. */
    private final Listener lightRetry = new Listener() {
        @Override
        public void onTemperatures(int[] values) {
            if (heatLockSource() == null) worker.post(HardwareGuard.this::retryLight);
        }
    };

    /** The light dimmed to {@link LightDim#LEVEL} for the cool-down (only when above it). Main thread. */
    public void dimLightAsync() {
        worker.post(this::dimLight);
    }

    /** The user's light given back (when dimmed), then {@code done} (may be null) on the main thread, whatever the
     *  result: a refused restore keeps its marker and is tried again (readings, next start). Main thread. */
    public void restoreLightAsync(Runnable done) {
        worker.post(() -> {
            restoreLight("cooldown");
            if (done != null) main.post(done);
        });
    }

    /** At start (TimerBootReceiver): a dim left by a restart or a crash mid-cooling is given back. Any thread. */
    public void restorePendingLight() {
        worker.post(() -> restoreLight("boot"));
    }

    private static String[] readKeys(android.content.ContentResolver cr) {
        String[] v = new String[LightDim.KEYS.length];
        for (int i = 0; i < v.length; i++) v[i] = Settings.Global.getString(cr, LightDim.KEYS[i]);
        return v;
    }

    /**
     * The dim (worker): a dim not given back yet is given back first (never two saved values); the light's keys
     * saved in {@link LightDim#KEY_SAVED} before VAVA's slider request at {@link LightDim#LEVEL}; the saved value
     * goes when the request was not sent (setLight puts its keys back itself). Logged as {@code light dim ...}.
     */
    private void dimLight() {
        android.content.ContentResolver cr = context.getContentResolver();
        try {
            if (Settings.Global.getString(cr, LightDim.KEY_SAVED) != null && !restoreLight("before dim")) {
                Log.w(TAG, "light dim skipped: the last dim is not given back yet");
                return;
            }
            String[] keys = readKeys(cr);
            if (!LightDim.needed(keys)) {
                Log.i(TAG, "light dim not needed: level " + LightDim.level(keys) + " <= " + LightDim.LEVEL);
                return;
            }
            if (!Settings.Global.putString(cr, LightDim.KEY_SAVED, LightDim.encode(keys))) {
                Log.w(TAG, "light dim skipped: the light's keys could not be saved");
                return;
            }
            LightResult r = setLight(LightDim.DIM_MODEL, LightDim.LEVEL);
            if (!r.sent) Settings.Global.putString(cr, LightDim.KEY_SAVED, null);
            Log.i(TAG, "light dim from level " + LightDim.level(keys) + " to " + LightDim.LEVEL + ": " + r.text
                    + (r.sent ? " saved=" + LightDim.encode(keys) : ""));
        } catch (RuntimeException e) {
            Log.w(TAG, "light dim: " + e);
        }
    }

    /**
     * The restore (worker; LightDim#plan): nothing without a saved value; else the saved custom value back, the
     * light screen's mode request for the saved model, every key as saved — or, when someone else wrote since, only
     * our brightness keys back and nothing sent. The saved value goes only once done (exactly once); a refused
     * request still puts the keys back (they never say 5) and keeps it for a retry. True when nothing is pending.
     */
    private boolean restoreLight(String why) {
        android.content.ContentResolver cr = context.getContentResolver();
        try {
            String raw = Settings.Global.getString(cr, LightDim.KEY_SAVED);
            if (raw == null) return true;
            String[] saved = LightDim.decode(raw);
            if (saved == null) {
                Log.w(TAG, "light restore (" + why + "): saved value unreadable '" + raw + "', dropped");
                Settings.Global.putString(cr, LightDim.KEY_SAVED, null);
                return true;
            }
            LightDim.Restore r = LightDim.plan(saved, readKeys(cr));
            String result = "nothing sent: the light was changed since";
            boolean done = true;
            if (r.send) {
                Settings.Global.putString(cr, LightPlan.KEY_CUSTOMER, saved[2]);    // a Customized model's row
                LightResult w = setLight(r.model, LightPlan.STORED);
                result = w.text;
                done = w.sent;
            }
            for (int i = 0; i < LightDim.KEYS.length; i++) {
                if (r.put[i]) Settings.Global.putString(cr, LightDim.KEYS[i], saved[i]);
            }
            if (done) Settings.Global.putString(cr, LightDim.KEY_SAVED, null);
            Log.i(TAG, "light restore (" + why + ") saved=" + raw + " mode=" + r.model + " sent=" + r.send + ": "
                    + result + (done ? "" : " (keys back, will retry)"));
            if (done) {
                main.post(() -> {
                    if (listeners.contains(lightRetry)) stop(lightRetry);
                });
            } else {
                main.post(() -> start(lightRetry));
            }
            return done;
        } catch (RuntimeException e) {
            Log.w(TAG, "light restore (" + why + "): " + e + " (will retry)");
            main.post(() -> start(lightRetry));
            return false;
        }
    }

    private void retryLight() {
        restoreLight("retry");
    }

    private static int[] keystone(TrapezoidSetting t) {
        if (t == null) return null;
        return new int[] {t.CoordinatesIndex, t.TopLeftX, t.TopLeftY, t.TopMiddleX, t.TopMiddleY, t.TopRightX,
            t.TopRightY, t.LeftMiddleX, t.LeftMiddleY, t.MiddleX, t.MiddleY, t.RightMiddleX, t.RightMiddleY,
            t.BottomLeftX, t.BottomLeftY, t.BottomMiddleX, t.BottomMiddleY, t.BottomRightX, t.BottomRightY};
    }

    // ---------------------------------------------------------------------------------------------------------
    // Fans during the cool-down before a restart (CoolDownGate; worker thread)
    // ---------------------------------------------------------------------------------------------------------

    /**
     * Holds MonitorService's fans ({@link CoolDown#FANS}) at {@link CoolDown#FAN_PERCENT}: written on each pass while
     * VAVA's curve for the latest readings asks less (FanHold#hold; nothing before the first reading, on a sensor
     * error, or when VAVA asks as much or more). Called when the cooling screen appears and after each reading
     * (MonitorService writes the fans again when its heat level changes). Logged as {@code Prism: fan hold ...}.
     */
    public void holdFansAsync() {
        worker.post(() -> {
            if (fanHolds == null) {
                fanHolds = new FanHold[CoolDown.FANS.length];
                for (int i = 0; i < fanHolds.length; i++) fanHolds[i] = new FanHold(CoolDown.FANS[i]);
            }
            fans(false);
        });
    }

    /** The cool-down ended without a restart: VAVA's curve value for the latest readings back on each fan the hold
     *  wrote (FanHold#release; nothing on a sensor error). */
    public void releaseFansAsync() {
        worker.post(() -> {
            if (fanHolds == null) return;
            fans(true);
            fanHolds = null;
        });
    }

    private void fans(boolean release) {
        IFanService f = fan;
        if (f == null) {
            Log.w(TAG, "fan " + (release ? "release" : "hold") + ": service not available");
            return;
        }
        try {
            Log.i(TAG, "fan " + (release ? "release" : "hold") + " " + fanStep(f, fanHolds, curve, release));
        } catch (RemoteException | RuntimeException e) {
            if (!deadOn(e)) Log.w(TAG, "fan " + (release ? "release" : "hold") + ": " + e);
        }
    }

    /**
     * One pass over the holds: write what FanHold decided from VAVA's curve. The app's only setFanSpeed call. The
     * fan's read (getFanSpeed: RPM, not a percent) is only logged, as {@code rpm=}, never used in a decision.
     */
    private static String fanStep(IFanService f, FanHold[] holds, VavaFanCurve curve, boolean release)
            throws RemoteException {
        StringBuilder b = new StringBuilder();
        for (FanHold h : holds) {
            int vava = curve.percent(h.fan);
            int v = release ? h.release(vava) : h.hold(vava);
            b.append(" fan").append(h.fan).append(" vava=")
                    .append(vava >= 0 ? String.valueOf(vava) : curve.error() ? "error" : "unknown");
            if (v >= 0) b.append(" write=").append(v).append(" code=").append(f.setFanSpeed(h.fan, v));
            b.append(" rpm=").append(f.getFanSpeed(h.fan));
        }
        return b.toString().trim();
    }

    /**
     * Test builds only ({@code ro.debuggable=1}), as root from adb (tools/ota-adb-sim.sh before its apply):
     * {@code CLASSPATH=<Prism.apk> app_process /system/bin org.prism.projector.HardwareGuard cool-hold <s> <stop>}.
     * The same fan hold as the cooling screen, every 5 s for at most {@code s} seconds (capped at 15 min) or until the
     * file {@code stop} exists, then the fans given back. The readings come as the screen's do: an event client
     * registered with SmcService (addClient / removeClient, on a thread of its own), each AT+Temperature reply fed to
     * VAVA's curve. Nothing else is called; one line per pass on stdout.
     */
    public static void main(String[] args) {
        if (!"1".equals(android.os.SystemProperties.get("ro.debuggable", ""))) {
            System.out.println("cool-hold: test builds only");
            System.exit(2);
        }
        if (args.length != 3 || !"cool-hold".equals(args[0])) {
            System.out.println("usage: cool-hold <seconds> <stop file>");
            System.exit(2);
        }
        long seconds = Math.min(900, Math.max(0, Long.parseLong(args[1])));
        java.io.File stop = new java.io.File(args[2]);
        stop.delete();
        try {
            IBinder b = ServiceManager.checkService(SERVICE);
            ISmcService smc = b == null ? null : ISmcService.Stub.asInterface(b);
            IFanService f = smc == null ? null : smc.getIFanService();
            IProjectorService p = smc == null ? null : smc.getIProjectorService();
            if (f == null || p == null) {
                System.out.println("cool-hold: no fan or projector service");
                System.exit(1);
            }
            VavaFanCurve curve = new VavaFanCurve();      // guarded by itself: fed on the events thread
            HandlerThread events = new HandlerThread("cool-hold-events");
            events.start();
            EventClient client = new EventClient(new EventClient.Sink() {
                @Override
                public void onGeneralInfo(String text) {
                    int[] t = TemperatureReply.parse(text);
                    if (t == null) return;
                    synchronized (curve) {
                        curve.onReading(t, SystemClock.elapsedRealtime());
                    }
                }

                @Override
                public void onFanAndTemperature(boolean rpm, int fan0, int fan1, int fan2, int temperature) {}

                @Override
                public void onSavedDcIndex(int systemMode, int dcIndex) {}

                @Override
                public void onOtherEvent(int what, String text) {}
            }, events.getLooper());
            p.addClient(client);
            FanHold[] holds = new FanHold[CoolDown.FANS.length];
            for (int i = 0; i < holds.length; i++) holds[i] = new FanHold(CoolDown.FANS[i]);
            try {
                long end = SystemClock.elapsedRealtime() + seconds * 1000;
                while (SystemClock.elapsedRealtime() < end && !stop.exists()) {
                    synchronized (curve) {
                        System.out.println("cool-hold hold level=" + curve.level() + " "
                                + fanStep(f, holds, curve, false));
                    }
                    for (int i = 0; i < 10 && !stop.exists(); i++) SystemClock.sleep(500);
                }
                synchronized (curve) {
                    System.out.println("cool-hold release level=" + curve.level() + " "
                            + fanStep(f, holds, curve, true));
                }
            } finally {
                p.removeClient(client);
                events.quitSafely();
            }
            stop.delete();
        } catch (RemoteException | RuntimeException e) {
            System.out.println("cool-hold: " + e);
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Temperatures and the heat lock (main thread)
    // ---------------------------------------------------------------------------------------------------------

    private void onInfo(String text) {
        if (text == null) {
            log("generalInfo", "unreadable");
            return;
        }
        int[] t = TemperatureReply.parse(text);
        if (t == null) {
            log("generalInfo", text.trim());
            return;
        }
        long now = SystemClock.elapsedRealtime();
        lastTemperatures = t;
        lastTemperatureMs = now;
        log("temperatureReply", text.trim());
        log("temperatures", TemperatureReply.format(t));
        // Applied on the worker, ahead of anything queued there (a light write sees it first); if a light send is in
        // progress it waits for it there, never here on the main thread.
        worker.postAtFrontOfQueue(() -> {
            curve.onReading(t, now);       // before any fan pass queued after this reading
            checkWarningSignal();
            heat.onTemperatures(t[0], t[1], t[2], t[3], t[4], t[5], now);
            main.post(this::logLock);
        });
        for (Listener l : new ArrayList<>(listeners)) l.onTemperatures(t.clone());
    }

    /** VAVA's heat warning screen (ProjectorSettings' TempWarningActivity, started by MonitorService at level 5). */
    private static final String WARNING_PKG = "com.smc.android.projectorsettings";
    private static final String WARNING_CLASS = ".TempWarningActivity";
    private static final int WARNING_TASKS = 5;

    /**
     * The heat lock's outside signal (HeatLock#onSignal): on while VAVA's TempWarningActivity is the top activity of
     * one of the {@link #WARNING_TASKS} most recent tasks (ActivityManager.getRunningTasks, all apps' tasks with
     * REAL_GET_TASKS). Checked with each temperature reading and again just before each light write. It only adds
     * to the temperature lock: the warning screen closes itself after 60 s while VAVA may still be at level 5 (design
     * "Hardware safety rules"), so its absence never opens the lock. A failed check keeps the last answer.
     * Worker thread (the one that changes the lock and sends).
     */
    private void checkWarningSignal() {
        boolean inFront = false;
        try {
            ActivityManager am = context.getSystemService(ActivityManager.class);
            List<ActivityManager.RunningTaskInfo> tasks = am == null ? null : am.getRunningTasks(WARNING_TASKS);
            if (tasks == null) throw new IllegalStateException("no task list");
            for (ActivityManager.RunningTaskInfo t : tasks) {
                ComponentName top = t.topActivity;
                if (top != null && WARNING_PKG.equals(top.getPackageName())
                        && top.getClassName().endsWith(WARNING_CLASS)) {
                    inFront = true;
                    break;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "heat signal: task check failed, keeping " + warningSignal + ": " + e);
            return;
        }
        if (inFront != warningSignal) {
            warningSignal = inFront;
            log("heatSignal", inFront ? "TempWarningActivity in front" : "TempWarningActivity gone");
        }
        heat.onSignal(inFront);
    }

    private void logLock() {
        String src = heatLockSource();
        log("heatLock", src == null ? "unlocked" : "locked:" + src);
    }

    /** Any thread, never blocks (the published copy): the heat lock's reason now ("signal", "temperature",
     *  "stale"), or null when unlocked. */
    public String heatLockSource() {
        return heat.view().source(SystemClock.elapsedRealtime());
    }

    /** Any thread, never blocks: true while the lock is only starting (see HeatLock#starting). */
    public boolean heatLockStarting() {
        return heat.view().starting(SystemClock.elapsedRealtime());
    }

    /** Any thread, never blocks: true while light changes are refused (heat warning, hot, or no recent reading). */
    public boolean heatLocked() {
        return heat.view().locked(SystemClock.elapsedRealtime());
    }

    /** Main thread: the last six temperatures (VAVA's order) or null. */
    public int[] lastTemperatures() {
        return lastTemperatures == null ? null : lastTemperatures.clone();
    }

    /** Main thread: elapsedRealtime of the last temperature reading, -1 if none. */
    public long lastTemperatureMs() {
        return lastTemperatureMs;
    }

    // -------------------------------------------------------------------------------------------------------------
    // MediaTek TvConfig (Task 11, the Image menu): VAVA's GFSettings reads and writes the picture settings through
    // MtkTvConfig, i.e. the TV library's getConfigValue_native(-1, key) / setConfigValue_native(-1, key, v, 3).
    // Reads: ImageValues.tvReadable keys only. Writes: ImageValues.tvWriteAllowed (VAVA's values; brightness,
    // contrast, saturation, hue and sharpness only as a rewrite of the value last read), or for an undo a value read
    // in the current session, and only the session's FIRST read of that key (tvConfigNewSession clears the table). Only in the ":image" process. Any thread
    // (VAVA calls them on its main thread).
    // -------------------------------------------------------------------------------------------------------------
    private final java.util.Map<String, Integer> tvRead = new java.util.HashMap<>();   // first read per key, guarded by this
    private final java.util.Map<String, Integer> tvLast = new java.util.HashMap<>();                  // guarded by this
    private final java.util.Set<String> tvWritten = new java.util.HashSet<>();   // keys written forward, guarded by this
    private String tvState;             // null until tried, then "ok" or why the door stays closed

    /** Opens the TvConfig door once (loads the library, probes one read). Null when open, else why not. */
    public synchronized String tvConfigOpen() {
        if (tvState == null) {
            String proc = android.app.Application.getProcessName();
            String e = proc != null && proc.endsWith(":image") ? TVNative.load()
                    : "not in the :image process (" + proc + "): the TV library is not loaded here";
            if (e != null) {
                tvState = e;
            } else {
                try {
                    int m = TVNative.getConfigValue_native(-1, ImageValues.PICTURE_MODE);
                    tvState = "ok";
                    Log.i(TAG, "tvconfig open: probe picture_mode=" + m);
                } catch (Throwable t) {
                    tvState = "probe failed: " + t;
                }
            }
            if (!"ok".equals(tvState)) Log.w(TAG, "tvconfig closed: " + tvState);
        }
        return "ok".equals(tvState) ? null : tvState;
    }

    /** A TvConfig value, or null (not on the read list, door closed, or the call failed). */
    public synchronized Integer tvConfigGet(String key) {
        if (!ImageValues.tvReadable(key)) {
            Log.w(TAG, "tvconfig read " + key + " refused: not on the read list");
            return null;
        }
        if (tvConfigOpen() != null) return null;
        try {
            int type = ImageValues.videoInfoType(key);
            int v = type >= 0 ? ImageValues.videoInfoShown(key, TVNative.getVideoInfoValue_native(type))
                    : TVNative.getConfigValue_native(-1, key);
            ImageValues.tvRecordRead(tvRead, key, v);
            tvLast.put(key, v);
            return v;
        } catch (Throwable t) {
            Log.w(TAG, "tvconfig read " + key + " failed: " + t);
            return null;
        }
    }

    /** A new writing session (one per ImageSession): forgets the values read, so an undo can only restore the first
     *  value read since. */
    public synchronized void tvConfigNewSession() {
        tvRead.clear();
        tvLast.clear();
        tvWritten.clear();
    }

    /** One TvConfig write ({@code restore}: the undo, only the session's first read of a key written forward in this
     *  session). True when the call returned. */
    public synchronized boolean tvConfigSet(String key, int value, boolean restore) {
        Integer read = tvRead.get(key);
        boolean allowed = restore ? ImageValues.tvRestoreAllowed(key, value, read, tvWritten)
                : ImageValues.tvWriteAllowed(key, value, tvLast.get(key));
        if (!allowed) {
            Log.w(TAG, "tvconfig write " + key + "=" + value + " refused: " + (restore ? "not the first value read of a key written in this session (" + read
                    + (tvWritten.contains(key) ? "" : ", never written") + ")"
                    : "not on the allow-list (last read " + tvLast.get(key) + ")"));
            return false;
        }
        if (tvConfigOpen() != null) return false;
        boolean threeD = ImageValues.VID_3D.equals(key);
        if (threeD && !holdKeystone()) {
            Log.w(TAG, "tvconfig write " + key + "=" + value + " refused: the keystone cannot be read, and a 3D change erases it");
            return false;
        }
        // Recorded before the call: a forward write that throws half-way may still have changed the value, so its
        // undo must stay possible.
        if (!restore) ImageValues.tvRecordWrite(tvWritten, key);
        try {
            int type = ImageValues.videoInfoType(key);
            int r = type >= 0 ? TVNative.setVideoInfoValue_native(type, value)
                    : TVNative.setConfigValue_native(-1, key, value, 3);
            Log.i(TAG, "tvconfig set " + key + "=" + value + " code=" + r + (restore ? " (restore)" : ""));
            // The cache follows the write, so a later check against "the value last read" uses what is set now. The
            // first-read table (tvRead, the undo rule) is left alone: only a real read may enter it.
            tvLast.put(key, value);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "tvconfig write " + key + "=" + value + " failed: " + t);
            return false;
        } finally {
            if (threeD) worker.postDelayed(keystoneKeeper, KEYSTONE_CHECK_MS);
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // Keystone around a 3D change: the projection engine drops its shape when 3D goes on or off. The values read stay
    // the same (or, once, went to zeros), so reading proves nothing: the setting is read before the change, put back
    // whenever it reads differently, and always sent again once the light is back (seen with the user 2026-12-23).
    // The sequence is VAVA's: STARTUP, SET, SAVE, TERMINATE. A keystone request of a screen ends this first.
    // -------------------------------------------------------------------------------------------------------------
    static final long KEYSTONE_CHECK_MS = 1000, KEYSTONE_HOLD_WAIT_MS = 2000;
    static final int KEYSTONE_CHECKS = 16;     // s; the light is back 12.6 s after the change, the last check always sends
    private int[] keystoneHeld;                // worker thread only: the setting to keep, null when none is
    private int keystoneChecks;                // worker thread only
    private final Runnable keystoneKeeper = this::keepKeystone;

    /** Reads the keystone to keep on the worker and waits for it; false when it cannot be read in time. */
    private boolean holdKeystone() {
        if (Looper.myLooper() == worker.getLooper()) return false;
        java.util.concurrent.atomic.AtomicBoolean held = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        worker.post(() -> {
            worker.removeCallbacks(keystoneKeeper);
            if (keystoneHeld == null) keystoneHeld = readKeystone().read;      // a change right after another keeps the first
            keystoneChecks = KEYSTONE_CHECKS;
            held.set(keystoneHeld != null);
            done.countDown();
        });
        try {
            return done.await(KEYSTONE_HOLD_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) && held.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Puts the held keystone back when it reads differently, again in a second until the checks are used up. Worker. */
    private void keepKeystone() {
        if (keystoneHeld == null) return;
        boolean last = --keystoneChecks <= 0;
        restoreHeldKeystone(last);
        if (!last) worker.postDelayed(keystoneKeeper, KEYSTONE_CHECK_MS);
        else keystoneHeld = null;
    }

    /** A screen is about to use the keystone: the held one goes back now and is no longer kept. Worker thread. */
    private void endKeystoneHold() {
        if (keystoneHeld == null) return;
        worker.removeCallbacks(keystoneKeeper);
        restoreHeldKeystone(false);      // the screen sends the whole setting itself when it opens and leaves
        keystoneHeld = null;
    }

    private void restoreHeldKeystone(boolean always) {
        KeystoneResult r = readKeystone();
        if (!always && (!r.ok || KeystoneSession.sameCoordinates(r.read, keystoneHeld))) return;
        lastKeystoneRead = keystoneHeld.clone();       // read before the 3D change: never refused as "not the value read"
        if (!setKeystone(KeystoneSession.STARTUP, -1, keystoneHeld, "3d change").ok) return;
        SystemClock.sleep(KeystoneSession.SAVE_DELAY_MS);
        if (setKeystone(KeystoneSession.SET, -1, keystoneHeld, "3d change").ok) {
            SystemClock.sleep(KeystoneSession.SAVE_DELAY_MS);
            setKeystone(KeystoneSession.SAVE, -1, keystoneHeld, "3d change");
        }
        setKeystone(KeystoneSession.TERMINATE, -1, keystoneHeld, "3d change");      // also after a failed SET
    }
}
