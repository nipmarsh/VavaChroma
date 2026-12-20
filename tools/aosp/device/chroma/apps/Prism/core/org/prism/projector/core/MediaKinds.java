package org.prism.projector.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** File kind and MIME type by extension (VAVA's lists, plus webp, heic, heif, opus, m4b, weba). */
public final class MediaKinds {
    public enum Kind { FOLDER, VIDEO, AUDIO, IMAGE, DOCUMENT, APK, OTHER }

    private static final Map<String, Kind> KIND = new HashMap<>();
    private static final Map<String, String> MIME = new HashMap<>();

    private static void add(Kind k, String mime, String... exts) {
        for (String e : exts) {
            KIND.put(e, k);
            MIME.put(e, mime);
        }
    }

    static {
        add(Kind.AUDIO, "audio/mpeg", "mp1", "mp2", "mp3");
        add(Kind.AUDIO, "audio/x-ms-wma", "wma");
        add(Kind.AUDIO, "audio/x-wav", "wav");
        add(Kind.AUDIO, "audio/aac", "aac");
        add(Kind.AUDIO, "audio/ac3", "ac3");
        add(Kind.AUDIO, "audio/mp4", "m4a", "m4b");
        add(Kind.AUDIO, "audio/midi", "mid");
        add(Kind.AUDIO, "audio/amr", "amr");
        add(Kind.AUDIO, "audio/ogg", "ogg");
        add(Kind.AUDIO, "audio/x-ape", "ape");
        add(Kind.AUDIO, "audio/flac", "flac");
        add(Kind.AUDIO, "audio/alac", "alac");
        add(Kind.AUDIO, "audio/x-matroska", "mka");
        add(Kind.AUDIO, "audio/x-aiff", "aif", "aiff");
        add(Kind.AUDIO, "audio/opus", "opus");
        add(Kind.AUDIO, "audio/webm", "weba");

        add(Kind.VIDEO, "video/3gpp", "3gp", "3gpp");
        add(Kind.VIDEO, "video/3gpp2", "3g2");
        add(Kind.VIDEO, "application/vnd.rn-realmedia-vbr", "rmvb");
        add(Kind.VIDEO, "application/vnd.rn-realmedia", "rm");
        add(Kind.VIDEO, "video/mp4", "mp4", "m4v", "f4v");
        add(Kind.VIDEO, "video/x-msvideo", "avi");
        add(Kind.VIDEO, "video/x-matroska", "mkv");
        add(Kind.VIDEO, "video/mpeg", "mpg", "mpeg", "m2v", "dat", "vob", "dvd", "mvc");
        add(Kind.VIDEO, "video/x-ms-wmv", "wmv");
        add(Kind.VIDEO, "video/x-ms-asf", "asf");
        add(Kind.VIDEO, "video/mp2t", "ts", "m2ts", "mts", "tp", "trp");
        add(Kind.VIDEO, "video/quicktime", "mov");
        add(Kind.VIDEO, "video/x-flv", "flv");
        add(Kind.VIDEO, "application/x-iso9660-image", "iso");
        add(Kind.VIDEO, "video/ogg", "ogm");
        add(Kind.VIDEO, "video/x-vp", "vp");
        add(Kind.VIDEO, "video/x-pmp", "pmp");
        add(Kind.VIDEO, "video/webm", "webm");

        add(Kind.IMAGE, "image/jpeg", "jpg", "jpeg");
        add(Kind.IMAGE, "image/png", "png");
        add(Kind.IMAGE, "image/bmp", "bmp");
        add(Kind.IMAGE, "image/gif", "gif");
        add(Kind.IMAGE, "image/webp", "webp");
        add(Kind.IMAGE, "image/heic", "heic");
        add(Kind.IMAGE, "image/heif", "heif");

        add(Kind.DOCUMENT, "text/plain", "txt", "log");
        add(Kind.DOCUMENT, "application/pdf", "pdf");
        add(Kind.DOCUMENT, "application/msword", "doc");
        add(Kind.DOCUMENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx");
        add(Kind.DOCUMENT, "application/vnd.ms-excel", "xls");
        add(Kind.DOCUMENT, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx");
        add(Kind.DOCUMENT, "application/vnd.ms-powerpoint", "ppt");
        add(Kind.DOCUMENT, "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx");

        add(Kind.APK, "application/vnd.android.package-archive", "apk");
    }

    private MediaKinds() {}

    private static String ext(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static Kind of(String fileName) {
        Kind k = KIND.get(ext(fileName));
        return k == null ? Kind.OTHER : k;
    }

    public static String mime(String fileName) {
        String m = MIME.get(ext(fileName));
        return m == null ? "application/octet-stream" : m;
    }

    /** Kind of an incoming intent MIME type, including VAVA's private appo/* types. */
    public static Kind ofType(String mimeType) {
        if (mimeType == null) return Kind.OTHER;
        String t = mimeType.toLowerCase(Locale.ROOT);
        if (t.startsWith("appo/video/") || t.startsWith("video/") || t.equals("text/texmacs")) return Kind.VIDEO;
        if (t.startsWith("appo/audio/") || t.startsWith("audio/") || t.equals("application/ogg")
                || t.equals("application/x-ogg") || t.equals("application/itunes") || t.equals("application/x-flac")) {
            return Kind.AUDIO;
        }
        if (t.startsWith("appo/image/") || t.startsWith("image/")) return Kind.IMAGE;
        return Kind.OTHER;
    }

    public static boolean hidden(String name) {
        return name != null && name.startsWith(".");
    }
}
