package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class StandardPictureTest {
    /** The chip: each mode has its own values, the gains belong to colour temperature 0. */
    private static final class Chip implements StandardPicture.Tv {
        int mode = 7;
        String broken;
        final Map<Integer, Map<String, Integer>> modes = new HashMap<>();
        final List<String> writes = new ArrayList<>();

        Map<String, Integer> of(int m) {
            return modes.computeIfAbsent(m, x -> new HashMap<>(Map.of(ImageValues.CLR_TEMP, 2, ImageValues.LUMA, 3,
                    ImageValues.LOCAL_CONTRAST, 3, ImageValues.MJC, 3, ImageValues.GAIN_R, 89)));
        }

        @Override public Integer get(String k) {
            return k.equals(broken) ? null : k.equals(ImageValues.PICTURE_MODE) ? (Integer) mode : of(mode).get(k);
        }

        @Override public boolean set(String k, int v) {
            assertTrue(k + "=" + v, ImageValues.tvWriteAllowed(k, v));
            writes.add(k + "=" + v);
            if (k.equals(ImageValues.PICTURE_MODE)) mode = v;
            else if (k.contains("gain") && of(mode).get(ImageValues.CLR_TEMP) != 0) return false;
            else of(mode).put(k, v);
            return true;
        }
    }

    private static void assertOurs(Map<String, Integer> m) {
        assertEquals(Map.of(ImageValues.CLR_TEMP, 0, ImageValues.GAIN_R, -3, ImageValues.GAIN_G, -6, ImageValues.GAIN_B, -13,
                ImageValues.LUMA, 2, ImageValues.LOCAL_CONTRAST, 2, ImageValues.MJC, 2), m);
    }

    private final Chip chip = new Chip();

    @Test public void vavasStandardBecomesOurs() {
        assertTrue(StandardPicture.first(chip));
        assertOurs(chip.of(7));
        assertFalse("no mode change, no black screen", chip.writes.toString().contains("picture_mode"));
    }

    @Test public void anotherModeInUseComesBackUntouched() {
        chip.mode = 9;
        Map<String, Integer> film = new HashMap<>(chip.of(9));
        assertTrue(StandardPicture.first(chip));
        assertOurs(chip.of(7));
        assertEquals(9, chip.mode);
        assertEquals(film, chip.of(9));
    }

    @Test public void whatTheOwnerChangedStays() {
        chip.of(7).put(ImageValues.CLR_TEMP, 3);
        chip.of(7).put(ImageValues.MJC, 0);
        assertTrue(StandardPicture.first(chip));
        assertEquals(List.of("g_video__vid_luma=2", "g_video__vid_local_contrast=2"), chip.writes);
    }

    @Test public void anUnreadableValueIsTriedAgain() {
        chip.broken = ImageValues.LUMA;
        assertFalse(StandardPicture.first(chip));
        chip.broken = null;
        assertTrue(StandardPicture.first(chip));
        assertOurs(chip.of(7));
        chip.broken = ImageValues.PICTURE_MODE;
        chip.writes.clear();
        assertFalse(StandardPicture.first(chip));
        assertTrue(chip.writes.isEmpty());
    }

    @Test public void theResetWritesEverything() {
        chip.of(7).put(ImageValues.MJC, 0);
        assertTrue(StandardPicture.write(chip));
        assertOurs(chip.of(7));
    }
}
