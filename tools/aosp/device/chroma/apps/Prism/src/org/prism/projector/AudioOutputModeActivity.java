package org.prism.projector;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;

import org.prism.projector.core.AudioOutputModeSession;
import org.prism.projector.core.AudioValueSession;

/**
 * VAVA's Output Mode list (OutputTypeFragment): rows RAW and PCM, the check mark (ic_signal_white 20dp, 60dp from
 * the right) on the value in use and the focus on it, no description. OK puts g_audio__spdif (MtkTvConfig) and the
 * list stays open; Back closes it.
 *
 * <p>Not finished: Prism has no transport to MtkTvConfig (MediaTek's TV JNI), so the value is unreadable and every
 * write is refused and logged. The Audio menu shows the row greyed, so this screen only opens if a transport is
 * added to {@link HardwareGuard#audioReadSpdif}. No test hook: there is nothing it could write.
 */
public class AudioOutputModeActivity extends Activity implements HardwareGuard.Listener {
    private static final String TAG = HardwareGuard.TAG;
    private HardwareGuard guard;
    private final AudioOutputModeSession session = new AudioOutputModeSession();
    private final View[] checks = new View[AudioOutputModeSession.values().length];
    private final View[] rows = new View[checks.length];

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        Ui.Panel panel = Ui.sidePanel(this, R.string.audio_output_mode);
        int[] values = AudioOutputModeSession.values();
        for (int k = 0; k < values.length; k++) {
            final int v = values[k];
            LinearLayout r = Ui.row(this, getString(v == AudioOutputModeSession.RAW
                    ? R.string.audio_output_raw : R.string.audio_output_pcm), true);
            View chevron = AudioActivity.forward(r);
            chevron.setVisibility(View.GONE);
            Ui.Check c = new Ui.Check(this);
            c.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(this, 40), Ui.px(this, 40));
            cp.setMarginStart(Ui.px(this, 12));
            r.addView(c, cp);
            r.setOnClickListener(x -> choose(v));
            panel.list.addView(r);
            checks[k] = c;
            rows[k] = r;
        }
        rows[0].requestFocus();
        AudioActivity.worker().post(() -> {
            int v = guard.audioReadSpdif();
            AudioActivity.main().post(() -> {
                if (isFinishing()) return;
                if (v != AudioValueSession.UNREAD) {
                    session.open(v);
                    int row = AudioOutputModeSession.rowOf(AudioOutputModeSession.shown(v));
                    checks[row].setVisibility(View.VISIBLE);
                    rows[row].requestFocus();
                }
                Log.i(TAG, "audio output mode screen opened, g_audio__spdif="
                        + (v == AudioValueSession.UNREAD ? "unreadable" : String.valueOf(v)));
            });
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);
    }

    @Override
    protected void onStop() {
        guard.stop(this);
        super.onStop();
    }

    private void choose(int v) {
        Log.w(TAG, "write g_audio__spdif=" + v + " result=refused: no MtkTvConfig transport in Prism");
    }
}
