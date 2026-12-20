package org.prism.projector.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;

/** Text file bytes to a String: BOM first, then strict UTF-8, then the fallback charset. */
public final class TextDecode {
    private TextDecode() {}

    public static String decode(byte[] b, String fallbackCharset) {
        if (b == null || b.length == 0) return "";
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        }
        try {
            return Charset.forName("UTF-8").newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, charset(fallbackCharset));
        }
    }

    /**
     * The legacy code page to try when a subtitle is neither BOM-marked nor valid UTF-8, from the system locale
     * (language and region, e.g. "zh", "TW"): GBK for Simplified Chinese, Big5 for Traditional Chinese
     * (Taiwan, Hong Kong, Macau or the Hant script), Shift_JIS for Japanese, windows-1256 for Arabic,
     * else windows-1252.
     */
    public static String localeFallback(String language, String region, String script) {
        String lang = language == null ? "" : language.toLowerCase(java.util.Locale.ROOT);
        String reg = region == null ? "" : region.toUpperCase(java.util.Locale.ROOT);
        switch (lang) {
            case "zh":
                if ("Hant".equalsIgnoreCase(script) || "TW".equals(reg) || "HK".equals(reg) || "MO".equals(reg)) {
                    return "Big5";
                }
                return "GBK";
            case "ja":
                return "Shift_JIS";
            case "ar":
                return "windows-1256";
            default:
                return "windows-1252";
        }
    }

    private static Charset charset(String name) {
        try {
            if (name != null) return Charset.forName(name);
        } catch (RuntimeException e) {
            // unknown or illegal name: use the default below
        }
        return Charset.forName("windows-1252");
    }
}
