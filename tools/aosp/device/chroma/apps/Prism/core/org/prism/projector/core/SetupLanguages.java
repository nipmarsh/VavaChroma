package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The language tiles of the setup (plain Java): fixed order, tags the system lacks left out, focus on the current one. */
public final class SetupLanguages {
    /** Tile order. */
    public static final String[] TAGS = {"en-US", "zh-TW", "zh-CN", "de-DE", "fr-FR", "it-IT", "ar-EG", "es-ES", "ja-JP", "pt-PT"};
    public static final int COLUMNS = 5;

    private SetupLanguages() {
    }

    /** {@link #TAGS} in order, minus those not in {@code available} (tag compare ignores case). */
    public static List<String> tiles(List<String> available) {
        List<String> out = new ArrayList<>();
        for (String t : TAGS) {
            for (String a : available) {
                if (a != null && a.equalsIgnoreCase(t)) {
                    out.add(t);
                    break;
                }
            }
        }
        return out;
    }

    /** The tile of the system locale {@code current} (a language tag): exact, else the same language (zh by script/region), else 0. */
    public static int currentIndex(List<String> tiles, String current) {
        if (current == null || tiles.isEmpty()) return 0;
        for (int i = 0; i < tiles.size(); i++) if (tiles.get(i).equalsIgnoreCase(current)) return i;
        Locale c = Locale.forLanguageTag(current);
        String lang = c.getLanguage();
        if ("zh".equals(lang)) {
            boolean trad = "Hant".equalsIgnoreCase(c.getScript()) || "TW".equals(c.getCountry())
                    || "HK".equals(c.getCountry()) || "MO".equals(c.getCountry());
            int i = tiles.indexOf(trad ? "zh-TW" : "zh-CN");
            if (i >= 0) return i;
        }
        for (int i = 0; i < tiles.size(); i++) {
            if (Locale.forLanguageTag(tiles.get(i)).getLanguage().equals(lang)) return i;
        }
        return 0;
    }

    /** OK on a tile: the current one moves on, another changes the language. */
    public static boolean changesLanguage(int tile, int current) {
        return tile != current;
    }

    /** Arrow keys in a grid read in index order: LEFT/RIGHT wrap to the previous/next row, UP/DOWN move a row; -1 = stay. */
    public static int move(int index, int count, int cols, char dir) {
        int n = index;
        switch (dir) {
            case 'L': n = index - 1; break;
            case 'R': n = index + 1; break;
            case 'U': n = index - cols; break;
            case 'D': n = index + cols; break;
            default: return -1;
        }
        return n < 0 || n >= count ? -1 : n;
    }
}
