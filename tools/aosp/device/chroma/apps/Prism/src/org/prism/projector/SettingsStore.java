package org.prism.projector;

import android.content.ContentResolver;
import android.provider.Settings;
import android.util.Log;

import org.prism.projector.core.GeneralStore;

/** Settings.Global / System / Secure through the ContentResolver (WRITE_SECURE_SETTINGS, WRITE_SETTINGS). */
final class SettingsStore implements GeneralStore {
    private final ContentResolver cr;

    SettingsStore(ContentResolver cr) {
        this.cr = cr;
    }

    @Override
    public String get(String table, String key) {
        if (SYSTEM.equals(table)) return Settings.System.getString(cr, key);
        if (SECURE.equals(table)) return Settings.Secure.getString(cr, key);
        return Settings.Global.getString(cr, key);
    }

    @Override
    public boolean put(String table, String key, String value) {
        try {
            if (SYSTEM.equals(table)) return Settings.System.putString(cr, key, value);
            if (SECURE.equals(table)) return Settings.Secure.putString(cr, key, value);
            return Settings.Global.putString(cr, key, value);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general " + table + " " + key + "=" + value + ": " + e);
            return false;
        }
    }
}
