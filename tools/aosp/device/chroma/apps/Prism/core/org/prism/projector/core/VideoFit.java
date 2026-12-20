package org.prism.projector.core;

/** Size of the video surface for each picture-ratio choice and zoom; the caller centres it. */
public final class VideoFit {
    public enum Ratio { ADAPTIVE, FULL, R4_3, R16_9, OVERSCAN }

    private VideoFit() {}

    private static int[] fit(double aspect, int screenW, int screenH) {
        double w = screenW;
        double h = w / aspect;
        if (h > screenH) {
            h = screenH;
            w = h * aspect;
        }
        return new int[] {(int) Math.round(w), (int) Math.round(h)};
    }

    public static int[] size(Ratio r, int zoom, int videoW, int videoH, float pixelRatio, int screenW, int screenH) {
        int[] s;
        switch (r) {
            case FULL:
                s = new int[] {screenW, screenH};
                break;
            case R4_3:
                s = fit(4.0 / 3.0, screenW, screenH);
                break;
            case R16_9:
                s = fit(16.0 / 9.0, screenW, screenH);
                break;
            case OVERSCAN:
                s = new int[] {(int) Math.round(screenW * 1.05), (int) Math.round(screenH * 1.05)};
                break;
            default:
                if (videoW <= 0 || videoH <= 0) {
                    s = new int[] {screenW, screenH};
                } else {
                    double pr = pixelRatio > 0 ? pixelRatio : 1f;
                    s = fit(videoW * pr / videoH, screenW, screenH);
                }
        }
        int z = Math.max(1, zoom);
        return new int[] {s[0] * z, s[1] * z};
    }
}
