package org.chroma.vavamenu;

import android.app.Application;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/** Always running (persistent): input cards, screen-sharing name, popup permissions. The HDMI auto-switch is VAVA's (SmcService MonitorService, general_auto_change_signal); we have none. */
public class MenuApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        watchInputs();
        nameScreenSharing();
        allowVavaPopups();
    }

    // Input cards: each input has two cards, a plain one and a "connected" one (green mark), and
    // only one is enabled at a time, so any launcher shows whether a device is on that input.
    // VAVA's launcher showed an HDMI icon in its top bar for the same purpose.
    private static final String[][] CARDS = {
        {"HW" + Tools.HDMI1, ".Hdmi1"}, {"HW" + Tools.HDMI2, ".Hdmi2"},
        {"HW" + Tools.HDMI3, ".Hdmi3"}, {"HW" + Tools.AV, ".Av"},
    };

    private void watchInputs() {
        TvInputManager tim = getSystemService(TvInputManager.class);
        if (tim == null) return;
        tim.registerCallback(new TvInputManager.TvInputCallback() {
            @Override public void onInputStateChanged(String inputId, int state) { showInput(inputId, state); }
            @Override public void onInputAdded(String inputId) { showInput(inputId, tim.getInputState(inputId)); }
        }, new Handler(Looper.getMainLooper()));
        for (android.media.tv.TvInputInfo info : tim.getTvInputList()) {
            showInput(info.getId(), tim.getInputState(info.getId()));
        }
    }

    private void showInput(String inputId, int state) {
        if (inputId == null || !inputId.startsWith("com.mediatek.tvinput/")) return;
        for (String[] card : CARDS) {
            if (!inputId.endsWith("/" + card[0])) continue;
            boolean on = state == TvInputManager.INPUT_STATE_CONNECTED;
            Log.i(Tools.TAG, "input " + inputId + " state=" + state + " -> " + card[1] + (on ? " connected" : ""));
            setCard(card[1], !on);
            setCard(card[1] + "On", on);
        }
    }

    private void setCard(String alias, boolean enabled) {
        ComponentName cn = new ComponentName(this, getPackageName() + alias);
        int want = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        PackageManager pm = getPackageManager();
        if (pm.getComponentEnabledSetting(cn) == want) return;
        pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP);
    }

    // The AirPlay receiver (EShare) names itself from System setting eshare_device_name,
    // else from /system/ecloud (VAVAProjector-NNNN), else EShare-NNNN. Give it a clear default;
    // a name the user set in EShare is kept.
    private void nameScreenSharing() {
        try {
            String key = "eshare_device_name";
            String cur = android.provider.Settings.System.getString(getContentResolver(), key);
            if (cur == null || cur.isEmpty() || cur.startsWith("EShare-")) {
                android.provider.Settings.System.putString(getContentResolver(), key, "VAVA Chroma");
            }
            // AirPlay mode 1 announces pairing support (features 0x5A7FFFF6). In the default mode 0 it
            // announces none, so a current Mac skips pairing, yet the app still mixes the pairing secret
            // into the video key: the Mac's mirrored video decrypts to garbage (black screen).
            String mode = "eshare_airplay_mode";
            if (android.provider.Settings.System.getInt(getContentResolver(), mode, 0) != 1) {
                android.provider.Settings.System.putInt(getContentResolver(), mode, 1);
            }
        } catch (RuntimeException e) {
            Log.w("VavaMenu", "screen sharing name", e);
        }
    }

    // Android 9 let any app open a screen from the background; Android 13 blocks it unless the app may
    // "display over other apps". VAVA's apps rely on it: AirPlay opens its mirroring screen when a Mac or
    // iPhone connects (without it the sender streams into nothing: black, then the stream breaks).
    private static final String[] VAVA_POPUP_APPS = {
        "com.ecloud.eairplay", "com.ecloud.emedia", "com.ecloud.eshare.server",
        "com.airoha.ble.hid", "cn.zeasn.sunvalley.mtk9669.vstoresubclient",
    };

    private void allowVavaPopups() {
        android.app.AppOpsManager ops = getSystemService(android.app.AppOpsManager.class);
        PackageManager pm = getPackageManager();
        for (String pkg : VAVA_POPUP_APPS) {
            try {
                int uid = pm.getPackageUid(pkg, 0);
                ops.setMode(android.app.AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, pkg,
                        android.app.AppOpsManager.MODE_ALLOWED);
            } catch (PackageManager.NameNotFoundException e) {
                // not installed
            } catch (RuntimeException e) {
                Log.w("VavaMenu", "popup permission " + pkg, e);
            }
        }
    }
}
