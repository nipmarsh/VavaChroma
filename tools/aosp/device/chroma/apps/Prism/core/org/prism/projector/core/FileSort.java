package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Orders the file browser rows. */
public final class FileSort {
    private FileSort() {}

    public enum By { NAME, DATE, SIZE, TYPE }

    /**
     * A new sorted list; the input is not changed (null gives an empty list). Hidden names (starting with a dot)
     * and entries that are null or have a null name or path are dropped. Folders come first, sorted by name case-insensitively, except for DATE where
     * folders are newest first too. Files: NAME is case-insensitive A-Z, DATE newest first, SIZE largest first, TYPE by
     * {@link MediaKinds.Kind} order then name. Equal keys are ordered by exact name, then by path, so the order
     * does not depend on the input order.
     */
    public static List<FileEntry> sort(List<FileEntry> l, final By by) {
        List<FileEntry> out = new ArrayList<>();
        if (l == null) return out;
        for (FileEntry e : l) {
            if (e != null && e.name != null && e.path != null && !MediaKinds.hidden(e.name)) out.add(e);
        }
        Collections.sort(out, new Comparator<FileEntry>() {
            @Override public int compare(FileEntry a, FileEntry b) {
                if (a.dir != b.dir) return a.dir ? -1 : 1;
                int c = 0;
                if (a.dir) {
                    if (by == By.DATE) c = Long.compare(b.modifiedMs, a.modifiedMs);
                } else {
                    switch (by) {
                        case DATE: c = Long.compare(b.modifiedMs, a.modifiedMs); break;
                        case SIZE: c = Long.compare(b.size, a.size); break;
                        case TYPE: c = MediaKinds.of(a.name).compareTo(MediaKinds.of(b.name)); break;
                        default: break;
                    }
                }
                if (c != 0) return c;
                return byName(a, b);
            }
        });
        return out;
    }

    private static int byName(FileEntry a, FileEntry b) {
        int c = a.name.compareToIgnoreCase(b.name);
        if (c != 0) return c;
        c = a.name.compareTo(b.name);
        return c != 0 ? c : a.path.compareTo(b.path);
    }
}
