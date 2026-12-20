package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.junit.Test;

public class OtaNotesTest {
    private static final String EN = "https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/notes.txt";
    private static final String DIR = "https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/";

    @Test
    public void keyFollowsTheValuesFolders() {
        assertEquals("en", OtaNotes.key(Locale.US));
        assertEquals("en", OtaNotes.key(Locale.UK));
        assertEquals("de", OtaNotes.key(Locale.GERMANY));
        assertEquals("fr", OtaNotes.key(Locale.CANADA_FRENCH));
        assertEquals("pt", OtaNotes.key(new Locale("pt", "BR")));
        assertEquals("ar", OtaNotes.key(new Locale("ar", "EG")));
        assertEquals("ja", OtaNotes.key(Locale.JAPAN));
        assertEquals("zh-CN", OtaNotes.key(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-TW", OtaNotes.key(Locale.TRADITIONAL_CHINESE));
        assertEquals("zh-TW", OtaNotes.key(new Locale("zh", "HK")));
        assertEquals("zh-TW", OtaNotes.key(Locale.forLanguageTag("zh-Hant-SG")));
        assertEquals("zh-CN", OtaNotes.key(Locale.forLanguageTag("zh-Hans-HK")));
        assertEquals("zh-CN", OtaNotes.key(new Locale("zh")));
        assertEquals("en", OtaNotes.key(new Locale("nl", "NL")));      // no Prism texts in Dutch: English
        assertEquals("en", OtaNotes.key(null));
        for (String k : OtaNotes.KEYS) assertTrue(k, OtaNotes.KEYS.contains(OtaNotes.key(Locale.forLanguageTag(k))));
    }

    @Test
    public void urlsTryTheLanguageThenEnglish() {
        assertEquals(Arrays.asList(DIR + "notes-de.txt", EN), OtaNotes.urls(EN, "de"));
        assertEquals(Arrays.asList(DIR + "notes-zh-TW.txt", EN), OtaNotes.urls(EN, "zh-TW"));
        assertEquals(Collections.singletonList(EN), OtaNotes.urls(EN, "en"));
        assertEquals(Collections.singletonList(EN), OtaNotes.urls(EN, "nl"));    // not a notes language
        assertEquals(Collections.singletonList(EN), OtaNotes.urls(EN, null));
        assertEquals(Collections.singletonList(DIR + "notes"), OtaNotes.urls(DIR + "notes", "de"));
        assertEquals(Collections.singletonList(DIR + ".txt"), OtaNotes.urls(DIR + ".txt", "de"));
        assertTrue(OtaNotes.urls(null, "de").isEmpty());
        assertTrue(OtaNotes.urls("", "de").isEmpty());
    }

    @Test
    public void pickFallsBackToEnglish() {
        Map<String, String> m = new HashMap<>();
        m.put("en", "English notes");
        m.put("de", "Deutsche Hinweise");
        m.put("fr", "  ");
        assertEquals("Deutsche Hinweise", OtaNotes.pick(m, "de"));
        assertEquals("English notes", OtaNotes.pick(m, "fr"));      // blank: English
        assertEquals("English notes", OtaNotes.pick(m, "ja"));      // missing: English
        assertEquals("English notes", OtaNotes.pick(m, null));
        m.remove("en");
        assertNull(OtaNotes.pick(m, "ja"));
        assertNull(OtaNotes.pick(null, "de"));
    }

    @Test
    public void textIsPlainAndCapped() {
        assertEquals("Line 1\nLine 2", OtaNotes.text("﻿Line 1\r\nLine 2\r\n".getBytes(StandardCharsets.UTF_8)));
        assertEquals("ab\tc", OtaNotes.text("a\u0007b\tc\u001b".getBytes(StandardCharsets.UTF_8)));
        assertNull(OtaNotes.text(new byte[0]));
        assertNull(OtaNotes.text(null));
        assertNull(OtaNotes.text(" \n ".getBytes(StandardCharsets.UTF_8)));
        assertNull(OtaNotes.text(new byte[] {(byte) 0xC3, (byte) 0x28}));         // not UTF-8
        StringBuilder b = new StringBuilder();
        while (b.length() < OtaNotes.MAX + 500) b.append("- 更新 line\n");
        String t = OtaNotes.text(b.toString().getBytes(StandardCharsets.UTF_8));
        assertTrue(t.getBytes(StandardCharsets.UTF_8).length <= OtaNotes.MAX);
        assertTrue(t.endsWith("line"));                                            // cut at a line end
        byte[] one = new byte[OtaNotes.MAX + 1];
        Arrays.fill(one, (byte) 'a');
        one[OtaNotes.MAX - 1] = (byte) 0xE6;                                       // a 3-byte character across the cap
        one[OtaNotes.MAX] = (byte) 0x9B;
        String u = OtaNotes.text(one);
        assertEquals(OtaNotes.MAX - 1, u.length());
    }
}
