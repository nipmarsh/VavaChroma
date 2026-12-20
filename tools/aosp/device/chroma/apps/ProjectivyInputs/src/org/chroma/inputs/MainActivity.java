package org.chroma.inputs;

import android.app.Activity;
import android.content.Intent;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

import org.prism.projector.core.InputIds;

/**
 * Opens the input Projectivy asks for, by VAVA's names. Projectivy's HDMI 1..4 are Android's ports 1..4
 * (HW5..HW8). On the projector VAVA calls HW7 "HDMI 1", HW6 "HDMI 2", HW5 "HDMI 3", and the fourth
 * place is the AV input (HW2). Any other input goes through unchanged. The ids and numbers are Prism core's
 * InputIds (one table); like the input bar, a switch to one of them first writes general_last_channel.
 */
public class MainActivity extends Activity {
    private static final String TAG = "ChromaInputs";
    private static final String LAST = "general_last_channel";   // = InputSwitchSession.LAST in Prism core
    // The ids are InputIds'; Projectivy's port ids are its HDMI id with the port digit changed (HW5..HW8).
    private static final String HDMI_PORT = hdmiPrefix();

    /** InputIds' HDMI id without its last digit: "com.mediatek.tvinput/.hdmi.HDMIInputService/HW". */
    private static String hdmiPrefix() {
        String id = InputIds.tifId(InputIds.HDMI1);
        return id.substring(0, id.length() - 1);
    }

    static String vavaInput(String id) {
        if (id == null) return null;
        if (id.length() == HDMI_PORT.length() + 1 && id.startsWith(HDMI_PORT)) {
            switch (id.charAt(HDMI_PORT.length())) {
                case '5': return InputIds.tifId(InputIds.HDMI1);
                case '6': return InputIds.tifId(InputIds.HDMI2);
                case '7': return InputIds.tifId(InputIds.HDMI3);
                case '8': return InputIds.tifId(InputIds.AV);
                default: break;
            }
        }
        return id;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        Uri data = in.getData();
        String id = data != null && data.getPathSegments().size() >= 2 ? data.getPathSegments().get(1) : null;
        String target = vavaInput(id);
        Intent out = new Intent(Intent.ACTION_VIEW)
                .setClassName("com.mediatek.wwtv.tvcenter", "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (in.getExtras() != null) out.putExtras(in.getExtras());
        out.setData(target != null ? TvContract.buildChannelUriForPassthroughInput(target) : data);
        Log.i(TAG, "Projectivy input " + id + " -> " + target);
        int number = InputIds.number(target);
        if (number != InputIds.NONE) {
            // Same note as Prism's input bar: LiveTV reads the last channel to know which input to play.
            boolean written = false;
            try {
                written = Settings.Global.putInt(getContentResolver(), LAST, number);
            } catch (RuntimeException e) {
                Log.w(TAG, "cannot write " + LAST, e);
            }
            if (!written) Log.w(TAG, "last channel write failed: " + number);   // the switch still goes
        }
        try {
            startActivity(out);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot open the input", e);
        }
        finish();
    }
}
