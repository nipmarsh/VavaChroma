package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Groups image paths into albums, one per parent folder. */
public final class Albums {
    private Albums() {}

    public static final class Album {
        public final String dir;
        public final int count;
        public final List<String> firstFour;

        Album(String dir, int count, List<String> firstFour) {
            this.dir = dir;
            this.count = count;
            this.firstFour = firstFour;
        }
    }

    /**
     * One album per parent folder. Albums are ordered by folder path (case-insensitive), except that volume
     * roots come first. A path is a volume root exactly when it is /storage/emulated/N or /storage/XXXX
     * (a single component under /storage, which is how removable volumes appear); roots are ordered by path
     * among themselves. {@code firstFour} holds up to four paths of the album, sorted by file name
     * (case-insensitive, then by path).
     */
    public static List<Album> group(List<String> imagePaths) {
        List<Album> out = new ArrayList<>();
        if (imagePaths == null) return out;
        Map<String, List<String>> byDir = new LinkedHashMap<>();
        for (String p : new java.util.LinkedHashSet<>(imagePaths)) {
            if (p == null) continue;
            int i = p.lastIndexOf('/');
            String dir = i <= 0 ? (i == 0 ? "/" : "") : p.substring(0, i);
            List<String> l = byDir.get(dir);
            if (l == null) { l = new ArrayList<>(); byDir.put(dir, l); }
            l.add(p);
        }
        for (Map.Entry<String, List<String>> e : byDir.entrySet()) {
            List<String> l = e.getValue();
            Collections.sort(l, new Comparator<String>() {
                @Override public int compare(String a, String b) {
                    int c = name(a).compareToIgnoreCase(name(b));
                    return c != 0 ? c : a.compareTo(b);
                }
            });
            out.add(new Album(e.getKey(), l.size(),
                Collections.unmodifiableList(new ArrayList<>(l.subList(0, Math.min(4, l.size()))))));
        }
        Collections.sort(out, new Comparator<Album>() {
            @Override public int compare(Album a, Album b) {
                boolean ra = isRoot(a.dir), rb = isRoot(b.dir);
                if (ra != rb) return ra ? -1 : 1;
                int c = a.dir.compareToIgnoreCase(b.dir);
                return c != 0 ? c : a.dir.compareTo(b.dir);
            }
        });
        return out;
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static boolean isRoot(String dir) {
        if (!dir.startsWith("/storage/")) return false;
        String rest = dir.substring("/storage/".length());
        if (rest.startsWith("emulated/")) rest = rest.substring("emulated/".length());
        else if (rest.equals("emulated")) return false;
        return !rest.isEmpty() && rest.indexOf('/') < 0;
    }
}
