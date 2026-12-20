package org.prism.projector.core;

/**
 * How the bottom bar's tiles fit the screen (plain Java, all in pixels). Projection Mode's four long labels made
 * 4 x 488 px, wider than 1920, and the last tile ran off the bar and the screen (2026-12-18). In turn: the side
 * padding shrinks from {@code padMax} to {@code padMin} (not under: the tick sits left of the label), then each tile
 * takes its own width instead of the widest label's, then the text shrinks, but not under {@link #MIN_TEXT} of
 * {@link #TEXT}.
 */
public final class BarFit {
    public static final int TEXT = 28, MIN_TEXT = 22;

    /** Side padding of each label; whether all tiles take the widest label's width; the text size to use. */
    public final int pad;
    public final boolean equal;
    public final int textSize;

    private BarFit(int pad, boolean equal, int textSize) {
        this.pad = pad;
        this.equal = equal;
        this.textSize = textSize;
    }

    /**
     * @param avail   the width the tiles may take (screen minus the bar's margins and padding)
     * @param widths  each label's text width at {@link #TEXT}
     * @param margins one tile's start + end margins
     */
    public static BarFit of(int avail, int[] widths, int margins, int padMax, int padMin) {
        int n = Math.max(1, widths.length);
        int max = 0, sum = 0;
        for (int w : widths) {
            max = Math.max(max, w);
            sum += w;
        }
        int pad = padMax;
        if (n * (max + 2 * pad + margins) > avail) pad = Math.max(padMin, (avail / n - margins - max) / 2);
        boolean equal = n * (max + 2 * pad + margins) <= avail;
        int size = TEXT;
        int room = avail - n * (2 * pad + margins);
        if (!equal && sum > room) size = Math.max(MIN_TEXT, (int) Math.floor((double) TEXT * room / Math.max(1, sum)));
        return new BarFit(pad, equal, size);
    }
}
