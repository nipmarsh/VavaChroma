package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import java.nio.charset.Charset;
import org.junit.Test;

public class TextDecodeTest {
    private static byte[] cat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    @Test
    public void utf8BomIsRemoved() {
        byte[] b = cat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, "Été".getBytes(Charset.forName("UTF-8")));
        assertEquals("Été", TextDecode.decode(b, "windows-1252"));
    }

    @Test
    public void utf16Boms() {
        byte[] le = cat(new byte[] {(byte) 0xFF, (byte) 0xFE}, "Hi é".getBytes(Charset.forName("UTF-16LE")));
        byte[] be = cat(new byte[] {(byte) 0xFE, (byte) 0xFF}, "Hi é".getBytes(Charset.forName("UTF-16BE")));
        assertEquals("Hi é", TextDecode.decode(le, "windows-1252"));
        assertEquals("Hi é", TextDecode.decode(be, "windows-1252"));
    }

    @Test
    public void validUtf8WithoutBom() {
        assertEquals("Été", TextDecode.decode("Été".getBytes(Charset.forName("UTF-8")), "windows-1252"));
    }

    @Test
    public void fallbackWhenNotUtf8() {
        assertEquals("Été", TextDecode.decode("Été".getBytes(Charset.forName("windows-1252")), "windows-1252"));
        assertEquals("中文", TextDecode.decode("中文".getBytes(Charset.forName("GBK")), "GBK"));
    }

    @Test
    public void badFallbackNameStillDecodes() {
        assertEquals("Été", TextDecode.decode("Été".getBytes(Charset.forName("windows-1252")), "no-such-charset"));
        assertEquals("", TextDecode.decode(new byte[0], "GBK"));
        assertEquals("", TextDecode.decode(null, "GBK"));
    }

    @Test
    public void localeFallbackPicksTheCodePage() {
        assertEquals("GBK", TextDecode.localeFallback("zh", "CN", ""));
        assertEquals("GBK", TextDecode.localeFallback("zh", "", "Hans"));
        assertEquals("Big5", TextDecode.localeFallback("zh", "TW", ""));
        assertEquals("Big5", TextDecode.localeFallback("zh", "HK", ""));
        assertEquals("Big5", TextDecode.localeFallback("zh", "", "Hant"));
        assertEquals("Shift_JIS", TextDecode.localeFallback("ja", "JP", ""));
        assertEquals("windows-1256", TextDecode.localeFallback("ar", "EG", ""));
        assertEquals("windows-1252", TextDecode.localeFallback("en", "US", ""));
        assertEquals("windows-1252", TextDecode.localeFallback("fr", "FR", ""));
        assertEquals("windows-1252", TextDecode.localeFallback(null, null, null));
    }

    @Test
    public void localeFallbackDecodes() {
        String fb = TextDecode.localeFallback("zh", "TW", "");
        assertEquals("中文", TextDecode.decode("中文".getBytes(Charset.forName("Big5")), fb));
        fb = TextDecode.localeFallback("ja", "JP", "");
        assertEquals("日本語", TextDecode.decode("日本語".getBytes(Charset.forName("Shift_JIS")), fb));
    }
}
