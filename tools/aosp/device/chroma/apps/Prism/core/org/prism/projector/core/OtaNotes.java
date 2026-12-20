package org.prism.projector.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * "What's new": the release notes in the projector's language, English when the release has none in it.
 * <p>A release has its notes in up to 10 languages, keyed like Prism's {@code res/values-*} folders: {@code en}
 * (always there), {@code ar}, {@code de}, {@code es}, {@code fr}, {@code it}, {@code ja}, {@code pt}, {@code zh-CN},
 * {@code zh-TW}. The signed manifest names the English file ({@code notes_url}, e.g. {@code .../notes.txt}); the
 * others are its siblings in the same release, {@code notes-<key>.txt} ({@link #urls}). {@link #pick} does the same
 * choice on a key -> text map.
 * <p>Notes are plain UTF-8 text, at most {@link #MAX} bytes are shown ({@link #text}).
 */
public final class OtaNotes {
    private OtaNotes() {
    }

    public static final String ENGLISH = "en";
    /** The notes languages, as Prism's res/values-* folders. */
    public static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList(
            ENGLISH, "ar", "de", "es", "fr", "it", "ja", "pt", "zh-CN", "zh-TW"));
    /** Largest notes text shown (the fetch reads at most {@link OtaCheck#BODY_MAX} + 1 bytes). */
    public static final int MAX = OtaCheck.BODY_MAX;

    /** The notes key for a locale: its language when Prism has it, Chinese by script or region, else English. */
    public static String key(Locale l) {
        if (l == null) return ENGLISH;
        String lang = l.getLanguage();
        if ("zh".equals(lang)) {
            String script = l.getScript(), c = l.getCountry();
            if ("Hant".equals(script)) return "zh-TW";
            if ("Hans".equals(script)) return "zh-CN";
            return "TW".equals(c) || "HK".equals(c) || "MO".equals(c) ? "zh-TW" : "zh-CN";
        }
        return KEYS.contains(lang) ? lang : ENGLISH;
    }

    /**
     * Where to fetch, in order: the notes in {@code key}'s language ({@code notes.txt} -> {@code notes-<key>.txt},
     * same folder), then the English {@code notesUrl}. English, an unknown key or a name not ending in {@code .txt}:
     * the English file only. Null or empty {@code notesUrl}: nothing.
     */
    public static List<String> urls(String notesUrl, String key) {
        List<String> r = new ArrayList<>();
        if (notesUrl == null || notesUrl.isEmpty()) return r;
        if (key != null && !ENGLISH.equals(key) && KEYS.contains(key) && notesUrl.endsWith(".txt")
                && notesUrl.lastIndexOf('/') < notesUrl.length() - ".txt".length() - 1) {
            r.add(notesUrl.substring(0, notesUrl.length() - ".txt".length()) + "-" + key + ".txt");
        }
        r.add(notesUrl);
        return r;
    }

    /** The text for {@code key} from a key -> text map; English when it is missing or blank; null when neither. */
    public static String pick(Map<String, String> byKey, String key) {
        if (byKey == null) return null;
        String t = key == null ? null : byKey.get(key);
        if (t != null && !t.trim().isEmpty()) return t;
        t = byKey.get(ENGLISH);
        return t != null && !t.trim().isEmpty() ? t : null;
    }

    /**
     * The text to show: UTF-8 (a bad byte sequence or an empty text: null), BOM dropped, CRLF as LF, other control
     * characters but tab dropped; longer than {@link #MAX} bytes: cut at the last line end before it.
     */
    public static String text(byte[] body) {
        if (body == null || body.length == 0) return null;
        int n = body.length;
        if (n > MAX) {
            n = MAX;
            int cut = -1;
            for (int i = n - 1; i >= 0; i--) {
                if (body[i] == '\n') {
                    cut = i;
                    break;
                }
            }
            if (cut > 0) {
                n = cut;
            } else {
                while (n > 0 && (body[n] & 0xC0) == 0x80) n--;   // not inside a UTF-8 sequence
            }
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        String s;
        try {
            s = dec.decode(ByteBuffer.wrap(body, 0, n)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        if (s.startsWith("﻿")) s = s.substring(1);
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') continue;
            if (c < 0x20 && c != '\n' && c != '\t') continue;
            if (c == 0x7F) continue;
            b.append(c);
        }
        String t = b.toString().trim();
        return t.isEmpty() ? null : t;
    }
}
