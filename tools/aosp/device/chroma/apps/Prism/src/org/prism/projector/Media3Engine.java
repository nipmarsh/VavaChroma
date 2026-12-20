package org.prism.projector;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.util.Log;
import android.view.SurfaceHolder;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.extractor.DefaultExtractorsFactory;

import java.util.ArrayList;
import java.util.List;

import org.prism.projector.core.MediaTrack;

/** Media3 ExoPlayer: the main engine. Hardware (MediaCodec) decoders only, no extension renderers. */
final class Media3Engine implements PlayerEngine {
    /** Track ids are group index * GROUP + track index within the group. */
    private static final int GROUP = 1000;

    private final ExoPlayer player;
    private Listener listener;
    private boolean released;
    private boolean prepared;
    private String videoDecoder = "";
    private String audioDecoder = "";
    private String decoderSent;

    Media3Engine(Context c) {
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(c) {
            // As DefaultRenderersFactory's own video renderer (extensions are off), but with SurfaceSwapRenderer.
            @Override protected void buildVideoRenderers(Context ctx, int mode, MediaCodecSelector selector,
                    boolean fallback, Handler handler, VideoRendererEventListener events, long joiningMs,
                    ArrayList<Renderer> out) {
                out.add(new SurfaceSwapRenderer(new MediaCodecVideoRenderer.Builder(ctx)
                        .setCodecAdapterFactory(getCodecAdapterFactory())
                        .setMediaCodecSelector(selector)
                        .setAllowedJoiningTimeMs(joiningMs)
                        .setEnableDecoderFallback(fallback)
                        .setEventHandler(handler)
                        .setEventListener(events)
                        .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)));
            }
        }
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
                .setEnableDecoderFallback(true);
        // Constant-bitrate seeking lets AVI and FLV files without an index seek.
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true);
        player = new ExoPlayer.Builder(c, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(c, extractors))
                .build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY && !prepared) {
                    prepared = true;
                    if (listener != null) listener.onPrepared(duration());
                    sendDecoder();
                } else if (state == Player.STATE_ENDED) {
                    if (listener != null) listener.onCompleted();
                }
            }

            @Override public void onIsPlayingChanged(boolean isPlaying) {
                if (listener != null) listener.onPlaying(isPlaying);
            }

            @Override public void onPlayerError(PlaybackException e) {
                Log.w(TAG, "media3 error " + e.errorCode + " " + e.getErrorCodeName() + ": " + detail(e));
                if (listener != null) listener.onError(e.errorCode, e.getErrorCodeName() + ": " + detail(e));
            }

            @Override public void onVideoSizeChanged(VideoSize s) {
                if (s.width > 0 && s.height > 0 && listener != null) {
                    listener.onVideoSize(s.width, s.height, s.pixelWidthHeightRatio);
                }
            }

            @Override public void onTracksChanged(Tracks tracks) {
                if (listener != null) listener.onTracksChanged();
            }

            @Override public void onCues(CueGroup group) {
                if (listener != null) sendCues(group.cues);
            }
        });
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(EventTime t, String name, long initializedMs,
                    long durationMs) {
                videoDecoder = name;
                if (prepared) sendDecoder();
            }

            @Override public void onAudioDecoderInitialized(EventTime t, String name, long initializedMs,
                    long durationMs) {
                audioDecoder = name;
                if (prepared) sendDecoder();
            }
        });
    }

    /**
     * MStar's hardware decoders (OMX.MS.*) throw IllegalStateException on MediaCodec.setOutputSurface, so moving or
     * removing the surface (leaving the screen) failed with "Detaching surface timed out" (1003) or a decoder error
     * (4003), seen on the projector. Media3's own workaround for such decoders releases the codec and makes it
     * again on the new surface instead.
     */
    private static final class SurfaceSwapRenderer extends MediaCodecVideoRenderer {
        SurfaceSwapRenderer(MediaCodecVideoRenderer.Builder b) {
            super(b);
        }

        @Override protected boolean codecNeedsSetOutputSurfaceWorkaround(String name) {
            return name.startsWith("OMX.MS.") || super.codecNeedsSetOutputSurfaceWorkaround(name);
        }
    }

    private static String detail(PlaybackException e) {
        StringBuilder b = new StringBuilder(String.valueOf(e.getMessage()));
        for (Throwable t = e.getCause(); t != null; t = t.getCause()) b.append(" / ").append(t);
        return b.toString();
    }

    private void sendDecoder() {
        String key = videoDecoder + "|" + audioDecoder;
        if (key.equals(decoderSent)) return;
        decoderSent = key;
        Log.i(TAG, "media decoder video=" + orNone(videoDecoder) + " audio=" + orNone(audioDecoder));
        if (listener != null) listener.onDecoder(videoDecoder, audioDecoder);
    }

    static String orNone(String s) {
        return s == null || s.isEmpty() ? "none" : s;
    }

    private void sendCues(List<Cue> cues) {
        StringBuilder text = new StringBuilder();
        Bitmap image = null;
        RectF box = null;
        for (Cue cue : cues) {
            if (cue.bitmap != null) {
                if (image == null) {
                    image = cue.bitmap;
                    box = imageBox(cue);
                }
            } else if (cue.text != null && cue.text.length() > 0) {
                if (text.length() > 0) text.append('\n');
                text.append(cue.text);
            }
        }
        listener.onCues(text.length() > 0 ? text : null, image, box);
    }

    /** Where a bitmap cue goes, as fractions of the picture. */
    private static RectF imageBox(Cue cue) {
        Bitmap b = cue.bitmap;
        float w = cue.size != Cue.DIMEN_UNSET ? cue.size : 1f;
        float h = cue.bitmapHeight != Cue.DIMEN_UNSET ? cue.bitmapHeight
                : b.getWidth() > 0 ? w * b.getHeight() / b.getWidth() : 0f;
        float x = cue.position != Cue.DIMEN_UNSET ? cue.position : 0.5f;
        float left = cue.positionAnchor == Cue.ANCHOR_TYPE_MIDDLE ? x - w / 2
                : cue.positionAnchor == Cue.ANCHOR_TYPE_END ? x - w : x;
        float top;
        if (cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION) {
            top = cue.lineAnchor == Cue.ANCHOR_TYPE_MIDDLE ? cue.line - h / 2
                    : cue.lineAnchor == Cue.ANCHOR_TYPE_END ? cue.line - h : cue.line;
        } else {
            top = 1f - h;
        }
        return new RectF(left, top, left + w, top + h);
    }

    @Override public void setListener(Listener l) {
        listener = l;
    }

    @Override public void setSurface(SurfaceHolder holder) {
        if (released) return;
        if (holder == null) player.clearVideoSurface();
        else player.setVideoSurfaceHolder(holder);
    }

    @Override public void open(Uri uri, long startMs) {
        if (released) return;
        prepared = false;
        decoderSent = null;
        videoDecoder = "";
        audioDecoder = "";
        player.setMediaItem(MediaItem.fromUri(uri), Math.max(0, startMs));
        player.prepare();
    }

    @Override public void play() {
        if (!released) player.play();
    }

    @Override public void pause() {
        if (!released) player.pause();
    }

    @Override public void release() {
        if (released) return;
        released = true;
        listener = null;
        player.release();
    }

    /**
     * A stream Media3 cannot seek in (raw AC-3/E-AC-3 elementary files: their extractor has no seek map) would restart
     * from 0 on seekTo, so a seek there is ignored and playing goes on.
     */
    @Override public void seek(long ms) {
        if (released) return;
        if (!player.getCurrentTimeline().isEmpty() && !player.isCurrentMediaItemSeekable()) {
            Log.i(TAG, "media3 seek ignored: not seekable");
            return;
        }
        player.seekTo(Math.max(0, ms));
    }

    @Override public long position() {
        return released ? 0 : player.getCurrentPosition();
    }

    @Override public long duration() {
        if (released || player.isCurrentMediaItemLive()) return -1;
        long d = player.getDuration();
        return d == C.TIME_UNSET ? -1 : d;
    }

    @Override public boolean playing() {
        return !released && player.isPlaying();
    }

    @Override public void setVolume(float volume) {
        if (!released) player.setVolume(volume);
    }

    @Override public void setSpeed(float speed) {
        if (!released) player.setPlaybackParameters(new PlaybackParameters(Math.max(0.5f, Math.min(2f, speed))));
    }

    @Override public List<MediaTrack> audioTracks() {
        return tracks(C.TRACK_TYPE_AUDIO);
    }

    @Override public List<MediaTrack> textTracks() {
        return tracks(C.TRACK_TYPE_TEXT);
    }

    private List<MediaTrack> tracks(int type) {
        List<MediaTrack> out = new ArrayList<>();
        if (released) return out;
        List<Tracks.Group> groups = player.getCurrentTracks().getGroups();
        for (int g = 0; g < groups.size(); g++) {
            Tracks.Group group = groups.get(g);
            if (group.getType() != type) continue;
            for (int t = 0; t < group.length; t++) {
                if (!group.isTrackSupported(t, true)) continue;
                Format f = group.getTrackFormat(t);
                out.add(new MediaTrack(g * GROUP + t, f.language == null ? "" : f.language, f.sampleMimeType,
                        type == C.TRACK_TYPE_AUDIO && f.channelCount != Format.NO_VALUE ? f.channelCount : 0,
                        group.isTrackSelected(t)));
            }
        }
        return out;
    }

    @Override public void selectAudio(int id) {
        select(C.TRACK_TYPE_AUDIO, id);
    }

    @Override public void selectText(int id) {
        if (released) return;
        if (id < 0) {
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build());
            return;
        }
        select(C.TRACK_TYPE_TEXT, id);
    }

    private void select(int type, int id) {
        if (released || id < 0) return;
        List<Tracks.Group> groups = player.getCurrentTracks().getGroups();
        int g = id / GROUP, t = id % GROUP;
        if (g >= groups.size() || groups.get(g).getType() != type || t >= groups.get(g).length) return;
        TrackSelectionParameters p = player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new TrackSelectionOverride(groups.get(g).getMediaTrackGroup(), t))
                .setTrackTypeDisabled(type, false)
                .build();
        player.setTrackSelectionParameters(p);
    }

    @Override public int audioSessionId() {
        return released ? 0 : player.getAudioSessionId();
    }

    @Override public String videoFormat() {
        Format f = released ? null : player.getVideoFormat();
        if (f == null) return "";
        int transfer = f.colorInfo != null ? f.colorInfo.colorTransfer : Format.NO_VALUE;
        return PlayerEngine.videoLabel(f.sampleMimeType, f.width, f.height, transfer);
    }

    @Override public float frameRate() {
        Format f = released ? null : player.getVideoFormat();
        return f != null && f.frameRate > 0 ? f.frameRate : 0f;
    }
}
