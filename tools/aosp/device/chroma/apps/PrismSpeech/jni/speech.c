// The speech engine for SpeechEngine.java: a streaming sherpa-onnx recognizer, greedy search, text as JSON.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "sherpa_config.h"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "PrismSpeech", __VA_ARGS__)
#define RATE 16000

static const void *(*createRecognizer)(const SherpaOnnxOnlineRecognizerConfig *);
static void (*destroyRecognizer)(const void *);
static const void *(*createStream)(const void *);
static void (*destroyStream)(const void *);
static void (*acceptWaveform)(const void *, int32_t, const float *, int32_t);
static void (*inputFinished)(const void *);
static int32_t (*isReady)(const void *, const void *);
static void (*decode)(const void *, const void *);
static const char *(*resultJson)(const void *, const void *);
static void (*freeJson)(const char *);

static int bind(void) {
    void *h = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW);
    if (!h) { LOGE("%s", dlerror()); return 0; }
#define SYM(f, n) if (!(*(void **) &f = dlsym(h, "SherpaOnnx" n))) { LOGE("no " n); return 0; }
    SYM(createRecognizer, "CreateOnlineRecognizer") SYM(destroyRecognizer, "DestroyOnlineRecognizer")
    SYM(createStream, "CreateOnlineStream") SYM(destroyStream, "DestroyOnlineStream")
    SYM(acceptWaveform, "OnlineStreamAcceptWaveform") SYM(inputFinished, "OnlineStreamInputFinished")
    SYM(isReady, "IsOnlineStreamReady") SYM(decode, "DecodeOnlineStream")
    SYM(resultJson, "GetOnlineStreamResultAsJson") SYM(freeJson, "DestroyOnlineStreamResultJson")
    return 1;
}

JNIEXPORT jlong JNICALL Java_org_prism_speech_SpeechEngine_load(JNIEnv *env, jclass c, jstring dir, jint threads) {
    if (!createRecognizer && !bind()) return 0;
    static const char *NAMES[] = {"encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"};
    char p[4][512];
    const char *d = (*env)->GetStringUTFChars(env, dir, NULL);
    for (int i = 0; i < 4; i++) snprintf(p[i], sizeof p[i], "%s/%s", d, NAMES[i]);
    (*env)->ReleaseStringUTFChars(env, dir, d);
    SherpaOnnxOnlineRecognizerConfig k;
    memset(&k, 0, sizeof k);
    k.feat_config.sample_rate = RATE;
    k.feat_config.feature_dim = 80;
    k.model_config.transducer.encoder = p[0];
    k.model_config.transducer.decoder = p[1];
    k.model_config.transducer.joiner = p[2];
    k.model_config.tokens = p[3];
    k.model_config.num_threads = threads;
    k.model_config.provider = "cpu";
    k.model_config.model_type = "zipformer2";  // without it the engine loads the whole model once more to find out
    k.decoding_method = "greedy_search";
    return (jlong) (intptr_t) createRecognizer(&k);
}

JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_unload(JNIEnv *env, jclass c, jlong r) {
    destroyRecognizer((void *) (intptr_t) r);
}

JNIEXPORT jlong JNICALL Java_org_prism_speech_SpeechEngine_open(JNIEnv *env, jclass c, jlong r) {
    return (jlong) (intptr_t) createStream((void *) (intptr_t) r);
}

JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_close(JNIEnv *env, jclass c, jlong s) {
    destroyStream((void *) (intptr_t) s);
}

/* Feeds n samples (last: no more will come) and decodes all it can. */
JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_feed(JNIEnv *env, jclass c, jlong rr, jlong ss,
        jshortArray pcm, jint n, jboolean last) {
    const void *r = (void *) (intptr_t) rr, *s = (void *) (intptr_t) ss;
    if (n > 0) {
        jshort *in = malloc(n * sizeof *in);
        float *x = malloc(n * sizeof *x);
        if (in && x) {
            (*env)->GetShortArrayRegion(env, pcm, 0, n, in);
            if (!(*env)->ExceptionCheck(env)) {
                for (int i = 0; i < n; i++) x[i] = in[i] / 32768.f;
                acceptWaveform(s, RATE, x, n);
            }
        }
        free(in);
        free(x);
    }
    if (last) inputFinished(s);
    while (isReady(r, s)) decode(r, s);
}

/* UTF-8 bytes: NewStringUTF wants modified UTF-8. */
JNIEXPORT jbyteArray JNICALL Java_org_prism_speech_SpeechEngine_json(JNIEnv *env, jclass c, jlong r, jlong s) {
    const char *t = resultJson((void *) (intptr_t) r, (void *) (intptr_t) s);
    if (!t) return NULL;
    jsize n = (jsize) strlen(t);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *) t);
    freeJson(t);
    return a;
}
