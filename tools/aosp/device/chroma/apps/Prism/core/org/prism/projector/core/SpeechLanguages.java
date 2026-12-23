package org.prism.projector.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The voice typing languages: their files on the sherpa-onnx project's GitHub release, with size and SHA-256 as
 * published there. A file that differs is refused. The models are Kroko-ASR by Banafo; they are never in the image nor
 * in our releases, each owner downloads them from their official place.
 */
public final class SpeechLanguages {
    private SpeechLanguages() {}

    /** Settings.Global: a code of {@link #ALL} or {@link #OFF}; not set = off, as no language is there yet. */
    public static final String KEY = "prism_dictation_language";
    public static final String OFF = "off";

    private static final String BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";

    public static final class Language {
        public final String code, sha256;
        /** The archive's bytes. */
        public final long size;
        /** Bytes free needed to install it: the archive, what is in it, and 200 MB left for the system. */
        public final long space;

        Language(String code, long size, long unpacked, String sha256) {
            this.code = code;
            this.size = size;
            this.space = size + unpacked + 200_000_000L;
            this.sha256 = sha256;
        }

        public String url() {
            return BASE + "sherpa-onnx-streaming-zipformer-" + code + "-kroko-2025-08-06.tar.bz2";
        }

        public int megabytes() {
            return (int) ((size + 500_000) / 1_000_000);
        }
    }

    public static final List<Language> ALL = Collections.unmodifiableList(Arrays.asList(
            new Language("en", 57267600, 71053214, "c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834"),
            new Language("de", 57565698, 71051469, "9e27b783c20e67b0d0f13a258c1861fce199917c969d9176a438bee38df64962"),
            new Language("fr", 57220361, 71053000, "e6ffd3dc43725cd6c8137b05c739f15607d0df946b9b90eb141e10059efca024"),
            new Language("es", 124394665, 155838792, "31b2230a95d23290b308b393da930015a4b2105cb3abb9367aed35f7fcf29cf1")));

    public static Language of(String code) {
        for (Language l : ALL) if (l.code.equals(code)) return l;
        return null;
    }
}
