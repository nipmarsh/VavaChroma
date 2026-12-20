package org.prism.projector;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.prism.projector.core.AudioSyncSession;
import org.prism.projector.core.AudioValueSession;

/**
 * VAVA's Audio-video Sync bar (SyncFragment, bottom_base seek type), in Prism's dark glass look: a floating glass bar
 * at the bottom (48 from the edges, rounded 36); in it the title (30 px medium, primary ink), the seek bar (1250 px,
 * white 12 % track with white fill, white round knob, no focus background) and the value (30 px, secondary ink).
 * Range 0..10, Left/Right step 1. The bar is set before its listener, so opening writes nothing; each change puts
 * sound_audio_video_sync and sends VAVA's speaker delay (value x 25 ms) to the audio HAL. Back closes.
 *
 * <p>Test hook (.AudioSyncHook, WRITE_SECURE_SETTINGS holders only): {@code --ei sync N} sets N as a key press
 * would; {@code --ez undo true} puts back the value read on open (and its delay).
 */
public class AudioSyncActivity extends Activity implements HardwareGuard.Listener {
    private static final String TAG = HardwareGuard.TAG;
    private HardwareGuard guard;
    private final AudioSyncSession session = new AudioSyncSession();
    private SeekBar bar;
    private TextView value;
    private boolean loaded, closing;
    private Intent pending;
    private final SeekBar.OnSeekBarChangeListener listener = new SeekBar.OnSeekBarChangeListener() {
        @Override
        public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
            write(progress);
        }

        @Override
        public void onStartTrackingTouch(SeekBar s) {}

        @Override
        public void onStopTrackingTouch(SeekBar s) {}
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        build();
        if (b == null && AudioActivity.viaHook(getIntent(), "AudioSyncHook")) pending = getIntent();
        final ContentResolver cr = getContentResolver();
        AudioActivity.worker().post(() -> {
            int v = AudioActivity.readInt(cr, AudioSyncSession.KEY, AudioSyncSession.DEFAULT);
            AudioActivity.main().post(() -> {
                if (isFinishing()) return;
                session.open(v);
                int p = AudioSyncSession.progressOf(v == AudioValueSession.UNREAD ? AudioSyncSession.DEFAULT : v);
                bar.setProgress(p);                     // before the listener: no write on open (VAVA)
                value.setText(String.valueOf(v == AudioValueSession.UNREAD ? AudioSyncSession.DEFAULT : v));
                bar.setOnSeekBarChangeListener(listener);
                loaded = true;
                Log.i(TAG, "audio sync screen opened, " + AudioSyncSession.KEY + "=" + v);
                Intent i = pending;
                pending = null;
                if (i != null) hook(i);
            });
        });
    }

    private void build() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        FrameLayout root = new FrameLayout(this);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER);
        Ui.glass(strip, 36);
        TextView title = new TextView(this);
        title.setText(R.string.audio_sync);
        title.setTextColor(Ui.INK_ON);
        Ui.text(title, 30, 500);
        title.setSingleLine(true);
        strip.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar = new SeekBar(this);
        bar.setMax(AudioSyncSession.MAX);
        bar.setKeyProgressIncrement(1);
        bar.setBackground(null);
        bar.setSplitTrack(false);
        bar.setPadding(Ui.px(this, 40), 0, Ui.px(this, 40), 0);
        bar.setMinHeight(Ui.px(this, 10));
        bar.setMaxHeight(Ui.px(this, 10));
        bar.setProgressDrawable(track());
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(0xFFFFFFFF);
        thumb.setSize(Ui.px(this, 44), Ui.px(this, 44));
        bar.setThumb(thumb);
        strip.addView(bar, new LinearLayout.LayoutParams(Ui.px(this, 1250), Ui.px(this, 60)));
        value = new TextView(this);
        value.setTextColor(Ui.INK_DIM);
        Ui.text(value, 30, 500);
        value.setSingleLine(true);
        strip.addView(value, new LinearLayout.LayoutParams(Ui.px(this, 74), ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout box = new FrameLayout(this);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 150), Gravity.BOTTOM);
        sp.leftMargin = sp.rightMargin = sp.bottomMargin = Ui.px(this, Ui.EDGE_GAP);
        box.addView(strip, sp);
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 150 + Ui.EDGE_GAP), Gravity.BOTTOM));
        bar.requestFocus();
    }

    private Drawable track() {
        float r = Ui.px(this, 5);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.TRACK);
        bg.setCornerRadius(r);
        GradientDrawable fg = new GradientDrawable();
        fg.setColor(Ui.INK_ON);
        fg.setCornerRadius(r);
        LayerDrawable l = new LayerDrawable(new Drawable[] {bg, new ClipDrawable(fg, Gravity.START, ClipDrawable.HORIZONTAL)});
        l.setId(0, android.R.id.background);
        l.setId(1, android.R.id.progress);
        return l;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!AudioActivity.viaHook(intent, "AudioSyncHook")) return;
        if (!loaded) pending = intent; else hook(intent);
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

    /** VAVA's onProgressChanged: the setting, the value text, then the speaker delay (worker thread, in order). */
    private void write(int progress) {
        if (!session.accepts(progress)) return;
        session.written(progress);
        value.setText(String.valueOf(progress));
        put(progress, AudioSyncSession.delayOf(progress));
    }

    private void put(int stored, int delay) {
        final Context app = getApplicationContext();
        AudioActivity.worker().post(() -> {
            AudioActivity.put(app.getContentResolver(), AudioSyncSession.KEY, stored);
            guard.audioSetSpeakerDelay(delay);
        });
    }

    private void hook(Intent i) {
        if (i.getBooleanExtra("undo", false)) {
            Integer back = session.undoTarget();
            if (back == null) {
                Log.i(TAG, "write " + AudioSyncSession.KEY + " undo: nothing to undo");
                return;
            }
            int p = AudioSyncSession.progressOf(back);
            bar.setOnSeekBarChangeListener(null);      // the bar follows without writing again
            bar.setProgress(p);
            value.setText(String.valueOf(back));
            session.written(back);
            put(back, AudioSyncSession.delayOf(p));
            bar.setOnSeekBarChangeListener(listener);
            return;
        }
        if (i.hasExtra("sync")) {
            int v = i.getIntExtra("sync", -1);
            if (!session.accepts(v)) {
                Log.w(TAG, "write " + AudioSyncSession.KEY + "=" + v + " result=refused: not 0..10");
                return;
            }
            if (v == bar.getProgress()) write(v);     // no change event: write it the same way
            else bar.setProgress(v);                  // the listener writes, as a key press does
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!loaded && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;
        super.onBackPressed();
    }
}
