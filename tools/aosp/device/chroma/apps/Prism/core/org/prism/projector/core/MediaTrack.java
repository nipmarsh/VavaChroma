package org.prism.projector.core;

import java.util.Locale;

/** One audio track as shown in the sound-track list. */
public final class MediaTrack {
    public final int id;
    public final String language;
    public final String mime;
    public final int channels;
    public final boolean selected;

    public MediaTrack(int id, String language, String mime, int channels, boolean selected) {
        this.id = id;
        this.language = language;
        this.mime = mime;
        this.channels = channels;
        this.selected = selected;
    }

    public String codecLabel() {
        return codec(mime);
    }

    public String channelsLabel() {
        return channels(channels);
    }

    public static String chip(String mime, int channels) {
        String c = codec(mime);
        String ch = channels > 0 ? channels(channels) : "";
        return c.isEmpty() ? ch : ch.isEmpty() ? c : c + " " + ch;
    }

    private static String codec(String mime) {
        if (mime == null) return "";
        String m = mime.toLowerCase(Locale.ROOT);
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi).trim();
        switch (m) {
            case "audio/ac3": return "AC3";
            case "audio/eac3":
            case "audio/eac3-joc": return "E-AC3";
            case "audio/ac4": return "AC4";
            case "audio/vnd.dts": return "DTS";
            case "audio/vnd.dts.hd": return "DTS-HD";
            case "audio/true-hd": return "TrueHD";
            case "audio/mp4a-latm":
            case "audio/aac": return "AAC";
            case "audio/mpeg": return "MP3";
            case "audio/flac": return "FLAC";
            case "audio/opus": return "Opus";
            case "audio/vorbis": return "Vorbis";
            default:
                int slash = m.indexOf('/');
                return (slash >= 0 ? m.substring(slash + 1) : m).toUpperCase(Locale.ROOT);
        }
    }

    private static String channels(int n) {
        switch (n) {
            case 2: return "2.0";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return n + " ch";
        }
    }
}
