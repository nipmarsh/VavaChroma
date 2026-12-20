package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class VideoFitTest {
    @Test
    public void ratios() {
        assertArrayEquals(new int[] {1920, 800}, VideoFit.size(VideoFit.Ratio.ADAPTIVE, 1, 1920, 800, 1f, 1920, 1080));
        assertArrayEquals(new int[] {1920, 1080}, VideoFit.size(VideoFit.Ratio.FULL, 1, 1920, 800, 1f, 1920, 1080));
        assertArrayEquals(new int[] {1440, 1080}, VideoFit.size(VideoFit.Ratio.R4_3, 1, 1920, 800, 1f, 1920, 1080));
        assertArrayEquals(new int[] {1920, 1080}, VideoFit.size(VideoFit.Ratio.R16_9, 1, 1920, 800, 1f, 1920, 1080));
        assertArrayEquals(new int[] {2016, 1134}, VideoFit.size(VideoFit.Ratio.OVERSCAN, 1, 1920, 800, 1f, 1920, 1080));
    }

    @Test
    public void zoomMultiplies() {
        assertArrayEquals(new int[] {3840, 1600}, VideoFit.size(VideoFit.Ratio.ADAPTIVE, 2, 1920, 800, 1f, 1920, 1080));
    }

    @Test
    public void nonSquarePixelsAreHonoured() {
        assertArrayEquals(new int[] {1440, 1080},
                VideoFit.size(VideoFit.Ratio.ADAPTIVE, 1, 720, 576, 16f / 15f, 1920, 1080));
    }

    @Test
    public void unknownVideoSizeFillsTheScreen() {
        assertArrayEquals(new int[] {1920, 1080}, VideoFit.size(VideoFit.Ratio.ADAPTIVE, 1, 0, 0, 1f, 1920, 1080));
    }
}
