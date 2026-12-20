package org.prism.projector;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

import org.prism.projector.core.MediaKinds;

/**
 * Trampoline for VAVA's private appo/video, appo/audio and appo/image types (Files and other apps open media with
 * them). One activity takes all three, because a filter with "appo/video/*" is stored as the partial type "appo" and
 * three players would each match every appo/ type, which opens a chooser. The intent goes on unchanged (data, type,
 * flags, extras such as diskPath) to the player of its kind, by component.
 */
public class OpenAppoActivity extends Activity {
    private static final String TAG = "PrismOpenAppo";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        ComponentName to = null;
        switch (MediaKinds.ofType(in.getType())) {
            case VIDEO: to = new ComponentName(this, VideoPlayerActivity.class); break;
            case AUDIO: to = new ComponentName(this, MusicPlayerActivity.class); break;
            case IMAGE: to = new ComponentName(this, PhotoViewerActivity.class); break;
            default: break;
        }
        if (to != null) {
            Intent out = new Intent(in);
            out.setComponent(to);
            try {
                startActivity(out);
                Log.i(TAG, "open " + in.getType() + " scheme=" + (in.getData() == null ? null : in.getData().getScheme())
                        + " -> " + to.flattenToShortString());
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "open " + in.getType() + " failed: " + e);
            }
        } else {
            Log.w(TAG, "open: no player for type " + in.getType());
        }
        finish();
    }
}
