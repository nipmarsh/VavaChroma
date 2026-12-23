// The speech engine for SpeechEngine.java: a sherpa-onnx recognizer, greedy search, text as JSON. Streaming, or for a
// Moonshine model (ja) whole phrases: the sound is collected, the text comes after the last of it.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <malloc.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "sherpa_config.h"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "PrismSpeech", __VA_ARGS__)
#define RATE 16000
#define PHRASE_TAIL (RATE / 2)   // silence a phrase model gets after the last word: more makes it repeat words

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

static const void *(*createPhrases)(const SherpaOnnxOfflineRecognizerConfig *);
static void (*destroyPhrases)(const void *);
static const void *(*createPhrase)(const void *);
static void (*destroyPhrase)(const void *);
static void (*acceptPhrase)(const void *, int32_t, const float *, int32_t);
static void (*decodePhrase)(const void *, const void *);
static const char *(*phraseJson)(const void *);
static void (*freePhraseJson)(const char *);

typedef struct { const void *r; int phrases; } Engine;
typedef struct { const void *s; float *sound; int n, room, done; } Stream;

static int bind(void) {
    void *h = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW);
    if (!h) { LOGE("%s", dlerror()); return 0; }
#define SYM(f, n) if (!(*(void **) &f = dlsym(h, "SherpaOnnx" n))) { LOGE("no " n); return 0; }
    SYM(createRecognizer, "CreateOnlineRecognizer") SYM(destroyRecognizer, "DestroyOnlineRecognizer")
    SYM(createStream, "CreateOnlineStream") SYM(destroyStream, "DestroyOnlineStream")
    SYM(acceptWaveform, "OnlineStreamAcceptWaveform") SYM(inputFinished, "OnlineStreamInputFinished")
    SYM(isReady, "IsOnlineStreamReady") SYM(decode, "DecodeOnlineStream")
    SYM(resultJson, "GetOnlineStreamResultAsJson") SYM(freeJson, "DestroyOnlineStreamResultJson")
    SYM(createPhrases, "CreateOfflineRecognizer") SYM(destroyPhrases, "DestroyOfflineRecognizer")
    SYM(createPhrase, "CreateOfflineStream") SYM(destroyPhrase, "DestroyOfflineStream")
    SYM(acceptPhrase, "AcceptWaveformOffline") SYM(decodePhrase, "DecodeOfflineStream")
    SYM(phraseJson, "GetOfflineStreamResultAsJson") SYM(freePhraseJson, "DestroyOfflineStreamResultJson")
    return 1;
}

static const void *loadPhrases(const char *dir, int threads) {
    char p[3][512];
    static const char *NAMES[] = {"encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"};
    for (int i = 0; i < 3; i++) snprintf(p[i], sizeof p[i], "%s/%s", dir, NAMES[i]);
    if (access(p[0], R_OK)) return NULL;
    SherpaOnnxOfflineRecognizerConfig k;
    memset(&k, 0, sizeof k);
    k.feat_config.sample_rate = RATE;
    k.feat_config.feature_dim = 80;
    k.model_config.moonshine.encoder = p[0];
    k.model_config.moonshine.merged_decoder = p[1];
    k.model_config.tokens = p[2];
    k.model_config.num_threads = threads;
    k.model_config.provider = "cpu";
    k.decoding_method = "greedy_search";
    return createPhrases(&k);
}

JNIEXPORT jlong JNICALL Java_org_prism_speech_SpeechEngine_load(JNIEnv *env, jclass c, jstring dir, jint threads) {
    if (!createRecognizer && !bind()) return 0;
    static const char *NAMES[] = {"encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"};
    char p[4][512];
    const char *d = (*env)->GetStringUTFChars(env, dir, NULL);
    for (int i = 0; i < 4; i++) snprintf(p[i], sizeof p[i], "%s/%s", d, NAMES[i]);
    Engine *e = calloc(1, sizeof *e);
    if (e && (e->r = loadPhrases(d, threads))) e->phrases = 1;
    (*env)->ReleaseStringUTFChars(env, dir, d);
    if (!e || e->phrases) return (jlong) (intptr_t) e;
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
    e->r = createRecognizer(&k);
    if (!e->r) {
        free(e);
        e = NULL;
    }
    return (jlong) (intptr_t) e;
}

JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_unload(JNIEnv *env, jclass c, jlong r) {
    Engine *e = (void *) (intptr_t) r;
    (e->phrases ? destroyPhrases : destroyRecognizer)(e->r);
    free(e);
    mallopt(M_PURGE, 0);        // to the system now, not when the allocator feels like it
}

JNIEXPORT jlong JNICALL Java_org_prism_speech_SpeechEngine_open(JNIEnv *env, jclass c, jlong r) {
    Engine *e = (void *) (intptr_t) r;
    Stream *s = calloc(1, sizeof *s);
    if (s && !(s->s = (e->phrases ? createPhrase : createStream)(e->r))) {
        free(s);
        s = NULL;
    }
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_close(JNIEnv *env, jclass c, jlong rr, jlong ss) {
    Engine *e = (void *) (intptr_t) rr;
    Stream *s = (void *) (intptr_t) ss;
    (e->phrases ? destroyPhrase : destroyStream)(s->s);
    free(s->sound);
    free(s);
}

/* Adds to the phrase; the last call (its samples are the closing silence) decodes it. */
static void phrase(const Engine *e, Stream *s, const float *x, int n, int last) {
    if (last && n > PHRASE_TAIL) n = PHRASE_TAIL;
    if (s->n + n > s->room) {
        int room = (s->n + n) * 2;
        float *b = realloc(s->sound, room * sizeof *b);
        if (!b) return;
        s->sound = b;
        s->room = room;
    }
    if (n > 0) memcpy(s->sound + s->n, x, n * sizeof *x);
    s->n += n;
    if (!last || s->n == 0) return;
    acceptPhrase(s->s, RATE, s->sound, s->n);
    decodePhrase(e->r, s->s);
    s->done = 1;
}

/* Feeds n samples (last: no more will come) and decodes all it can. */
JNIEXPORT void JNICALL Java_org_prism_speech_SpeechEngine_feed(JNIEnv *env, jclass c, jlong rr, jlong ss,
        jshortArray pcm, jint n, jboolean last) {
    const Engine *e = (void *) (intptr_t) rr;
    Stream *st = (void *) (intptr_t) ss;
    const void *r = e->r, *s = st->s;
    if (n > 0) {
        jshort *in = malloc(n * sizeof *in);
        float *x = malloc(n * sizeof *x);
        if (in && x) {
            (*env)->GetShortArrayRegion(env, pcm, 0, n, in);
            if (!(*env)->ExceptionCheck(env)) {
                for (int i = 0; i < n; i++) x[i] = in[i] / 32768.f;
                if (e->phrases) phrase(e, st, x, n, last);
                else acceptWaveform(s, RATE, x, n);
            }
        }
        free(in);
        free(x);
    }
    if (e->phrases) return;
    if (last) inputFinished(s);
    while (isReady(r, s)) decode(r, s);
}

/* UTF-8 bytes: NewStringUTF wants modified UTF-8. */
JNIEXPORT jbyteArray JNICALL Java_org_prism_speech_SpeechEngine_json(JNIEnv *env, jclass c, jlong rr, jlong ss) {
    const Engine *e = (void *) (intptr_t) rr;
    const Stream *s = (void *) (intptr_t) ss;
    if (e->phrases && !s->done) return NULL;
    const char *t = e->phrases ? phraseJson(s->s) : resultJson(e->r, s->s);
    if (!t) return NULL;
    jsize n = (jsize) strlen(t);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *) t);
    (e->phrases ? freePhraseJson : freeJson)(t);
    return a;
}
