package org.prism.speech;

import android.content.Context;
import android.icu.text.Transliterator;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One dictation: a thread records, the engine thread turns it into text at the same time. Recording starts at once, also
 * while the language is still loading: the sound waits in the queue.
 */
final class Dictation {
    interface Listener {
        void onReady();
        void onSpeechStart();
        void onLevel(float db);
        void onPartial(String text);
        void onSpeechEnd();
        /** Always the last call, except after cancel(). */
        void onText(String text);
        /** Always the last call, except after cancel(). */
        void onFailure(Failure f);
    }

    enum Failure { NO_LANGUAGE, MICROPHONE, SILENCE, NOTHING_UNDERSTOOD, ENGINE }

    private static final String TAG = "PrismSpeech";
    private static final int RATE = 16000;
    private static final int CHUNK = RATE / 10;
    private static final int THREADS = 3;
    /** Loudest sample of a 0.1 s chunk that counts as speech (the remote: silence < 700, speech > 6000). */
    private static final int SPEECH_PEAK = 1500;
    private static final long START_TIMEOUT_MS = 20000;   // time to find the mic key
    private static final long MAX_MS = 60000;
    /** Recorded after the mic key is released: the last sound is still on its way from the remote ("météo" came out as "mais"). */
    private static final long TAIL_MS = 500;
    /** Silence given to the engine after the last word. With 0.5 s, 7 of 10 single words gave no text; with 1.5 s, none. */
    private static final int END_SILENCE = RATE * 3 / 2;
    private static final short[] END = new short[0];

    private static final ExecutorService ENGINE = Executors.newSingleThreadExecutor(r -> new Thread(r, "speech-engine"));
    // Engine thread only.
    private static long sRecognizer;
    private static String sLoaded;      // its folder: a change between languages of one file loads nothing

    private final Context mContext;
    private final String mLanguage;
    private final long mSilenceMs;
    private final Listener mListener;
    private final LinkedBlockingQueue<short[]> mSound = new LinkedBlockingQueue<>();
    private volatile boolean mStop;
    private volatile boolean mCancelled;
    /** Set by the recording thread before END: why there is nothing to decode. */
    private volatile Failure mFailure;

    /** silenceMs: this much silence after speech ends the dictation by itself. */
    Dictation(Context c, String language, long silenceMs, Listener l) {
        mContext = c;
        mLanguage = language;
        mSilenceMs = silenceMs;
        mListener = l;
    }

    static void preload(Context c, String language) {
        ENGINE.execute(() -> ensureLoaded(c, language));
    }

    void start() {
        new Thread(this::record, "speech-record").start();
        ENGINE.execute(this::decode);
    }

    /** The user finished speaking: the text follows. */
    void stop() {
        mStop = true;
    }

    /** No more calls to the listener. */
    void cancel() {
        mCancelled = true;
        mStop = true;
    }

    private static boolean ensureLoaded(Context c, String language) {
        File dir = Models.dir(c, language);
        if (dir == null) return false;
        if (sRecognizer != 0 && dir.getName().equals(sLoaded)) return true;
        if (sRecognizer != 0) SpeechEngine.unload(sRecognizer);
        sLoaded = null;
        long t = SystemClock.elapsedRealtime();
        sRecognizer = SpeechEngine.load(dir.getPath(), THREADS);
        if (sRecognizer == 0) {
            Log.e(TAG, "cannot load " + dir);
            return false;
        }
        sLoaded = dir.getName();
        Log.i(TAG, "language " + language + " loaded in " + (SystemClock.elapsedRealtime() - t) + " ms");
        return true;
    }

