package org.prism.projector.core;

/** Media3 plays first; the platform MediaPlayer takes over when Media3 cannot handle the file. */
public final class EngineChoice {
    public enum Engine { MEDIA3, PLATFORM }

    /** Media3 PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED. */
    public static final int ERROR_CODE_PARSING_CONTAINER_MALFORMED = 3001;
    /** Media3 PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED. */
    public static final int ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED = 3003;
    /** Media3 PlaybackException.ERROR_CODE_DECODER_INIT_FAILED. */
    public static final int ERROR_CODE_DECODER_INIT_FAILED = 4001;
    /** Media3 PlaybackException.ERROR_CODE_DECODING_FAILED. */
    public static final int ERROR_CODE_DECODING_FAILED = 4003;
    /** Media3 PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES. */
    public static final int ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES = 4004;
    /** Media3 PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED. */
    public static final int ERROR_CODE_DECODING_FORMAT_UNSUPPORTED = 4005;

    private EngineChoice() {}

    public static Engine first() {
        return Engine.MEDIA3;
    }

    /** The engine to try next, or null when there is none (show the play error). */
    public static Engine fallback(Engine failed, int media3ErrorCode) {
        if (failed != Engine.MEDIA3) return null;
        switch (media3ErrorCode) {
            case ERROR_CODE_PARSING_CONTAINER_MALFORMED:
            case ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case ERROR_CODE_DECODER_INIT_FAILED:
            case ERROR_CODE_DECODING_FAILED:
            case ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
            case ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                return Engine.PLATFORM;
            default:
                return null;
        }
    }
}
