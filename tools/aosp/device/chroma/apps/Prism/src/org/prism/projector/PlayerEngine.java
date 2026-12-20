package org.prism.projector;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.view.SurfaceHolder;

import java.util.List;

import org.prism.projector.core.MediaTrack;

/**
 * One way to play a file: Media3 (Media3Engine) first, the platform MediaPlayer (PlatformEngine) when Media3 rejects
 * the file. EngineHost switches between them. Every call and every Listener callback happens on the caller's main
 * looper.
 */
interface PlayerEngine {
    /** Log tag of the media apps (the same tag as the rest of Prism). */
    String TAG = "Prism";

    interface Listener {
        /** The file is open; durationMs <= 0 means live or unknown. */
        void onPrepared(long durationMs);
        void onPlaying(boolean playing);
        void onCompleted();
        /** media3Code is a Media3 PlaybackException error code; PlatformEngine maps its errors to 3003, 4001, 2001. */
        void onError(int media3Code, String detail);
        void onVideoSize(int w, int h, float pixelRatio);
        void onTracksChanged();
        /**
         * Subtitles of the file's own (built-in) tracks. text and image may both be null (nothing shown). imageBox
         * is the image's place as fractions (0..1) of the video picture.
         */
        void onCues(CharSequence text, Bitmap image, RectF imageBox);
        /** The decoders in use, logged as "media decoder video=… audio=…". */
        void onDecoder(String videoDecoder, String audioDecoder);
    }

    void setListener(Listener l);
    /** null for audio. */
    void setSurface(SurfaceHolder holder);
    void open(Uri uri, long startMs);
    void play();
    void pause();
    void release();
    void seek(long ms);
    long position();
    long duration();
    boolean playing();
    /** 0.5 .. 2.0 */
    void setSpeed(float speed);
    List<MediaTrack> audioTracks();
    List<MediaTrack> textTracks();
    void selectAudio(int id);
    /** -1 = text off. */
    void selectText(int id);
    int audioSessionId();
    /** For Video info, e.g. "HEVC 3840x2160 HDR10", or "" when unknown. */
    String videoFormat();
    /** 0..1, the player's own volume (music ducking); the stream volume is not touched. */
    default void setVolume(float volume) {}
    /** Frames per second of the video track, or 0 when unknown (external MicroDVD subtitles count in frames). */
    default float frameRate() {
        return 0f;
    }

    /** Colour transfer 6 (SMPTE ST 2084, PQ) and 7 (HLG): the same values in Media3's C and in MediaFormat. */
    int TRANSFER_PQ = 6;
    int TRANSFER_HLG = 7;

    /**
     * "HEVC 3840x2160 HDR10" from a video mime type, its size and its colour transfer (0 or less: unknown). With no
     * mime type (MediaPlayer does not give one) only the size.
     */
    static String videoLabel(String mime, int w, int h, int transfer) {
        if (mime == null) return w > 0 && h > 0 ? w + "x" + h : "";
        String m = mime.toLowerCase(java.util.Locale.ROOT);
        String codec;
        switch (m) {
            case "video/avc": codec = "H.264"; break;
            case "video/hevc": codec = "HEVC"; break;
            case "video/dolby-vision": codec = "Dolby Vision"; break;
            case "video/x-vnd.on2.vp9": codec = "VP9"; break;
            case "video/x-vnd.on2.vp8": codec = "VP8"; break;
            case "video/av01": codec = "AV1"; break;
            case "video/mpeg2": codec = "MPEG-2"; break;
            case "video/mpeg": codec = "MPEG-1"; break;
            case "video/mp4v-es": codec = "MPEG-4"; break;
            case "video/3gpp": codec = "H.263"; break;
            case "video/wvc1": codec = "VC-1"; break;
            case "video/mjpeg": codec = "MJPEG"; break;
            default:
                int slash = m.indexOf('/');
                codec = (slash >= 0 ? m.substring(slash + 1) : m).toUpperCase(java.util.Locale.ROOT);
        }
        StringBuilder b = new StringBuilder(codec);
        if (w > 0 && h > 0) b.append(' ').append(w).append('x').append(h);
        if (!"video/dolby-vision".equals(m)) {
            if (transfer == TRANSFER_PQ) b.append(" HDR10");
            else if (transfer == TRANSFER_HLG) b.append(" HLG");
        }
        return b.toString();
    }
}
