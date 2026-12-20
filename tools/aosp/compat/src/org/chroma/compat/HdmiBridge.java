package org.chroma.compat;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.hdmi.HdmiControlManager;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.Settings;
import android.util.Log;

import com.mediatek.twoworlds.tv.MtkTvConfig;

/**
 * VAVA's HDMI quick panel (MENU on an HDMI input; the same library sits in LiveTV, ProjectorSettings and the XM
 * players) only writes Settings.Global for two of its rows and leaves the hardware to someone else:
 *   "HDMI2.0"       tv_input_hdmi_edid_version -> MtkTvConfig g_fusion_picture__hdmi_edid_version
 *   "Aspect ratio"  picture_format             -> MtkTvConfig g_fusion_picture__pictrue_format
 * On VAVA's Android 9 that someone was TVMenuSettingsService of MediaTek's TvSettingsPlus (com.android.tv.settings,
 * started by its BOOT_COMPLETED receiver): at start it copied each MtkTvConfig value into its Global key, then it
 * watched the Global keys and wrote every change back to MtkTvConfig (plain integers for these two keys). Android 13
 * has AOSP's TV Settings instead, so the two rows changed nothing. This class does that same job for those two keys.
 *
 * Its "CEC Function" row writes Global hdmi_control_keyevent, hdmi_control_auto_wakeup_enabled and
 * hdmi_control_auto_device_off_enabled. Android 13's HDMI-CEC service keeps its settings in its own store and reads
 * none of these Global keys, so the CEC row is passed on here too: hdmi_control_keyevent (the user's choice, the key
 * VAVA's PoweronService, ShutDownService and LiveTV read) -> HdmiControlManager tv_wake_on_one_touch_play and
 * tv_send_standby_on_sleep, the two settings the Android 9 Global keys stood for.
 *
 * Keys the panel reads but nothing has written yet show a made-up ON. At start they get the real state, once:
 *   hdr_enabled            <- MtkTvConfig g_video__vid_hdr (not 0 -> 1); the panel's HDR row writes both itself
 *   hdmi_control_keyevent  <- 1 when the CEC service has both settings above on, else 0
 *
 * Started from VAVA's ProjectorSettings PoweronService.onCreate (it runs from boot as system; patch-vava-apks.sh,
 * compat/hook-hdmi-bridge.py). Everything runs on its own thread. Logs under "ChromaHdmi".
 */
public final class HdmiBridge {
    private static final String TAG = "ChromaHdmi";
    /** Global key, MtkTvConfig id: copied both ways, as TvSettingsPlus did. */
    static final String[][] CONFIG = {
        {"tv_input_hdmi_edid_version", "g_fusion_picture__hdmi_edid_version"},
        {"picture_format", "g_fusion_picture__pictrue_format"},
    };
    static final String CEC_KEY = "hdmi_control_keyevent";
    static final String HDR_KEY = "hdr_enabled";
    static final String HDR_CONFIG = "g_video__vid_hdr";

    private static boolean started;

    private HdmiBridge() {}

    /** Once per process. Never throws: a failure only leaves the panel as it was. */
    public static synchronized void start(Context context) {
        if (started) return;
        started = true;
        try {
            final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            HandlerThread t = new HandlerThread("chroma-hdmi");
            t.start();
            final Handler h = new Handler(t.getLooper());
            h.post(new Runnable() {
                @Override public void run() {
                    init(app, h);
                }
            });
        } catch (Throwable e) {
            Log.w(TAG, "start failed: " + e);
        }
    }

