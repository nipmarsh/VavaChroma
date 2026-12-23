package org.prism.speech;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import java.io.File;
import java.util.Locale;

/** The language files: files/LANG/{encoder,decoder,joiner}.onnx and tokens.txt, LANG = fr, en, ... */
final class Models {
    /** The dictation language chosen by the user (Settings.Global); none = the system language. */
    static final String LANGUAGE = "prism_dictation_language";
    private static final String[] FILES = {"encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"};

    static String language(Context c) {
        String l = Settings.Global.getString(c.getContentResolver(), LANGUAGE);
        return l == null || l.isEmpty() ? Locale.getDefault().getLanguage() : l;
    }

    /** The folder of a language, null if it is not (fully) there. */
    static File dir(Context c, String language) {
        if (!language.matches("[a-z]{2,3}")) return null;
        File d = new File(c.getFilesDir(), language);
        for (String f : FILES) if (!new File(d, f).isFile()) return null;
        return d;
    }

    /** The speech service exists for Android only while it can work: without it the mic key stays with Alexa. */
    static boolean sync(Context c) {
        boolean ready = dir(c, language(c)) != null;
        c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, SpeechService.class),
                ready ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                      : PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        return ready;
    }

    private Models() {}
}
