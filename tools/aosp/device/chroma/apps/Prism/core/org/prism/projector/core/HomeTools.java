package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Prism Home's Tools row (plain Java): Files (Prism's own), Settings and Help always, Store only when one is installed. */
public final class HomeTools {
    public enum Tool { FILES, STORE, SETTINGS, HELP }

    public static final String FILES_PACKAGE = "org.prism.projector";
    public static final String FILES_ACTIVITY = "org.prism.projector.FilesActivity";
    public static final String APTOIDE = "cm.aptoidetv.pt";
    public static final String VAVA_STORE = "cn.zeasn.sunvalley.mtk9669.vstoresubclient";

    private HomeTools() {}

    public static List<Tool> visible(Set<String> installedPkgs) {
        List<Tool> r = new ArrayList<Tool>();
        r.add(Tool.FILES);
        if (storePackage(installedPkgs) != null) r.add(Tool.STORE);
        r.add(Tool.SETTINGS);
        r.add(Tool.HELP);
        return r;
    }

    /** Aptoide TV, else VAVA's store, else null. */
    public static String storePackage(Set<String> installedPkgs) {
        if (installedPkgs.contains(APTOIDE)) return APTOIDE;
        if (installedPkgs.contains(VAVA_STORE)) return VAVA_STORE;
        return null;
    }
}
