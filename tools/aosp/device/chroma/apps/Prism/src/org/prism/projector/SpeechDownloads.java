package org.prism.projector;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;

import org.prism.projector.core.SpeechLanguages;

/**
 * Voice typing's languages: downloads one ({@link OtaHttp}: HTTPS to GitHub only), checks its SHA-256 and hands it to
 * the speech app (PrismSpeech's LanguageProvider), which has no internet access itself. One download at a time; it goes
 * on when the screen closes, and chooses its language when it is done.
 */
final class SpeechDownloads {
    private SpeechDownloads() {}

    enum State { DOWNLOADING, INSTALLING, DONE, FAILED, NO_SPACE }

    /** The screen's view of the download; called on the main thread. */
    interface Listener {
        void changed(String language);
    }

    private static final Uri LANGUAGES = Uri.parse("content://org.prism.speech.languages");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // main thread only
    private static String language;
    private static State state;
    private static int percent;
    private static Listener listener;

    static void listen(Listener l) {
        listener = l;
    }

    static boolean busy() {
        return state == State.DOWNLOADING || state == State.INSTALLING;
    }

    /** What the last download of {@code code} did, null = none since Prism started. */
    static State state(String code) {
        return code.equals(language) ? state : null;
    }

    static int percent() {
        return percent;
    }

    static boolean installed(Context c, String code) {
        return call(c, "installed", code);
    }

    /** The language in use, or {@link SpeechLanguages#OFF}. As the speech app: none chosen = the system language. */
    static String current(Context c) {
        String l = Settings.Global.getString(c.getContentResolver(), SpeechLanguages.KEY);
        if (l == null || l.isEmpty()) l = java.util.Locale.getDefault().getLanguage();
        return SpeechLanguages.of(l) != null && installed(c, l) ? l : SpeechLanguages.OFF;
    }

    static boolean choose(Context c, String code) {
        boolean ok = Settings.Global.putString(c.getContentResolver(), SpeechLanguages.KEY, code);
        Log.i(HardwareGuard.TAG, "voice typing language " + code + " result=" + (ok ? "ok" : "failed"));
        return ok;
    }

    /** False while another download runs. */
    static boolean start(Context c, SpeechLanguages.Language l) {
        if (busy()) return false;
        language = l.code;
        percent = 0;
        state = State.DOWNLOADING;
        Context app = c.getApplicationContext();
        new Thread(() -> {
            State end = State.FAILED;
            try {
                end = run(app, l);
            } catch (Exception e) {
                Log.w(HardwareGuard.TAG, "voice typing " + l.code + " not downloaded: " + e);
            }
            if (end != State.DONE) call(app, "discard", l.code);
            else if (!choose(app, l.code)) end = State.FAILED;
            set(end, 0);
        }, "speech-download").start();
        return true;
    }

    private static State run(Context c, SpeechLanguages.Language l) throws Exception {
        if (Environment.getDataDirectory().getUsableSpace() < l.space) return State.NO_SPACE;
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        HttpURLConnection h = OtaHttp.forDevice().open(l.url(), null, -1, null);
        try {
            if (h.getResponseCode() != 200) throw new IOException("HTTP " + h.getResponseCode());
            try (InputStream in = h.getInputStream();
                 OutputStream out = c.getContentResolver().openOutputStream(Uri.withAppendedPath(LANGUAGES, l.code), "w")) {
                byte[] buf = new byte[65536];
                long done = 0;
                int shown = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    done += n;
                    if (done > l.size) throw new IOException("too long");
                    sha.update(buf, 0, n);
                    out.write(buf, 0, n);
                    int p = (int) (done * 100 / l.size);
                    if (p != shown) set(State.DOWNLOADING, shown = p);
                }
            }
        } finally {
            h.disconnect();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : sha.digest()) hex.append(String.format("%02x", b));
        if (!l.sha256.contentEquals(hex)) throw new IOException("damaged download");
        set(State.INSTALLING, 100);
        return call(c, "install", l.code) ? State.DONE : State.FAILED;
    }

    private static void set(State s, int p) {
        MAIN.post(() -> {
            state = s;
            percent = p;
            if (listener != null) listener.changed(language);
        });
    }

    private static boolean call(Context c, String method, String code) {
        try {
            Bundle b = c.getContentResolver().call(LANGUAGES, method, code, null);
            return b != null && b.getBoolean("ok");
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "voice typing " + method + ": " + e);
            return false;
        }
    }
}
