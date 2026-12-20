package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.util.Log;

import org.prism.projector.core.InputIds;
import org.prism.projector.core.InputSwitchSession;

/**
 * Behind the input cards other home screens list (.TileHdmi1..3, .TileAv and their "On" twins; VavaMenu's ToolActivity
 * did the same): reads the alias's meta-data {@code input} (VAVA's input number) and goes through the same path as
 * Prism Home's input tile ({@link HomeActivity#switchTo}): a fresh {@link InputSwitchSession}, SWITCH writes
 * general_last_channel and starts LiveTV on the passthrough URI (undo if the start fails). No UI (Theme.NoDisplay),
 * finishes in onCreate. Not exported itself: only the aliases are, and they carry no extras that are read.
 */
public class InputTileActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final String TV_PKG = "com.mediatek.wwtv.tvcenter";
    private static final String TV_MAIN = "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int n = InputIds.NONE;
        try {
            ActivityInfo ai = getPackageManager().getActivityInfo(getComponentName(),
                    PackageManager.GET_META_DATA | PackageManager.MATCH_DISABLED_COMPONENTS);   // swapped out meanwhile
            if (ai.metaData != null) n = ai.metaData.getInt("input", InputIds.NONE);
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(TAG, "input tile: " + e);
        }
        if (InputIds.valid(n)) switchTo(n);
        else Log.w(TAG, "input tile " + getComponentName().getShortClassName() + ": no input");
        finish();
    }

    /**
     * {@link InputSwitchSession#noSignal} for input n, from TvInputManager now: the port's own state, and whether a CEC
     * device (an input whose parent is that port) is listed. Anything unreadable counts as no (the switch goes ahead).
     */
    private boolean noSignal(int n) {
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            String port = InputIds.tifId(n);
            boolean cec = false;
            for (TvInputInfo info : tim.getTvInputList()) cec |= port.equals(info.getParentId());
            return InputSwitchSession.noSignal(tim.getInputState(port), cec);
        } catch (RuntimeException e) {
            Log.w(TAG, "input tile noSignal: " + e);
            return false;
        }
    }

    private void switchTo(int n) {
        InputSwitchSession session = new InputSwitchSession(new SettingsStore(getApplicationContext().getContentResolver()));
        session.open();
        InputSwitchSession.Decision d = session.choose(n, false, noSignal(n));
        String target = session.target();
        boolean ok = d != InputSwitchSession.Decision.REFUSED;
        try {
            if (d == InputSwitchSession.Decision.SWITCH) {
                startActivity(new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(target))
                        .setClassName(TV_PKG, TV_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "input tile start failed: " + e);
            ok = false;
            if (d == InputSwitchSession.Decision.SWITCH) {
                Log.w(TAG, "input tile undo after failed start " + (session.undo() ? "ok" : "error"));
            }
        }
        Log.i(TAG, "input tile switch n=" + n + " target=" + target + " decision=" + d + " result=" + (ok ? "ok" : "error"));
    }
}
