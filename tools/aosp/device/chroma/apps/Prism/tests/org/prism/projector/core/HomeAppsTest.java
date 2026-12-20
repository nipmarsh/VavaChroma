package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class HomeAppsTest {
    private static HomeApps.Entry app(String pkg, String label) {
        return new HomeApps.Entry(pkg, pkg + ".Main", label, true);
    }

    private static List<String> pkgs(List<HomeApps.Entry> l) {
        List<String> r = new ArrayList<String>();
        for (HomeApps.Entry e : l) r.add(e.pkg);
        return r;
    }

    @Test public void recentFirstThenAtoZ() {
        List<HomeApps.Entry> all = Arrays.asList(app("p.beta", "beta"), app("p.used100", "Zed"),
                app("p.alpha", "Alpha"), app("p.used300", "Yak"));
        Map<String, Long> used = new HashMap<String, Long>();
        used.put("p.used300", 300L);
        used.put("p.used100", 100L);
        assertEquals(Arrays.asList("p.used300", "p.used100", "p.alpha", "p.beta"), pkgs(HomeApps.row(all, used, 8)));
    }

    @Test public void excludedNeverShown() {
        List<HomeApps.Entry> all = new ArrayList<HomeApps.Entry>();
        for (String p : HomeApps.EXCLUDED) all.add(app(p, p));
        all.add(app("p.ok", "Ok"));
        Map<String, Long> used = new HashMap<String, Long>();
        for (String p : HomeApps.EXCLUDED) used.put(p, 999L);
        assertEquals(Arrays.asList("p.ok"), pkgs(HomeApps.row(all, used, 8)));
        assertEquals(Arrays.asList("p.ok"), pkgs(HomeApps.grid(all)));
    }

    /** Prism Files' own launcher entry: Home shows Files as its Tools tile only, never in Apps or All apps. */
    @Test public void prismFilesLauncherEntryNotListed() {
        List<HomeApps.Entry> all = Arrays.asList(
                new HomeApps.Entry(HomeTools.FILES_PACKAGE, HomeTools.FILES_ACTIVITY, "Files", true),
                new HomeApps.Entry("org.prism.projector", "org.prism.projector.MainActivity", "Prism", true),
                app("p.ok", "Ok"));
        assertEquals(Arrays.asList("p.ok"), pkgs(HomeApps.row(all, new HashMap<String, Long>(), 8)));
        assertEquals(Arrays.asList("p.ok"), pkgs(HomeApps.grid(all)));
    }

    @Test public void oneTilePerPackagePrefersLeanback() {
        List<HomeApps.Entry> all = Arrays.asList(new HomeApps.Entry("p.a", "p.a.Phone", "A", false),
                new HomeApps.Entry("p.a", "p.a.Tv", "A", true));
        List<HomeApps.Entry> row = HomeApps.row(all, Collections.<String, Long>emptyMap(), 8);
        assertEquals(1, row.size());
        assertTrue(row.get(0).leanback);
        assertEquals("p.a.Tv", row.get(0).activity);
        List<HomeApps.Entry> rev = Arrays.asList(all.get(1), all.get(0));
        assertTrue(HomeApps.grid(rev).get(0).leanback);
        assertEquals(1, HomeApps.grid(rev).size());
    }

    @Test public void maxCapsRow() {
        List<HomeApps.Entry> all = new ArrayList<HomeApps.Entry>();
        for (int i = 0; i < 12; i++) all.add(app("p.a" + i, "App" + i));
        assertEquals(8, HomeApps.row(all, Collections.<String, Long>emptyMap(), 8).size());
    }

    @Test public void emptyListKeepsAllAppsOnly() {
        assertTrue(HomeApps.row(Collections.<HomeApps.Entry>emptyList(), Collections.<String, Long>emptyMap(), 8)
                .isEmpty());
    }

    @Test public void gridIsAtoZCaseInsensitive() {
        List<HomeApps.Entry> all = Arrays.asList(app("p.c", "charlie"), app("p.b", "Bravo"), app("p.a", "alpha"));
        assertEquals(Arrays.asList("p.a", "p.b", "p.c"), pkgs(HomeApps.grid(all)));
    }
    // keepFocus: the All apps grid rebuilt after an app was installed, removed, updated or disabled.

    @Test public void keepFocusStaysOnSameAppWhenOneIsAddedBefore() {
        List<String> before = Arrays.asList("p.b", "p.c", "p.d");
        List<String> after = Arrays.asList("p.a", "p.b", "p.c", "p.d");
        assertEquals(2, HomeApps.keepFocus(before, 1, after));
    }

    @Test public void keepFocusStaysOnSameAppWhenOneIsRemovedBefore() {
        assertEquals(0, HomeApps.keepFocus(Arrays.asList("p.a", "p.b", "p.c"), 1, Arrays.asList("p.b", "p.c")));
    }

    @Test public void keepFocusGoesToTheSameSlotWhenTheFocusedAppLeft() {
        // p.b removed: the app that slid into its place (p.c) takes the focus
        assertEquals(1, HomeApps.keepFocus(Arrays.asList("p.a", "p.b", "p.c"), 1, Arrays.asList("p.a", "p.c")));
    }

    @Test public void keepFocusGoesToTheNewLastWhenTheFocusedLastAppLeft() {
        assertEquals(1, HomeApps.keepFocus(Arrays.asList("p.a", "p.b", "p.c"), 2, Arrays.asList("p.a", "p.b")));
    }

    @Test public void keepFocusFirstTileWithoutAFocus() {
        assertEquals(0, HomeApps.keepFocus(Collections.<String>emptyList(), -1, Arrays.asList("p.a", "p.b")));
        assertEquals(0, HomeApps.keepFocus(Arrays.asList("p.a"), 5, Arrays.asList("p.a", "p.b")));
    }

    @Test public void keepFocusNoneWhenTheGridIsEmpty() {
        assertEquals(-1, HomeApps.keepFocus(Arrays.asList("p.a"), 0, Collections.<String>emptyList()));
    }
}
