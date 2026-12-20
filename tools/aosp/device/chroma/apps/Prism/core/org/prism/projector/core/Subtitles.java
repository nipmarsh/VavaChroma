package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsers for external subtitle files: srt, ass/ssa, smi (SAMI) and sub (MicroDVD). */
public final class Subtitles {
    private static final long SAMI_LAST_MS = 4000;
    private static final Pattern SRT_TIME = Pattern.compile(
            "(\\d+):(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})\\s*-->\\s*(\\d+):(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    private static final Pattern SYNC = Pattern.compile("<sync\\s+start\\s*=\\s*[\"']?(\\d+)[\"']?[^>]*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MDVD = Pattern.compile("^\\{(\\d+)\\}\\{(\\d*)\\}(.*)$");

    private Subtitles() {}

    public static List<SubtitleCue> parse(String text, String ext, float fps) {
        List<SubtitleCue> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        if (text.charAt(0) == '\uFEFF') text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        if (e.startsWith(".")) e = e.substring(1);
        switch (e) {
            case "srt": srt(text, out); break;
            case "ass":
            case "ssa": ass(text, out); break;
            case "smi":
            case "sami": smi(text, out); break;
            case "sub": microDvd(text, fps, out); break;
            default: break;
        }
        Collections.sort(out, new Comparator<SubtitleCue>() {
            @Override public int compare(SubtitleCue a, SubtitleCue b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return out;
    }

    /** Text of the cues covering posMs, with the user's delay (positive = later); "" when none. */
    public static String at(List<SubtitleCue> cues, long posMs, long delayMs) {
        if (cues == null) return "";
        StringBuilder sb = null;
        for (SubtitleCue c : cues) {
            if (c.startMs + delayMs > posMs) break;
            if (posMs < c.endMs + delayMs) {
                if (sb == null) sb = new StringBuilder(c.text);
                else sb.append('\n').append(c.text);
            }
        }
        return sb == null ? "" : sb.toString();
    }

    private static long ms(String h, String m, String s, String frac) {
        long f = Long.parseLong(frac);
        if (frac.length() == 1) f *= 100;
        else if (frac.length() == 2) f *= 10;
        return ((Long.parseLong(h) * 60 + Long.parseLong(m)) * 60 + Long.parseLong(s)) * 1000 + f;
    }

    private static void srt(String text, List<SubtitleCue> out) {
        for (String block : text.split("\n\\s*\n")) {
            String[] lines = block.split("\n");
            for (int i = 0; i < lines.length; i++) {
                Matcher m = SRT_TIME.matcher(lines[i]);
                if (!m.find()) continue;
                StringBuilder sb = new StringBuilder();
                for (int j = i + 1; j < lines.length; j++) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(lines[j]);
                }
                String t = TAGS.matcher(sb).replaceAll("").trim();
                if (!t.isEmpty()) {
                    out.add(new SubtitleCue(ms(m.group(1), m.group(2), m.group(3), m.group(4)),
                            ms(m.group(5), m.group(6), m.group(7), m.group(8)), t));
                }
                break;
            }
        }
    }

    private static long assTime(String s) {
        String[] p = s.trim().split("[:.]");
        if (p.length != 4) return -1;
        return ms(p[0], p[1], p[2], p[3]);
    }

    private static void ass(String text, List<SubtitleCue> out) {
        int iStart = 1, iEnd = 2, iText = 9, cols = 10;
        boolean inEvents = false;
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (l.startsWith("[")) {
                inEvents = l.equalsIgnoreCase("[Events]");
                continue;
            }
            if (inEvents && l.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] f = l.substring(7).split(",");
                cols = f.length;
                for (int i = 0; i < f.length; i++) {
                    String n = f[i].trim();
                    if (n.equalsIgnoreCase("Start")) iStart = i;
                    else if (n.equalsIgnoreCase("End")) iEnd = i;
                    else if (n.equalsIgnoreCase("Text")) iText = i;
                }
            } else if (l.regionMatches(true, 0, "Dialogue:", 0, 9)) {
                String[] f = l.substring(9).trim().split(",", cols);
                if (f.length <= Math.max(iText, Math.max(iStart, iEnd))) continue;
                try {
                    long s = assTime(f[iStart]);
                    long e = assTime(f[iEnd]);
                    if (s < 0 || e < 0) continue;
                    String t = f[iText].replaceAll("\\{[^}]*\\}", "").replace("\\N", "\n").replace("\\n", "\n")
                            .replace("\\h", " ").trim();
                    if (!t.isEmpty()) out.add(new SubtitleCue(s, e, t));
                } catch (NumberFormatException ex) {
                    // skip the bad line
                }
            }
        }
    }

    private static String samiText(String s) {
        String t = s.replaceAll("(?i)<br\\s*/?>", "\n");
        t = TAGS.matcher(t).replaceAll("").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&amp;", "&");
        StringBuilder sb = new StringBuilder();
        for (String line : t.split("\n")) {
            String x = line.trim();
            if (x.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(x);
        }
        return sb.toString();
    }

    private static void smi(String text, List<SubtitleCue> out) {
        Matcher m = SYNC.matcher(text);
        List<long[]> starts = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        int prevEnd = -1;
        long prevStart = 0;
        while (m.find()) {
            if (prevEnd >= 0) {
                starts.add(new long[] {prevStart});
                bodies.add(text.substring(prevEnd, m.start()));
            }
            prevStart = Long.parseLong(m.group(1));
            prevEnd = m.end();
        }
        if (prevEnd < 0) return;
        starts.add(new long[] {prevStart});
        String last = text.substring(prevEnd);
        int body = last.toLowerCase(Locale.ROOT).indexOf("</body>");
        bodies.add(body >= 0 ? last.substring(0, body) : last);
        for (int i = 0; i < starts.size(); i++) {
            String t = samiText(bodies.get(i));
            if (t.isEmpty()) continue;
            long s = starts.get(i)[0];
            long e = i + 1 < starts.size() ? starts.get(i + 1)[0] : s + SAMI_LAST_MS;
            out.add(new SubtitleCue(s, e, t));
        }
    }

    private static void microDvd(String text, float fps, List<SubtitleCue> out) {
        float f = fps > 0 ? fps : 25f;
        boolean first = true;
        for (String line : text.split("\n")) {
            Matcher m = MDVD.matcher(line.trim());
            if (!m.matches()) continue;
            if (first) {
                first = false;
                if (m.group(1).equals("1") && m.group(2).equals("1")) {
                    try {
                        float v = Float.parseFloat(m.group(3).trim());
                        if (v > 0) f = v;
                        continue;
                    } catch (NumberFormatException e) {
                        // not an fps header
                    }
                }
            }
            long s = Math.round(Long.parseLong(m.group(1)) * 1000.0 / f);
            long e = m.group(2).isEmpty() ? s + 3000 : Math.round(Long.parseLong(m.group(2)) * 1000.0 / f);
            String t = m.group(3).replaceAll("\\{[^}]*\\}", "").replace("|", "\n").trim();
            if (!t.isEmpty()) out.add(new SubtitleCue(s, e, t));
        }
    }
}
