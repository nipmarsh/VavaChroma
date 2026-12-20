package org.prism.projector;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.provider.Settings;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

/**
 * A Help answer's animation (res/raw/help_aN.mp4, made by tools/make-help-anims.swift): a short silent clip on a Prism
 * glass card, as wide as the card and 16:9. It loops muted, with no controls, never takes the focus and asks for no
 * audio focus. {@link #play()} / {@link #pause()} follow the page; {@link #release()} frees the player. If the clip
 * cannot play, the card hides itself (the answer text stays). With animations turned off (animator duration scale 0)
 * the first picture is shown still.
 */
final class HelpClipView extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final String TAG = "PrismHelp";

    /** The clip's raw resource for answer index i (0-based, as AboutHelpActivity.ANSWERS), or 0 when there is none. */
    static int clipFor(Context c, int answer) {
        return c.getResources().getIdentifier("help_a" + (answer + 1), "raw", c.getPackageName());
    }

    private final int res;
    private final TextureView video;
    private MediaPlayer player;
    private Surface surface;
    private boolean wanted, prepared;
    /** A clip that is not ready after 5 s (a stuck decoder) hides its card, as an error does. */
    private final Runnable stuck = () -> {
        if (player != null && !prepared) {
            Log.w(TAG, "help clip not ready after 5 s: card hidden");
            release();
            setVisibility(View.GONE);
        }
    };

    HelpClipView(Context c, int res) {
        super(c);
        this.res = res;
        int radius = Ui.px(c, 24);
        setBackground(Ui.shape(Ui.GLASS, radius, Math.max(1, Ui.px(c, 2)), Ui.EDGE));
        int pad = Ui.px(c, 12);
        setPadding(pad, pad, pad, pad);
        setFocusable(false);
        FrameLayout clip = new FrameLayout(c);              // rounds the picture's corners
        clip.setBackground(Ui.shape(0xFF000000, radius - pad / 2f, 0, 0));
        clip.setClipToOutline(true);
        video = new TextureView(c);
        video.setSurfaceTextureListener(this);
        video.setFocusable(false);
        clip.addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(clip, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int inner = width - getPaddingLeft() - getPaddingRight();
        int height = inner * 9 / 16 + getPaddingTop() + getPaddingBottom();
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    /** Starts (or resumes) the loop once the picture surface exists. */
    void play() {
        wanted = true;
        if (player != null && prepared && !still() && !player.isPlaying()) player.start();
        else if (player == null && surface != null) open();
    }

    void pause() {
        wanted = false;
        if (player != null && prepared && player.isPlaying()) player.pause();
    }

    void release() {
        removeCallbacks(stuck);
        wanted = false;
        prepared = false;
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private boolean still() {
        return Settings.Global.getFloat(getContext().getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    private void open() {
        try (AssetFileDescriptor fd = getResources().openRawResourceFd(res)) {
            MediaPlayer p = new MediaPlayer();
            player = p;
            p.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            p.setSurface(surface);
            p.setLooping(true);
            p.setVolume(0f, 0f);
            p.setOnErrorListener((mp, what, extra) -> {
                Log.w(TAG, "help clip error " + what + "/" + extra + ": card hidden");
                release();
                setVisibility(View.GONE);
                return true;
            });
            p.setOnPreparedListener(mp -> {
                prepared = true;
                if (still()) mp.seekTo(0);
                else if (wanted) mp.start();
            });
            p.prepareAsync();
            postDelayed(stuck, 5000);
        } catch (Exception e) {                               // a broken clip never breaks the Help
            Log.w(TAG, "help clip cannot open: " + e);
            release();
            setVisibility(View.GONE);
        }
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        if (wanted) open();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        boolean keep = wanted;                              // the page still wants the clip when the surface returns
        release();
        wanted = keep;
        if (surface != null) {
            surface.release();
            surface = null;
        }
        return true;
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) { }
}
