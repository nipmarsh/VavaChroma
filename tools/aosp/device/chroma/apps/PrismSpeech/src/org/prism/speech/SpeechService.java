package org.prism.speech;

import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;

/** Android's speech service, for the on-screen keyboard and every app that asks for speech. Nothing leaves the device. */
public final class SpeechService extends RecognitionService {
    private static final String TAG = "PrismSpeech";
    private static final long DEFAULT_SILENCE_MS = 1500;
    private Dictation mCurrent;

    @Override
    protected void onStartListening(Intent intent, Callback callback) {
        if (mCurrent != null) mCurrent.cancel();
        long silence = intent.getIntExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 0);
        boolean partial = intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        mCurrent = new Dictation(this, language(intent), silence > 0 ? silence : DEFAULT_SILENCE_MS,
                new Answers(callback, partial));
        mCurrent.start();
    }

    @Override
    protected void onStopListening(Callback callback) {
        if (mCurrent != null) mCurrent.stop();
    }

    @Override
    protected void onCancel(Callback callback) {
        if (mCurrent != null) mCurrent.cancel();
        mCurrent = null;
    }

    /** The language the app asks for if we have it, else the user's. */
    private String language(Intent intent) {
        String asked = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        if (asked != null) {
            String l = Locale.forLanguageTag(asked.replace('_', '-')).getLanguage();
            if (Models.dir(this, l) != null) return l;
        }
        return Models.language(this);
    }

    private static final class Answers implements Dictation.Listener {
        private interface Call { void run() throws RemoteException; }

        private final Callback mCallback;
        private final boolean mPartial;

        Answers(Callback c, boolean partial) {
            mCallback = c;
            mPartial = partial;
        }

        private static void send(Call c) {
            try {
                c.run();
            } catch (RemoteException e) {
                Log.w(TAG, "the asking app is gone");
            }
        }

        private static Bundle results(String text) {
            Bundle b = new Bundle();
            b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                    new ArrayList<>(Collections.singletonList(text)));
            return b;
        }

        @Override public void onReady() { send(() -> mCallback.readyForSpeech(new Bundle())); }
        @Override public void onSpeechStart() { send(mCallback::beginningOfSpeech); }
        @Override public void onLevel(float db) { send(() -> mCallback.rmsChanged(db)); }
        @Override public void onSpeechEnd() { send(mCallback::endOfSpeech); }
        @Override public void onText(String text) { send(() -> mCallback.results(results(text))); }

        @Override
        public void onPartial(String text) {
            if (mPartial) send(() -> mCallback.partialResults(results(text)));
        }

        @Override
        public void onFailure(Dictation.Failure f) {
            Log.i(TAG, "no text: " + f);
            int e;
            switch (f) {
                case NO_LANGUAGE: e = SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE; break;
                case MICROPHONE: e = SpeechRecognizer.ERROR_AUDIO; break;
                case SILENCE: e = SpeechRecognizer.ERROR_SPEECH_TIMEOUT; break;
                case NOTHING_UNDERSTOOD: e = SpeechRecognizer.ERROR_NO_MATCH; break;
                default: e = SpeechRecognizer.ERROR_CLIENT;
            }
            send(() -> mCallback.error(e));
        }
    }
}
