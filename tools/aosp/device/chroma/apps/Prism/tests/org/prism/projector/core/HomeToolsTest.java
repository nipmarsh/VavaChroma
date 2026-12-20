package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class HomeToolsTest {
    private static Set<String> set(String... s) {
        return new HashSet<String>(Arrays.asList(s));
    }

    @Test public void nothingInstalled() {
        Set<String> none = Collections.emptySet();
        assertEquals(Arrays.asList(HomeTools.Tool.FILES, HomeTools.Tool.SETTINGS, HomeTools.Tool.HELP), HomeTools.visible(none));
        assertNull(HomeTools.storePackage(none));
    }

    @Test public void filesTarget() {
        assertEquals("org.prism.projector", HomeTools.FILES_PACKAGE);
        assertEquals("org.prism.projector.FilesActivity", HomeTools.FILES_ACTIVITY);
    }

    @Test public void filesAndAptoide() {
        Set<String> s = set("cm.aptoidetv.pt");
        assertEquals(Arrays.asList(HomeTools.Tool.FILES, HomeTools.Tool.STORE, HomeTools.Tool.SETTINGS,
                HomeTools.Tool.HELP), HomeTools.visible(s));
        assertEquals("cm.aptoidetv.pt", HomeTools.storePackage(s));
    }

    @Test public void vavaStoreOnly() {
        Set<String> s = set("cn.zeasn.sunvalley.mtk9669.vstoresubclient");
        assertEquals(Arrays.asList(HomeTools.Tool.FILES, HomeTools.Tool.STORE, HomeTools.Tool.SETTINGS,
                HomeTools.Tool.HELP), HomeTools.visible(s));
        assertEquals("cn.zeasn.sunvalley.mtk9669.vstoresubclient", HomeTools.storePackage(s));
    }

    @Test public void bothStoresGiveAptoide() {
        Set<String> s = set("cm.aptoidetv.pt", "cn.zeasn.sunvalley.mtk9669.vstoresubclient");
        assertEquals("cm.aptoidetv.pt", HomeTools.storePackage(s));
    }
}
