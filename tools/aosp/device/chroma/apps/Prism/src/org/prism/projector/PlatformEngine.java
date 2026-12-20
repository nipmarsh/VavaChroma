package org.prism.projector;

import android.content.Context;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Log;
import android.view.SurfaceHolder;

import java.util.ArrayList;
import java.util.List;

import org.prism.projector.core.EngineChoice;
import org.prism.projector.core.MediaTrack;

/** The platform MediaPlayer: the fallback for files Media3 rejects. Track ids are MediaPlayer track indexes. */
final class PlatformEngine implements PlayerEngine {
    /** Media3 PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED. */
    static final int ERROR_CODE_IO = 2001;
    /** Stagefright's UNKNOWN_ERROR (INT_MIN), what MediaPlayer reports for a file it cannot open. */
    private static final int UNKNOWN_ERROR = Integer.MIN_VALUE;
    /** How long after play starts the decoder names are read (audio-only files send no rendering-start info). */
    private static final long DECODER_CHECK_MS = 1000;

    private final Context context;
    private final Handler handler = new Handler(Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper());
    private final MediaPlayer mp = new MediaPlayer();
    private final Runnable decoderCheck = this::sendDecoder;
    private Listener listener;
    private SurfaceHolder holder;
    private boolean released;
    private boolean prepared;
    private boolean wantPlay;
    private float speed = 1f;
    private long startMs;
    private String decoderSent;
    /** The target of a seek not completed yet (-1: none): getCurrentPosition() lags until onSeekComplete. */
    private long seekTarget = -1;