    static void init(final Context c, Handler h) {
        final ContentResolver cr = c.getContentResolver();
        for (String[] m : CONFIG) {
            try {
                syncToSetting(cr, m[0], m[1]);
            } catch (Throwable e) {
                Log.w(TAG, m[1] + " read failed: " + e);
            }
        }
        try {
            if (Settings.Global.getString(cr, HDR_KEY) == null) {
                int hw = MtkTvConfig.getInstance().getConfigValue(HDR_CONFIG);
                Settings.Global.putInt(cr, HDR_KEY, hw != 0 ? 1 : 0);
                Log.i(TAG, HDR_KEY + " was unset: now " + (hw != 0 ? 1 : 0) + " from " + HDR_CONFIG + "=" + hw);
            }
        } catch (Throwable e) {
            Log.w(TAG, HDR_KEY + " init failed: " + e);
        }
        try {
            initCec(c, cr);
        } catch (Throwable e) {
            Log.w(TAG, "CEC init failed: " + e);
        }
        ContentObserver o = new ContentObserver(h) {
            @Override public void onChange(boolean self, Uri uri) {
                String key = uri == null ? null : uri.getLastPathSegment();
                if (key == null) return;
                try {
                    if (CEC_KEY.equals(key)) {
                        cecToService(c, cr);
                        return;
                    }
                    for (String[] m : CONFIG) {
                        if (m[0].equals(key)) settingToConfig(cr, m[0], m[1]);
                    }
                } catch (Throwable e) {
                    Log.w(TAG, key + " change not passed on: " + e);
                }
            }
        };
        for (String[] m : CONFIG) cr.registerContentObserver(Settings.Global.getUriFor(m[0]), false, o);
        cr.registerContentObserver(Settings.Global.getUriFor(CEC_KEY), false, o);
        Log.i(TAG, "watching " + CONFIG[0][0] + ", " + CONFIG[1][0] + ", " + CEC_KEY);
    }

    /** Start: the hardware value wins (TvSettingsPlus' syncConfigDataToSetting). */
    static void syncToSetting(ContentResolver cr, String key, String config) {
        int hw = MtkTvConfig.getInstance().getConfigValue(config);
        String cur = Settings.Global.getString(cr, key);
        if (!String.valueOf(hw).equals(cur)) {
            Settings.Global.putInt(cr, key, hw);
            Log.i(TAG, key + " " + cur + " -> " + hw + " (from " + config + ")");
        } else {
            Log.i(TAG, key + " = " + config + " = " + hw);
        }
    }

    /** A change of the Global key: written to MtkTvConfig when it differs, then read back. */
    static void settingToConfig(ContentResolver cr, String key, String config) {
        int v;
        try {
            v = Integer.parseInt(Settings.Global.getString(cr, key).trim());
        } catch (RuntimeException e) {
            Log.w(TAG, key + " is not a number, " + config + " left alone");
            return;
        }
        MtkTvConfig tv = MtkTvConfig.getInstance();
        int hw = tv.getConfigValue(config);
        if (hw == v) {
            Log.i(TAG, key + "=" + v + ": " + config + " already " + hw);
            return;
        }
        int r = tv.setConfigValue(config, v);
        Log.i(TAG, key + "=" + v + ": " + config + " " + hw + " -> " + v + " (code " + r + ", reads " + tv.getConfigValue(config) + ")");
    }

    static void initCec(Context c, ContentResolver cr) {
        HdmiControlManager hm = (HdmiControlManager) c.getSystemService(Context.HDMI_CONTROL_SERVICE);
        if (hm == null) {
            Log.w(TAG, "no HDMI-CEC service");
            return;
        }
        if (Settings.Global.getString(cr, CEC_KEY) == null) {
            int wake = hm.getTvWakeOnOneTouchPlay(), standby = hm.getTvSendStandbyOnSleep();
            int v = wake == HdmiControlManager.TV_WAKE_ON_ONE_TOUCH_PLAY_ENABLED
                    && standby == HdmiControlManager.TV_SEND_STANDBY_ON_SLEEP_ENABLED ? 1 : 0;
            Settings.Global.putInt(cr, CEC_KEY, v);
            Log.i(TAG, CEC_KEY + " was unset: now " + v + " (wake on play " + wake + ", standby on sleep " + standby + ")");
        } else {
            cecToService(c, cr);   // as PoweronService did with the Android 9 keys at every start
        }
    }

    /** hdmi_control_keyevent (0/1) -> the CEC service's wake-on-play and standby-on-sleep, when they differ. */
    static void cecToService(Context c, ContentResolver cr) {
        int v = Settings.Global.getInt(cr, CEC_KEY, -1);
        if (v != 0 && v != 1) return;
        HdmiControlManager hm = (HdmiControlManager) c.getSystemService(Context.HDMI_CONTROL_SERVICE);
        if (hm == null) return;
        int wake = hm.getTvWakeOnOneTouchPlay(), standby = hm.getTvSendStandbyOnSleep();
        if (wake != v) hm.setTvWakeOnOneTouchPlay(v);
        if (standby != v) hm.setTvSendStandbyOnSleep(v);
        Log.i(TAG, CEC_KEY + "=" + v + ": wake on play " + wake + " -> " + hm.getTvWakeOnOneTouchPlay()
                + ", standby on sleep " + standby + " -> " + hm.getTvSendStandbyOnSleep());
    }
}
