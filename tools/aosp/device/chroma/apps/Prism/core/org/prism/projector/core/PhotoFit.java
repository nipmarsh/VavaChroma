package org.prism.projector.core;

/** Sizes, panning and rotation for the photo viewer. */
public final class PhotoFit {
    private PhotoFit() {}

    /**
     * Size to decode a photo at: the rotated photo fitted inside the screen, ratio kept, never larger than the
     * original. Rotation 90 or 270 swaps the sides first. Any non-positive input gives {0, 0}; the result is at
     * least 1x1 otherwise.
     */
    public static int[] decodeSize(int w, int h, int rotation, int screenW, int screenH) {
        if (w <= 0 || h <= 0 || screenW <= 0 || screenH <= 0) return new int[] {0, 0};
        int r = ((rotation % 360) + 360) % 360;
        if (r == 90 || r == 270) { int t = w; w = h; h = t; }
        if (w <= screenW && h <= screenH) return new int[] {w, h};
        long nw, nh;
        if ((long) w * screenH >= (long) h * screenW) {
            nw = screenW;
            nh = Math.round((double) h * screenW / w);
        } else {
            nh = screenH;
            nw = Math.round((double) w * screenH / h);
        }
        return new int[] {(int) Math.max(1, nw), (int) Math.max(1, nh)};
    }

    /**
     * New pan after a step of (dx, dy) units, each unit 1/8 of the size, rounded. {@code viewW} and {@code viewH}
     * are the size of the fitted image on screen (from {@link #decodeSize}), not of the view: for a letterboxed
     * photo they are smaller than the screen. The offset is clamped to
     * +-(zoom-1)*size/2 so no black edge shows; at zoom 1 or less it is always {0, 0}.
     */
    public static int[] pan(int zoom, int panX, int panY, int dx, int dy, int viewW, int viewH) {
        if (zoom <= 1) return new int[] {0, 0};
        long maxX = (long) (zoom - 1) * viewW / 2;
        long maxY = (long) (zoom - 1) * viewH / 2;
        long x = (long) panX + (long) dx * Math.round(viewW / 8f);
        long y = (long) panY + (long) dy * Math.round(viewH / 8f);
        return new int[] {(int) Math.max(-maxX, Math.min(maxX, x)), (int) Math.max(-maxY, Math.min(maxY, y))};
    }

    /** Clockwise quarter turn: +90, modulo 360. */
    public static int rotate(int deg) {
        return (((deg + 90) % 360) + 360) % 360;
    }
}
