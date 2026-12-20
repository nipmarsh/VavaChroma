package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Prism Home's app rules (plain Java): one tile per package (the Leanback entry wins), our own and VAVA's launcher
 * and settings packages left out, the Apps row ordered by last use (newest first) then A to Z by label, the "All apps"
 * grid A to Z.
 */
public final class HomeApps {
    /** One launchable app. */
    public static final class Entry {
        public final String pkg;
        public final String activity;
        public final String label;
        public final boolean leanback;

        public Entry(String pkg, String activity, String label, boolean leanback) {
            this.pkg = pkg;
            this.activity = activity;
            this.label = label;
            this.leanback = leanback;
        }
    }

    /** Never listed: our own apps, VAVA's launchers and settings, the stock setup and settings screens. */
    public static final Set<String> EXCLUDED = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "org.prism.projector", "org.vavachroma.toolbox", "org.chroma.vavalauncherfix",
            "com.fengmi.tvinput", "com.spocky.projengmenu", "com.mediatek.wwtv.tvcenter", "com.android.tv.settings",
            "com.android.settings", "com.appo.launcher6", "com.google.android.tvsetup", "com.smc.gf.setting")));

    private static final Comparator<Entry> BY_LABEL = new Comparator<Entry>() {
        @Override public int compare(Entry a, Entry b) {
            return String.CASE_INSENSITIVE_ORDER.compare(a.label, b.label);
        }
    };

    private HomeApps() {}

    /** The Apps row: used apps newest first, then the others A to Z, at most {@code max}. */
    public static List<Entry> row(List<Entry> all, final Map<String, Long> lastUsedMs, int max) {
        List<Entry> used = new ArrayList<Entry>();
        List<Entry> unused = new ArrayList<Entry>();
        for (Entry e : unique(all)) {
            Long t = lastUsedMs.get(e.pkg);
            if (t != null && t.longValue() > 0) used.add(e);
            else unused.add(e);
        }
        Collections.sort(used, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                int c = Long.compare(lastUsedMs.get(b.pkg).longValue(), lastUsedMs.get(a.pkg).longValue());
                return c != 0 ? c : BY_LABEL.compare(a, b);
            }
        });
        Collections.sort(unused, BY_LABEL);
        List<Entry> r = new ArrayList<Entry>(used);
        r.addAll(unused);
        return r.size() > max ? new ArrayList<Entry>(r.subList(0, Math.max(0, max))) : r;
    }

    /** The "All apps" grid: every listed app, A to Z. */
    public static List<Entry> grid(List<Entry> all) {
        List<Entry> r = unique(all);
        Collections.sort(r, BY_LABEL);
        return r;
    }

    /**
     * The tile to focus after the "All apps" grid was rebuilt (an app installed, removed, updated or disabled while it
     * is open): the same app (by package) when it is still listed, else the same slot (the app that slid into its
     * place, or the new last one), else the first tile; -1 when the grid is empty. {@code focused} is the index into
     * {@code before}, -1 when no tile had the focus.
     */
    public static int keepFocus(List<String> before, int focused, List<String> after) {
        if (after.isEmpty()) return -1;
        if (focused < 0 || focused >= before.size()) return 0;
        int same = after.indexOf(before.get(focused));
        return same >= 0 ? same : Math.min(focused, after.size() - 1);
    }

    private static List<Entry> unique(List<Entry> all) {
        Map<String, Entry> byPkg = new LinkedHashMap<String, Entry>();
        for (Entry e : all) {
            if (EXCLUDED.contains(e.pkg)) continue;
            Entry old = byPkg.get(e.pkg);
            if (old == null || (e.leanback && !old.leanback)) byPkg.put(e.pkg, e);
        }
        return new ArrayList<Entry>(byPkg.values());
    }
}
