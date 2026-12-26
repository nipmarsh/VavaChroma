package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

import org.prism.projector.core.OtaFinish;
import org.prism.projector.core.OtaStatus;

/**
 * The projector's own second restart after an update ({@link OtaFinish} has the rules), opened by
 * {@link OtaResultNoticeJob} at the update's first start: a glass card says so for {@link #SHOW_MS}, then the
 * cool-down ({@link CoolDownGate}: at once when cool; MBOOT leaves the projector hot) and the restart. Back does
 * nothing, and another key that leaves the card (Home, an app or source key) brings it back while the restart goes on:
 * leaving it used to cancel the restart in silence (user 2026-12-24, 2.0.4). Only standby cancels it: the next start,
 * whenever it comes, is then the second one. The result is remembered before the restart is asked, so it can never loop.
 * Log lines: {@code ota finish <what>}.
 */
public class OtaFinishActivity extends Activity {
    private static final long SHOW_MS = 6_000, AGAIN_MS = 300, GIVE_UP_MS = 30_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private CoolDownGate gate;
    private boolean asked;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        gate = new CoolDownGate(this, R.string.update_finish_title);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(p, 48);
        int pad = Ui.px(this, 48);
        p.setPadding(pad, pad, pad, pad);
        p.addView(line(R.string.update_finish_title, 34, 600));
        TextView body = line(R.string.update_finish_body, 26, 500);
        body.setPadding(0, Ui.px(this, 28), 0, 0);
        p.addView(body);
        root.addView(p, new FrameLayout.LayoutParams(Ui.px(this, 720), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        setContentView(root);
        Log.i(HardwareGuard.TAG, "ota finish screen");
        main.postDelayed(() -> gate.run(null, this::restart), SHOW_MS);
    }

    private TextView line(int text, int size, int weight) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        Ui.text(t, size, weight);
        return t;
    }

    @Override
    protected void onStart() {
        super.onStart();
        BootCoolCard.aside("finish", true);        // this screen says why the fans run
        gate.attach();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (asked || isFinishing()) return;
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm == null || !pm.isInteractive()) {
            Log.i(HardwareGuard.TAG, "ota finish: standby, no restart");
            close();
            return;
        }
        // the countdown or the cooling goes on meanwhile; the card says why the projector is about to restart
        Log.i(HardwareGuard.TAG, "ota finish left: shown again");
        main.postDelayed(this::showAgain, AGAIN_MS);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        BootCoolCard.aside("finish", false);
        gate.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // the restart is decided, as on the cooling screen
    }

    private void showAgain() {
        if (asked || isFinishing()) return;
        try {
            getApplicationContext().startActivity(new Intent(this, OtaFinishActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));      // singleTask: this one comes to the front
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "ota finish: not shown again: " + e);
        }
    }

    private void close() {
        main.removeCallbacksAndMessages(null);
        gate.end();
        finish();
    }

    private void restart() {
        if (isFinishing() || asked) return;
        File f = new File(AboutUpdateActivity.STATUS_PATH);
        OtaStatus s = OtaStatus.parse(GeneralFactory.readSmall(f, OtaStatus.LINE_MAX + 2));
        long mtime = f.lastModified();
        SharedPreferences p = getSharedPreferences(OtaResultNoticeJob.PREFS, MODE_PRIVATE);
        PowerManager pm = getSystemService(PowerManager.class);
        // kept on disk before the restart: without that, no restart (it could come again at every start)
        if (!OtaFinish.due(s, mtime, p.getString(OtaResultNoticeJob.KEY_FINISHED, null), pm != null && pm.isInteractive())
                || !p.edit().putString(OtaResultNoticeJob.KEY_FINISHED, OtaFinish.key(s, mtime)).commit()) {
            Log.w(HardwareGuard.TAG, "ota finish: no restart, status " + s.line());
            close();
            return;
        }
        asked = true;
        Log.i(HardwareGuard.TAG, "ota finish: restart asked");
        main.postDelayed(this::close, GIVE_UP_MS);      // still here: the restart did not come
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                // a plain restart: "ota" with no update for MBOOT to write leaves the projector in standby (device
                // 2026-12-18, chroma-ota.c ERASE_REBOOT; again here with 2.0.3 on 2026-12-24)
                app.getSystemService(PowerManager.class).reboot(null);
            } catch (RuntimeException e) {
                Log.w(HardwareGuard.TAG, "ota finish: restart refused: " + e);
                main.post(this::close);
            }
        }, "ota-finish").start();
    }
}
