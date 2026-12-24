package org.prism.projector.core;

/**
 * The Standard picture mode as Prism ships it: the values the user tuned on the projector (2026-12-24) in place of
 * VAVA's, which were greener, pushed the contrast harder and smoothed motion most. The chip keeps one Standard for
 * every input and stays in the mode when these are written, so once is enough.
 */
public final class StandardPicture {
    /** key, VAVA's value, ours. The colour temperature comes first: the gains belong to Customized (0). */
    private static final Object[][] VALUES = {
        {ImageValues.CLR_TEMP, 2, 0}, {ImageValues.GAIN_R, null, -3}, {ImageValues.GAIN_G, null, -6}, {ImageValues.GAIN_B, null, -13},
        {ImageValues.LUMA, 3, 2}, {ImageValues.LOCAL_CONTRAST, 3, 2}, {ImageValues.MJC, 3, 2},
    };

    public interface Tv {
        Integer get(String key);

        /** True when the value was written. */
        boolean set(String key, int value);
    }

    private StandardPicture() {
    }

    /** All of them, into the mode in use (the resets). */
    public static boolean write(Tv tv) {
        boolean ok = true;
        for (Object[] v : VALUES) ok &= tv.set((String) v[0], (Integer) v[2]);
        return ok;
    }

    /**
     * Once per projector: Standard gets our value wherever it still has VAVA's, a value its owner changed stays. Another
     * mode in use is put back afterwards. False: not done (a value could not be read or written), try at the next start.
     */
    public static boolean first(Tv tv) {
        Integer mode = tv.get(ImageValues.PICTURE_MODE);
        if (mode == null || ImageValues.indexOf(ImageValues.MODES, mode) < 0) return false;
        boolean other = mode != ImageValues.MODE_STANDARD;
        if (other && !tv.set(ImageValues.PICTURE_MODE, ImageValues.MODE_STANDARD)) return false;
        boolean ok = true, gains = false;
        for (Object[] v : VALUES) {
            String key = (String) v[0];
            boolean ours = gains;
            if (v[1] != null) {
                Integer now = tv.get(key);
                ok &= now != null;
                ours = v[1].equals(now);
                if (key.equals(ImageValues.CLR_TEMP)) gains = ours;
            }
            if (ours) ok &= tv.set(key, (Integer) v[2]);
        }
        if (other) ok &= tv.set(ImageValues.PICTURE_MODE, mode);
        return ok;
    }
}
