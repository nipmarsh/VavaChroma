package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Which items a player steps through: one folder, a whole category on a volume, or just the one file. */
public final class PlayScope {
    public static final String EXTRA = "org.prism.projector.extra.SCOPE";

    public enum Type { SINGLE, FOLDER, CATEGORY }

    public final Type type;
    /** Folder path (FOLDER) or volume root (CATEGORY); null for SINGLE. */
    public final String path;
    /** Category kind (CATEGORY); null otherwise. */
    public final MediaKinds.Kind kind;

    private PlayScope(Type type, String path, MediaKinds.Kind kind) {
        this.type = type;
        this.path = path;
        this.kind = kind;
    }

    public static PlayScope folder(String absDir) {
        return new PlayScope(Type.FOLDER, absDir, null);
    }

    public static PlayScope category(String volumeRoot, MediaKinds.Kind kind) {
        return new PlayScope(Type.CATEGORY, volumeRoot, kind);
    }

    public static PlayScope single() {
        return new PlayScope(Type.SINGLE, null, null);
    }

    public String encode() {
        switch (type) {
            case FOLDER: return "folder:" + path;
            case CATEGORY: return "category:" + kind.name() + ":" + path;
            default: return "single";
        }
    }

    public static PlayScope decode(String s) {
        if (s == null) return single();
        if (s.startsWith("folder:") && s.length() > 7) return folder(s.substring(7));
        if (s.startsWith("category:")) {
            int c = s.indexOf(':', 9);
            if (c > 9 && c < s.length() - 1) {
                try {
                    return category(s.substring(c + 1), MediaKinds.Kind.valueOf(s.substring(9, c)));
                } catch (IllegalArgumentException e) {
                    return single();
                }
            }
        }
        return single();
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Items of {@code kind}, sorted by file name A-Z ignoring case (VAVA: _display_name ASC). */
    public static List<String> order(List<String> paths, final MediaKinds.Kind kind) {
        List<String> out = new ArrayList<>();
        for (String p : paths) if (MediaKinds.of(name(p)) == kind) out.add(p);
        Collections.sort(out, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int c = name(a).toLowerCase(Locale.ROOT).compareTo(name(b).toLowerCase(Locale.ROOT));
                return c != 0 ? c : a.compareTo(b);
            }
        });
        return out;
    }

    public static int indexOf(List<String> ordered, String path) {
        return ordered.indexOf(path);
    }

    @Override public boolean equals(Object o) {
        if (!(o instanceof PlayScope)) return false;
        PlayScope s = (PlayScope) o;
        return type == s.type && kind == s.kind && (path == null ? s.path == null : path.equals(s.path));
    }

    @Override public int hashCode() {
        return encode().hashCode();
    }

    @Override public String toString() {
        return encode();
    }
}
