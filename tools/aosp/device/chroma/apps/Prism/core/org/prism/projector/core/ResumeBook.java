package org.prism.projector.core;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Last playback position per video, newest last, capped at {@link #MAX}. Survives reboots via save/load. */
public final class ResumeBook {
    public static final long MIN_MS = 2000;
    public static final int MAX = 200;
    public static final long END_MARGIN_MS = 10000;

    private final LinkedHashMap<String, Long> map = new LinkedHashMap<>();

    public void put(String key, long posMs, long durationMs) {
        if (key == null || posMs < MIN_MS || durationMs <= 0) return;
        map.remove(key);
        if (posMs >= durationMs - END_MARGIN_MS) return;
        map.put(key, posMs);
        Iterator<String> it = map.keySet().iterator();
        while (map.size() > MAX && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    public long get(String key) {
        Long v = map.get(key);
        return v == null ? 0 : v;
    }

    public void remove(String key) {
        map.remove(key);
    }

    public int size() {
        return map.size();
    }

    /**
     * "urlencoded-key|position" entries, oldest first, joined by single spaces (URL-encoded keys hold none). No
     * newlines: Android's prefs XML gave the string back with indentation after a final newline ("\n    "), and that
     * blank line made the old loader drop the whole book.
     */
    public String save() {
        StringBuilder sb = new StringBuilder();
        try {
            for (Map.Entry<String, Long> e : map.entrySet()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('|').append(e.getValue());
            }
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
        return sb.toString();
    }

    /**
     * A null or corrupt string gives an empty book. Entries split on any whitespace, so an older newline-separated
     * book and one with stray indentation load too.
     */
    public static ResumeBook load(String s) {
        ResumeBook b = new ResumeBook();
        if (s == null || s.isEmpty()) return b;
        ArrayList<String> keys = new ArrayList<>();
        ArrayList<Long> vals = new ArrayList<>();
        try {
            for (String line : s.trim().split("\\s+")) {
                if (line.isEmpty()) continue;
                int bar = line.lastIndexOf('|');
                if (bar <= 0) return new ResumeBook();
                keys.add(URLDecoder.decode(line.substring(0, bar), "UTF-8"));
                vals.add(Long.parseLong(line.substring(bar + 1)));
            }
        } catch (Exception e) {
            return new ResumeBook();
        }
        for (int i = 0; i < keys.size(); i++) b.map.put(keys.get(i), vals.get(i));
        while (b.map.size() > MAX) b.map.remove(b.map.keySet().iterator().next());
        return b;
    }
}
