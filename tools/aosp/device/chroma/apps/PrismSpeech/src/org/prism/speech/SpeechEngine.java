package org.prism.speech;

/** The native speech engine (jni/speech.c). Handles are native pointers, 0 = failed. One thread at a time. */
final class SpeechEngine {
    static {
        System.loadLibrary("onnxruntime");
        System.loadLibrary("sherpa-onnx-c-api");
        System.loadLibrary("prismspeech");
    }

    static native long load(String dir, int threads);
    static native void unload(long recognizer);
    static native long open(long recognizer);
    static native void close(long recognizer, long stream);
    static native void feed(long recognizer, long stream, short[] pcm, int n, boolean last);
    static native byte[] json(long recognizer, long stream);

    private SpeechEngine() {}
}