    PlatformEngine(Context c) {
        context = c;
        mp.setOnPreparedListener(p -> {
            if (released) return;
            prepared = true;
            if (startMs > 0) {
                seekTarget = startMs;
                mp.seekTo(startMs, MediaPlayer.SEEK_CLOSEST);
            }
            if (listener != null) {
                listener.onPrepared(duration());
                listener.onTracksChanged();
            }
            if (wantPlay) play();
        });
        mp.setOnSeekCompleteListener(p -> seekTarget = -1);
        mp.setOnCompletionListener(p -> {
            if (released) return;
            wantPlay = false;
            if (listener != null) {
                listener.onPlaying(false);
                listener.onCompleted();
            }
        });
        mp.setOnErrorListener((p, what, extra) -> {
            if (released) return true;
            int code = mediaCode(prepared, what, extra);
            Log.w(TAG, "mediaplayer error what=" + what + " extra=" + extra + " -> " + code);
            wantPlay = false;
            if (listener != null) listener.onError(code, "MediaPlayer what=" + what + " extra=" + extra);
            return true;
        });
        mp.setOnInfoListener((p, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && !released) sendDecoder();
            return false;
        });
        mp.setOnVideoSizeChangedListener((p, w, h) -> {
            if (w > 0 && h > 0 && listener != null && !released) listener.onVideoSize(w, h, 1f);
        });
        mp.setOnTimedTextListener((p, t) -> {
            if (listener != null && !released) listener.onCues(t == null ? null : t.getText(), null, null);
        });
    }

    /**
     * A MediaPlayer error as a Media3 code: I/O and time-outs are 2001; before the file is open (the container) or
     * an unsupported / malformed file, 3003; anything else (decoding) 4001.
     */
    static int mediaCode(boolean prepared, int what, int extra) {
        if (extra == MediaPlayer.MEDIA_ERROR_IO || extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT) return ERROR_CODE_IO;
        if (extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_MALFORMED
                || (!prepared && (extra == UNKNOWN_ERROR || what == MediaPlayer.MEDIA_ERROR_UNKNOWN))) {
            return EngineChoice.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED;
        }
        return EngineChoice.ERROR_CODE_DECODER_INIT_FAILED;
    }

    private void sendDecoder() {
        handler.removeCallbacks(decoderCheck);
        String video = "", audio = "";
        try {
            PersistableBundle m = mp.getMetrics();
            if (m != null) {
                video = m.getString(MediaPlayer.MetricsConstants.CODEC_VIDEO, "");
                audio = m.getString(MediaPlayer.MetricsConstants.CODEC_AUDIO, "");
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer metrics: " + e);
        }
        String key = video + "|" + audio;
        if (key.equals(decoderSent)) return;
        decoderSent = key;
        Log.i(TAG, "media decoder video=" + Media3Engine.orNone(video) + " audio=" + Media3Engine.orNone(audio));
        if (listener != null) listener.onDecoder(video, audio);
    }

    @Override public void setListener(Listener l) {
        listener = l;
    }

    /** MediaPlayer refuses a holder whose surface is not there yet (or any more), so it follows the holder. */
    private final SurfaceHolder.Callback surfaceCallback = new SurfaceHolder.Callback() {
        @Override public void surfaceCreated(SurfaceHolder h) {
            if (!released) display(h);
        }

        @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) {}

        @Override public void surfaceDestroyed(SurfaceHolder h) {
            if (!released) display(null);
        }
    };

    private static boolean valid(SurfaceHolder h) {
        return h != null && h.getSurface() != null && h.getSurface().isValid();
    }

    private void display(SurfaceHolder h) {
        try {
            mp.setDisplay(h);
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer surface: " + e);
        }
    }

    @Override public void setSurface(SurfaceHolder h) {
        if (released) return;
        if (holder != null) holder.removeCallback(surfaceCallback);
        holder = h;
        if (h != null) h.addCallback(surfaceCallback);
        display(valid(h) ? h : null);
    }

    @Override public void open(Uri uri, long start) {
        if (released) return;
        handler.removeCallbacks(decoderCheck);
        prepared = false;
        decoderSent = null;
        startMs = Math.max(0, start);
        seekTarget = -1;
        mp.reset();
        try {
            mp.setDataSource(context, uri);
            if (valid(holder)) display(holder);
            mp.prepareAsync();
        } catch (java.io.IOException e) {
            fail(ERROR_CODE_IO, "MediaPlayer open: " + e);
        } catch (RuntimeException e) {
            fail(EngineChoice.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, "MediaPlayer open: " + e);
        }
    }

    /** Errors found while opening are sent after open() returns, like the player's own. */
    private void fail(int code, String detail) {
        Log.w(TAG, detail + " -> " + code);
        handler.post(() -> {
            if (listener != null && !released) listener.onError(code, detail);
        });
    }

    @Override public void play() {
        if (released) return;
        wantPlay = true;
        if (!prepared) return;
        try {
            mp.start();
            // Setting a speed starts playback, so it is applied only here, while playing (also back to 1.0).
            PlaybackParams p = mp.getPlaybackParams();
            if (p.getSpeed() != speed) mp.setPlaybackParams(p.setSpeed(speed));
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer play: " + e);
            return;
        }
        if (listener != null) listener.onPlaying(true);
        if (decoderSent == null) handler.postDelayed(decoderCheck, DECODER_CHECK_MS);
    }

    @Override public void pause() {
        if (released) return;
        wantPlay = false;
        if (!prepared) return;
        try {
            if (mp.isPlaying()) mp.pause();
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer pause: " + e);
        }
        if (listener != null) listener.onPlaying(false);
    }

    @Override public void release() {
        if (released) return;
        released = true;
        listener = null;
        handler.removeCallbacks(decoderCheck);
        if (holder != null) holder.removeCallback(surfaceCallback);
        mp.release();
    }

    @Override public void seek(long ms) {
        if (released) return;
        if (!prepared) {
            startMs = Math.max(0, ms);
            return;
        }
        try {
            seekTarget = Math.max(0, ms);
            mp.seekTo(seekTarget, MediaPlayer.SEEK_CLOSEST);
        } catch (RuntimeException e) {
            seekTarget = -1;
            Log.w(TAG, "mediaplayer seek: " + e);
        }
    }

    @Override public long position() {
        if (released) return 0;
        if (!prepared) return startMs;
        if (seekTarget >= 0) return seekTarget;
        try {
            return mp.getCurrentPosition();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @Override public long duration() {
        if (released || !prepared) return -1;
        try {
            int d = mp.getDuration();
            return d > 0 ? d : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    @Override public boolean playing() {
        if (released || !prepared) return false;
        try {
            return mp.isPlaying();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override public void setVolume(float v) {
        if (released) return;
        try {
            mp.setVolume(v, v);
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer volume: " + e);
        }
    }

    @Override public void setSpeed(float s) {
        if (released) return;
        speed = Math.max(0.5f, Math.min(2f, s));
        if (!playing()) return;
        try {
            PlaybackParams p = mp.getPlaybackParams();
            mp.setPlaybackParams(p.setSpeed(speed));
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer speed: " + e);
        }
    }

    private MediaPlayer.TrackInfo[] trackInfo() {
        if (released || !prepared) return new MediaPlayer.TrackInfo[0];
        try {
            MediaPlayer.TrackInfo[] t = mp.getTrackInfo();
            return t != null ? t : new MediaPlayer.TrackInfo[0];
        } catch (RuntimeException e) {
            return new MediaPlayer.TrackInfo[0];
        }
    }

    @Override public List<MediaTrack> audioTracks() {
        return tracks(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
    }

    /** Only timed-text tracks: MediaPlayer shows other subtitle kinds through a controller apps cannot reach. */
    @Override public List<MediaTrack> textTracks() {
        return tracks(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
    }

    private List<MediaTrack> tracks(int type) {
        List<MediaTrack> out = new ArrayList<>();
        MediaPlayer.TrackInfo[] info = trackInfo();
        if (info.length == 0) return out;
        int selected;
        try {
            selected = mp.getSelectedTrack(type);
        } catch (RuntimeException e) {
            selected = -1;
        }
        for (int i = 0; i < info.length; i++) {
            if (info[i].getTrackType() != type) continue;
            MediaFormat f = info[i].getFormat();
            String mime = f != null && f.containsKey(MediaFormat.KEY_MIME) ? f.getString(MediaFormat.KEY_MIME) : null;
            int channels = type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO && f != null
                    && f.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            String lang = info[i].getLanguage();
            out.add(new MediaTrack(i, lang == null || "und".equals(lang) ? "" : lang, mime, channels, i == selected));
        }
        return out;
    }

    @Override public void selectAudio(int id) {
        if (released || !prepared || id < 0) return;
        try {
            mp.selectTrack(id);
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer audio track " + id + ": " + e);
        }
    }

    @Override public void selectText(int id) {
        if (released || !prepared) return;
        try {
            if (id < 0) {
                int t = mp.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
                if (t >= 0) mp.deselectTrack(t);
                if (listener != null) listener.onCues(null, null, null);
            } else {
                mp.selectTrack(id);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaplayer text track " + id + ": " + e);
        }
    }

    @Override public int audioSessionId() {
        return released ? 0 : mp.getAudioSessionId();
    }

    @Override public String videoFormat() {
        MediaPlayer.TrackInfo[] info = trackInfo();
        for (MediaPlayer.TrackInfo t : info) {
            if (t.getTrackType() != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue;
            MediaFormat f = t.getFormat();
            String mime = f != null && f.containsKey(MediaFormat.KEY_MIME) ? f.getString(MediaFormat.KEY_MIME) : null;
            int transfer = f != null && f.containsKey(MediaFormat.KEY_COLOR_TRANSFER)
                    ? f.getInteger(MediaFormat.KEY_COLOR_TRANSFER) : 0;
            return PlayerEngine.videoLabel(mime, mp.getVideoWidth(), mp.getVideoHeight(), transfer);
        }
        return "";
    }
}
