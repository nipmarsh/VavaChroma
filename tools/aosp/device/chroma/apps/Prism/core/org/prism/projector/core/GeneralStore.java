package org.prism.projector.core;

/**
 * Where VAVA's General menu keeps its values: Android's Settings.Global, Settings.System and Settings.Secure tables, read and written
 * as strings (Settings stores every value as a string; {@code null} = the key is not set). The app gives the real
 * tables, the tests a map.
 */
public interface GeneralStore {
    String GLOBAL = "global";
    String SYSTEM = "system";
    String SECURE = "secure";

    /** The stored string, or null when the key is not set. */
    String get(String table, String key);

    /** Stores {@code value} ({@code null} puts the key back to "not set"); false when the write failed. */
    boolean put(String table, String key, String value);

    /** Settings.Global.getInt(key, def) / Settings.System.getInt: not set or not a number = {@code def}. */
    static int intOf(String value, int def) {
        if (value == null) return def;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
