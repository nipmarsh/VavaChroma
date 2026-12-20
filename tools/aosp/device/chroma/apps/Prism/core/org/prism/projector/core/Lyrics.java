package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Timed lyrics from an LRC text. Tags other than [offset:] are skipped; stamps are [mm:ss], [mm:ss.xx], [mm:ss.xxx]. */
public final class Lyrics {
    public static final class Line {
        public final long ms;
        public final String text;
        public Line(long ms, String text) { this.ms = ms; this.text = text; }
    }

    private final List<Line> lines;

    private Lyrics(List<Line> lines) { this.lines = Collections.unmodifiableList(lines); }

    public List<Line> lines() { return lines; }

    public static Lyrics parse(String text) {
        List<Line> out = new ArrayList<>();
        long offset = 0;
        if (text != null) {
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            for (String raw : text.split("\r\n|\r|\n", -1)) {
                String s = raw.trim();
                List<Long> stamps = new ArrayList<>();
                int p = 0;
                while (p < s.length() && s.charAt(p) == '[') {
                    int e = s.indexOf(']', p);
                    if (e < 0) break;
                    String tag = s.substring(p + 1, e).trim();
                    long t = stamp(tag);
                    if (t >= 0) stamps.add(t);
                    else if (tag.toLowerCase(java.util.Locale.ROOT).startsWith("offset:")) {
                        try { offset = Long.parseLong(tag.substring(7).trim()); } catch (NumberFormatException x) { /* keep */ }
                    } else if (!isKnownTag(tag)) break;
                    p = e + 1;
                }
                if (stamps.isEmpty()) continue;
                String body = s.substring(p).trim();
                if (body.isEmpty()) body = "......";
                for (long t : stamps) out.add(new Line(t, body));
            }
        }
        final long off = offset;
        List<Line> shifted = new ArrayList<>();
        for (Line l : out) shifted.add(new Line(Math.max(0, l.ms - off), l.text));
        Collections.sort(shifted, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) { return Long.compare(a.ms, b.ms); }
        });
        return new Lyrics(shifted);
    }

    private static boolean isKnownTag(String tag) {
        int c = tag.indexOf(':');
        return c > 0 && tag.substring(0, c).matches("[A-Za-z]+");
    }

    /** Milliseconds of "mm:ss", "mm:ss.x", "mm:ss.xx" or "mm:ss.xxx", or -1 when tag is not a stamp. */
    private static long stamp(String t) {
        int c = t.indexOf(':');
        if (c <= 0) return -1;
        String mm = t.substring(0, c), rest = t.substring(c + 1), frac = "";
        int d = rest.indexOf('.');
        if (d >= 0) { frac = rest.substring(d + 1); rest = rest.substring(0, d); }
        if (!digits(mm) || !digits(rest) || rest.isEmpty() || (d >= 0 && (!digits(frac) || frac.isEmpty()))) return -1;
        long ms = 0;
        if (!frac.isEmpty()) {
            String f = (frac + "00").substring(0, 3);
            ms = Long.parseLong(f);
        }
        return Long.parseLong(mm) * 60000L + Long.parseLong(rest) * 1000L + ms;
    }

    private static boolean digits(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return s.length() < 10;
    }

    /** Index of the last line at or before posMs, or -1 before the first. */
    public int indexAt(long posMs) {
        int r = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).ms <= posMs) r = i; else break;
        }
        return r;
    }

    /** 0..1 across the current line; 0 before the first line and on the last line. */
    public float sweep(long posMs) {
        int i = indexAt(posMs);
        if (i < 0 || i + 1 >= lines.size()) return 0f;
        long a = lines.get(i).ms, b = lines.get(i + 1).ms;
        if (b <= a) return 0f;
        return Math.min(1f, Math.max(0f, (posMs - a) / (float) (b - a)));
    }
}