    private void record() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord r = null;
        try {
            r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, 2 * 2 * RATE);
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                mFailure = Failure.MICROPHONE;
                return;
            }
            if (!mCancelled) mListener.onReady();
            listen(r);
        } catch (RuntimeException e) {
            Log.e(TAG, "recording failed", e);
            mFailure = Failure.MICROPHONE;
        } finally {
            if (r != null) r.release();
            mSound.add(END);
        }
    }

    private void listen(AudioRecord r) {
        long start = SystemClock.elapsedRealtime(), lastSpeech = 0, stopped = 0;
        int loudest = 0;
        while (!mCancelled) {
            if (mStop) {
                long now = SystemClock.elapsedRealtime();
                if (stopped == 0) stopped = now;
                if (now - stopped >= TAIL_MS) break;
            }
            short[] b = new short[CHUNK];
            int n = r.read(b, 0, CHUNK);
            if (n < 0) {
                Log.e(TAG, "read error " + n);
                mFailure = Failure.MICROPHONE;
                return;
            }
            if (n < CHUNK) b = java.util.Arrays.copyOf(b, n);
            if (n == 0) continue;   // an empty chunk would be END
            mSound.add(b);
            int peak = 0;
            for (short v : b) peak = Math.max(peak, Math.abs(v));
            loudest = Math.max(loudest, peak);
            long now = SystemClock.elapsedRealtime();
            if (peak > SPEECH_PEAK) {
                if (lastSpeech == 0 && !mCancelled) mListener.onSpeechStart();
                lastSpeech = now;
            }
            if (!mCancelled) mListener.onLevel(peak < 33 ? 0 : (float) (20 * Math.log10(peak / 33.0)) / 6);
            if (lastSpeech != 0 && now - lastSpeech > mSilenceMs || now - start > MAX_MS) break;
            if (lastSpeech == 0 && now - start > Math.max(START_TIMEOUT_MS, mSilenceMs)) break;
        }
        Log.i(TAG, "listened " + (SystemClock.elapsedRealtime() - start) + " ms, key released at "
                + (stopped == 0 ? "-" : String.valueOf(stopped - start)) + ", loudest " + loudest);
        if (lastSpeech == 0) mFailure = Failure.SILENCE;
        if (!mCancelled) mListener.onSpeechEnd();
    }

    private void decode() {
        long stream = 0;
        try {
            boolean loaded = ensureLoaded(mContext, mLanguage);
            if (loaded) stream = SpeechEngine.open(sRecognizer);
            String shown = "";
            for (short[] b; (b = mSound.take()) != END; ) {
                if (stream == 0 || mCancelled) continue;
                SpeechEngine.feed(sRecognizer, stream, b, b.length, false);
                String t = text(stream);
                if (!t.isEmpty() && !t.equals(shown) && !mCancelled) mListener.onPartial(shown = t);
            }
            if (mCancelled) return;
            if (mFailure != null) {
                mListener.onFailure(mFailure);
            } else if (stream == 0) {
                mListener.onFailure(loaded ? Failure.ENGINE : Failure.NO_LANGUAGE);
            } else {
                SpeechEngine.feed(sRecognizer, stream, new short[END_SILENCE], END_SILENCE, true);
                String t = text(stream);
                if (mCancelled) return;
                if (t.isEmpty()) mListener.onFailure(Failure.NOTHING_UNDERSTOOD);
                else mListener.onText(t);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (stream != 0) SpeechEngine.close(stream);
        }
    }

    private String text(long stream) {
        byte[] j = SpeechEngine.json(sRecognizer, stream);
        if (j == null) return "";
        try {
            // a search field wants no closing comma or full stop; a question mark may stay
            String t = new JSONObject(new String(j, StandardCharsets.UTF_8)).optString("text").trim()
                    .replaceAll("[\\s,.;:\\u3001\\u3002\\u060c]+$", "");
            if (mLanguage.equals("ar")) return t.replaceAll("[\\u064b-\\u0652]", "");      // vowel marks: nobody types them
            return mLanguage.equals("zh-TW") ? Transliterator.getInstance("Hans-Hant").transliterate(t) : t;
        } catch (JSONException e) {
            Log.e(TAG, "bad engine answer", e);
            return "";
        }
    }
}
