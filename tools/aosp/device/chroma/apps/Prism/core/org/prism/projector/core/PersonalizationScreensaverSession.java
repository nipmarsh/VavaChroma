package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * VAVA's Screensaver picker (Personalization, ScreenSaverFragment): a row of pictures, the first is the built-in
 * default, then every file of /sdcard/ScreenSaver in the order the directory lists them (VAVA does not sort).
 * The choice is Settings.Global {@code gf_screen_saver}: the file name without its last extension, or
 * {@value #DEFAULT_VALUE} for the default picture. The check mark starts on the file whose name matches the stored
 * value (the last match wins, as in VAVA's loop), else on the default picture. Nothing is written on open or Back.
 * OK on a picture writes its value (every time, as VAVA does). {@link #undo} puts back the value read on open.
 */
public final class PersonalizationScreensaverSession {
    public static final String KEY = "gf_screen_saver";
    public static final String DEFAULT_VALUE = "null,null,null";

    public interface Store {
        /** The stored string, or null when the key does not exist. */
        String read();

        /** Stores {@code value} (null removes it); true when it was stored. */
        boolean write(String value);

        /** File names (not paths) of the screensaver folder in listing order; empty when it cannot be listed. */
        List<String> fileNames();
    }

    private final Store store;
    private final List<String> files = new ArrayList<>();
    private boolean opened;
    private String openRaw;
    private int checked;

    public PersonalizationScreensaverSession(Store store) {
        this.store = store;
    }

    /** Lists the pictures and reads the stored value; writes nothing. */
    public void open() {
        files.clear();
        List<String> names = store.fileNames();
        if (names != null) files.addAll(names);
        openRaw = store.read();
        checked = matchOf(openRaw);
        opened = true;
    }

    /** Reads the stored value again for the check mark; the pictures and undo's baseline stay as read on open. */
    public int refresh() {
        checked = matchOf(store.read());
        return checked;
    }

    private int matchOf(String raw) {
        String cur = raw == null ? "" : raw;
        int found = 0;
        for (int i = 0; i < files.size(); i++) {
            if (baseName(files.get(i)).equals(cur)) found = i + 1;
        }
        return found;
    }

    /** The file name without its last extension (the whole name when it has none; VAVA would crash there). */
    public static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** Number of pictures including the default one at position 0. */
    public int count() {
        return files.size() + 1;
    }

    /** The file name at {@code position} (1..count-1), or null for position 0 (the default picture). */
    public String fileAt(int position) {
        return position >= 1 && position <= files.size() ? files.get(position - 1) : null;
    }

    public List<String> files() {
        return Collections.unmodifiableList(files);
    }

    /** The picture that carries the check mark. */
    public int checked() {
        return checked;
    }

    public boolean isOpen() {
        return opened;
    }

    public String openRaw() {
        return openRaw;
    }

    public int clamp(int position) {
        return Math.max(0, Math.min(count() - 1, position));
    }

    /** The value that choosing {@code position} writes. */
    public String valueOf(int position) {
        int p = clamp(position);
        return p == 0 ? DEFAULT_VALUE : baseName(files.get(p - 1));
    }

    /** OK on a picture: writes its value; the check follows only when the write was stored. */
    public boolean choose(int position) {
        if (!opened) return false;
        int p = clamp(position);
        boolean ok = store.write(valueOf(p));
        if (ok) checked = p;
        return ok;
    }

    /** Back to the value read on open; writes only when the stored value differs (or {@code force}). */
    public boolean undo(boolean force) {
        if (!opened) return true;
        String now = store.read();
        boolean same = now == null ? openRaw == null : now.equals(openRaw);
        if (same && !force) {
            checked = matchOf(now);
            return true;
        }
        boolean ok = store.write(openRaw);
        if (ok) checked = matchOf(openRaw);
        return ok;
    }
}
