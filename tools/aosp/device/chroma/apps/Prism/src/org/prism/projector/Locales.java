package org.prism.projector;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import com.android.internal.app.LocalePicker;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The system's language list and the locale switch, as VAVA's language screen does them (shared by General and the setup). */
final class Locales {
    private Locales() {
    }

    /** VAVA: LocalePicker.getAllAssetLocales(context, developer options on); empty when the call fails. */
    static List<LocalePicker.LocaleInfo> assetLocales(Context c) {
        try {
            boolean dev = Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
            return LocalePicker.getAllAssetLocales(c, dev);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general LocalePicker: " + e);
            return new ArrayList<>();
        }
    }

    /** The language tags of {@link #assetLocales}. */
    static List<String> assetTags(Context c) {
        List<String> tags = new ArrayList<>();
        for (LocalePicker.LocaleInfo li : assetLocales(c)) {
            if (li.getLocale() != null) tags.add(li.getLocale().toLanguageTag());
        }
        return tags;
    }

    /** The LocalePicker label of the tag, or null when the system has none. */
    static CharSequence label(List<LocalePicker.LocaleInfo> infos, String tag) {
        for (LocalePicker.LocaleInfo li : infos) {
            if (li.getLocale() != null && tag.equals(li.getLocale().toLanguageTag())) return li.getLabel();
        }
        return null;
    }

    /** The same call VAVA uses: LocalePicker.updateLocale (the activities are recreated). */
    static void apply(String tag) {
        apply(tag, "general");
    }

    /** {@link #apply(String)}, logging as {@code who} ("general" or "setup"): {@code who locale=...}. */
    static void apply(String tag, String who) {
        try {
            LocalePicker.updateLocale(Locale.forLanguageTag(tag));
            Log.i(HardwareGuard.TAG, who + " locale=" + tag + " result=ok");
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, who + " locale=" + tag + " result=failed: " + e);
        }
    }
}
