package org.prism.projector.core;

/**
 * The root helper's progress file ({@code /data/chroma/ota/progress}, root 0644): one line
 * {@code "<stage|apply> <bytes checked> <bytes in all>"}, rewritten by {@code chroma-ota} at each whole percent while
 * its stage or apply checks run, removed when the run ends. The screen trusts it only while the matching helper
 * service runs ({@link OtaScreen#during}). Anything else (missing file, another phase word, done above the total, a
 * total of 0) is no progress: {@link #parse} gives null.
 */
public final class OtaProgress {
    public static final String PATH = "/data/chroma/ota/progress";
    public static final String STAGE = "stage", APPLY = "apply";

    public final String phase;
    public final long done, total;

    private OtaProgress(String phase, long done, long total) {
        this.phase = phase;
        this.done = done;
        this.total = total;
    }

    /** The parsed line (one line, a trailing newline allowed), or null. */
    public static OtaProgress parse(String text) {
        if (text == null) return null;
        String s = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        if (!s.matches("(stage|apply) [0-9]{1,18} [0-9]{1,18}")) return null;
        String[] f = s.split(" ");
        long done = Long.parseLong(f[1]), total = Long.parseLong(f[2]);
        if (total <= 0 || done > total) return null;
        return new OtaProgress(f[0], done, total);
    }

    /** 0..99: 100 is never shown, the helper's own end (its status line) closes the bar. */
    public int percent() {
        long p = done <= Long.MAX_VALUE / 100 ? done * 100 / total : done / (total / 100);
        return (int) Math.max(0, Math.min(99, p));
    }

    /** {@code p}'s percent when it is of {@code phase}, else 0 (nothing written yet for this run). */
    public static int percent(OtaProgress p, String phase) {
        return p != null && p.phase.equals(phase) ? p.percent() : 0;
    }
}
