package org.prism.projector;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;

import java.util.List;

import org.prism.projector.core.EngineChoice;
import org.prism.projector.core.MediaTrack;

/**
 * Plays with Media3 first and moves to the platform MediaPlayer when Media3 rejects the file (EngineChoice.fallback).
 * The host is itself a PlayerEngine, so the caller keeps one object while the engine behind it changes. After a
 * fallback, the next error goes to the caller, once per open().
 */
final class EngineHost implements PlayerEngine {
    private final Context context;
    private Listener caller;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PlayerEngine engine;
    private EngineChoice.Engine kind;
    private SurfaceHolder holder;
    private Uri uri;
    private long startMs;
    private float speed = 1f;
    private float volume = 1f;
    private boolean wantPlay;
    private boolean errorSent;
    /** The engine each open() starts on: EngineChoice.first(), or PLATFORM for the player's test hook. */
    private EngineChoice.Engine firstEngine = EngineChoice.first();

    static PlayerEngine create(Context c, EngineChoice.Engine e) {
        return e == EngineChoice.Engine.PLATFORM ? new PlatformEngine(c) : new Media3Engine(c);
    }

    /** Opens uri at startMs on the first engine (Media3), drawing on holder (null for audio). */
    static PlayerEngine openWithFallback(Context c, Uri uri, long startMs, SurfaceHolder holder, Listener l) {
        EngineHost h = host(c, holder, l);
        h.open(uri, startMs);
        return h;
    }

    /** A host with nothing open yet (the caller opens; the video player's test hook may choose the engine first). */
    static EngineHost host(Context c, SurfaceHolder holder, Listener l) {
        EngineHost h = new EngineHost(c, l);
        h.setSurface(holder);
        return h;
    }

    private EngineHost(Context c, Listener l) {
        context = c;
        caller = l;
    }

    /** Test hook only (VideoPlayerHook extra "engine"): the engine the next open() starts on. */
    void setFirstEngine(EngineChoice.Engine e) {
        firstEngine = e == null ? EngineChoice.first() : e;
    }

    /** The engine playing now (for Video info and logs). */
    EngineChoice.Engine engine() {
        return kind;
    }

    private void use(EngineChoice.Engine e) {
        if (engine != null) engine.release();
        kind = e;
        engine = create(context, e);
        engine.setListener(relay(engine));
        if (holder != null) engine.setSurface(holder);
        if (speed != 1f) engine.setSpeed(speed);
        if (volume != 1f) engine.setVolume(volume);
    }

    private void fallback(int code, EngineChoice.Engine next) {
        // A mid-file error resumes where the picture stopped, not at the open's start position.
        long at = engine != null ? engine.position() : 0;
        if (at <= 0) at = startMs;
        Log.i(TAG, "media engine fallback code=" + code + " at=" + at);
        use(next);
        engine.open(uri, at);
        if (wantPlay) engine.play();
    }

    private Listener relay(PlayerEngine owner) {
        return new Listener() {
            @Override public void onPrepared(long durationMs) {
                if (owner == engine && caller != null) caller.onPrepared(durationMs);
            }

            @Override public void onPlaying(boolean playing) {
                if (owner == engine && caller != null) caller.onPlaying(playing);
            }

            @Override public void onCompleted() {
                if (owner != engine) return;
                wantPlay = false;
                if (caller != null) caller.onCompleted();
            }

            @Override public void onError(int media3Code, String detail) {
                if (owner != engine) return;
                EngineChoice.Engine next = EngineChoice.fallback(kind, media3Code);
                if (next != null) {
                    // Not inside the failed player's own callback: release it from the looper.
                    handler.post(() -> {
                        if (owner == engine) fallback(media3Code, next);
                    });
                    return;
                }
                if (errorSent) return;
                errorSent = true;
                if (caller != null) caller.onError(media3Code, detail);
            }

            @Override public void onVideoSize(int w, int h, float pixelRatio) {
                if (owner == engine && caller != null) caller.onVideoSize(w, h, pixelRatio);
            }

            @Override public void onTracksChanged() {
                if (owner == engine && caller != null) caller.onTracksChanged();
            }

            @Override public void onCues(CharSequence text, Bitmap image, RectF imageBox) {
                if (owner == engine && caller != null) caller.onCues(text, image, imageBox);
            }

            @Override public void onDecoder(String videoDecoder, String audioDecoder) {
                if (owner == engine && caller != null) caller.onDecoder(videoDecoder, audioDecoder);
            }
        };
    }

    /** Replaces the listener openWithFallback was given; the relays forward to the new one. */
    @Override public void setListener(Listener l) {
        caller = l;
    }

    @Override public void setSurface(SurfaceHolder h) {
        holder = h;
        if (engine != null) engine.setSurface(h);
    }

    /** Each open starts again on Media3 (or on the engine a test hook chose). */
    @Override public void open(Uri u, long start) {
        uri = u;
        startMs = Math.max(0, start);
        errorSent = false;
        wantPlay = false;
        handler.removeCallbacksAndMessages(null);
        if (engine == null || kind != firstEngine) use(firstEngine);
        engine.open(uri, startMs);
    }

    @Override public void play() {
        wantPlay = true;
        if (engine != null) engine.play();
    }

    @Override public void pause() {
        wantPlay = false;
        if (engine != null) engine.pause();
    }

    @Override public void release() {
        handler.removeCallbacksAndMessages(null);
        if (engine != null) engine.release();
        engine = null;
    }

    @Override public void seek(long ms) {
        if (engine != null) engine.seek(ms);
    }

    @Override public long position() {
        return engine != null ? engine.position() : 0;
    }

    @Override public long duration() {
        return engine != null ? engine.duration() : -1;
    }

    @Override public boolean playing() {
        return engine != null && engine.playing();
    }

    @Override public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        if (engine != null) engine.setVolume(volume);
    }

    @Override public void setSpeed(float s) {
        speed = Math.max(0.5f, Math.min(2f, s));
        if (engine != null) engine.setSpeed(speed);
    }

    @Override public List<MediaTrack> audioTracks() {
        return engine != null ? engine.audioTracks() : new java.util.ArrayList<>();
    }

    @Override public List<MediaTrack> textTracks() {
        return engine != null ? engine.textTracks() : new java.util.ArrayList<>();
    }

    @Override public void selectAudio(int id) {
        if (engine != null) engine.selectAudio(id);
    }

    @Override public void selectText(int id) {
        if (engine != null) engine.selectText(id);
    }

    @Override public int audioSessionId() {
        return engine != null ? engine.audioSessionId() : 0;
    }

    @Override public String videoFormat() {
        return engine != null ? engine.videoFormat() : "";
    }

    @Override public float frameRate() {
        return engine != null ? engine.frameRate() : 0f;
    }
}
