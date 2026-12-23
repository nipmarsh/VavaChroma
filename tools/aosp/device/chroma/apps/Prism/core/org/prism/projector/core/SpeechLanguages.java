package org.prism.projector.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The voice typing languages: their files on the sherpa-onnx project's GitHub release, with size and SHA-256 as
 * published there. A file that differs is refused. The models: en, de, fr, es Kroko-ASR by Banafo; ja Moonshine; ru Vosk
 * by Alpha Cephei; zh k2-fsa. They are never in the image nor in our releases, each owner downloads them from their
 * official place. Tested and left out 2026-12-23: ar (wrong words), it (single words in another alphabet), pt.
 */
public final class SpeechLanguages {
    private SpeechLanguages() {}

    /** Settings.Global: a code of {@link #ALL} or {@link #OFF}; not set = off, as no language is there yet. */
    public static final String KEY = "prism_dictation_language";
    public static final String OFF = "off";

    private static final String BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";
    private static final String KROKO = "sherpa-onnx-streaming-zipformer-";

    public static final class Language {
        public final String code, file, sha256;
        /** The archive's bytes. */
        public final long size;
        /** Bytes free needed to install it: the archive, what is in it, and 200 MB left for the system. */
        public final long space;

        /** unpacked: the bytes of its files, or a little more. */
        Language(String code, String file, long size, long unpacked, String sha256) {
            this.code = code;
            this.file = file;
            this.size = size;
            this.space = size + unpacked + 200_000_000L;
            this.sha256 = sha256;
        }

        public String url() {
            return BASE + file + ".tar.bz2";
        }

        public int megabytes() {
            return (int) ((size + 500_000) / 1_000_000);
        }
    }

    public static final List<Language> ALL = Collections.unmodifiableList(Arrays.asList(
            new Language("en", KROKO + "en-kroko-2025-08-06", 57267600, 71053214,
                    "c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834"),
            new Language("de", KROKO + "de-kroko-2025-08-06", 57565698, 71051469,
                    "9e27b783c20e67b0d0f13a258c1861fce199917c969d9176a438bee38df64962"),
            new Language("fr", KROKO + "fr-kroko-2025-08-06", 57220361, 71053000,
                    "e6ffd3dc43725cd6c8137b05c739f15607d0df946b9b90eb141e10059efca024"),
            new Language("es", KROKO + "es-kroko-2025-08-06", 124394665, 155838792,
                    "31b2230a95d23290b308b393da930015a4b2105cb3abb9367aed35f7fcf29cf1"),
            // whole phrases: the text comes when the speech ends
            new Language("ja", "sherpa-onnx-moonshine-base-ja-quantized-2026-02-27", 104162109, 141300590,
                    "c66eb87d229a52d43bbe3b7c52a1d23f6208c0fd7c2e81802ecbda83b192798a"),
            new Language("ru", "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16", 24110855, 29000000,
                    "6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8"),
            new Language("zh", "sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30", 132634597, 168000000,
                    "5a2832047ea1f97dd0dc595b816c230c4bafad65cfc0341fa57517cadc50afd0")));

    public static Language of(String code) {
        for (Language l : ALL) if (l.code.equals(code)) return l;
        return null;
    }
}
