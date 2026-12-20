package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The full time-zone list of the setup, grouped by UTC offset. */
public final class SetupZones {
    public interface ZoneOffsets {
        int offsetMillis(String id);
    }

    public static final class Group {
        public final int offsetMillis;
        public final List<String> ids;

        Group(int offsetMillis, List<String> ids) {
            this.offsetMillis = offsetMillis;
            this.ids = ids;
        }
    }

    private SetupZones() {
    }

    /** Groups sorted by offset; ids inside a group sorted by id. */
    public static List<Group> groups(List<String> ids, ZoneOffsets offsets) {
        Map<Integer, List<String>> by = new TreeMap<>();
        for (String id : ids) {
            int o = offsets.offsetMillis(id);
            List<String> l = by.get(o);
            if (l == null) by.put(o, l = new ArrayList<>());
            l.add(id);
        }
        List<Group> out = new ArrayList<>();
        for (Map.Entry<Integer, List<String>> e : by.entrySet()) {
            Collections.sort(e.getValue());
            out.add(new Group(e.getKey(), e.getValue()));
        }
        return out;
    }

    /** Index of the group holding {@code id}, or -1. */
    public static int indexOfGroup(List<Group> groups, String id) {
        for (int i = 0; i < groups.size(); i++) if (groups.get(i).ids.contains(id)) return i;
        return -1;
    }

    /** The plain "UTC" row the list always offers. */
    public static final String UTC = "Etc/UTC";

    /**
     * The zones the list offers: region ids ("Area/City") that are their own canonical id (no US/Hawaii next to
     * Pacific/Honolulu), no Etc/ or SystemV/ except {@link #UTC}, which is always offered. The zone in force is kept: it is
     * added last only when neither it nor its canonical twin (ICU: Asia/Kolkata is Asia/Calcutta) is in the list.
     */
    public static List<String> choosable(List<String> ids, java.util.function.Function<String, String> canonical,
            String current) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            if (id.indexOf('/') <= 0 || id.startsWith("SystemV/")) continue;
            if (id.startsWith("Etc/") && !id.equals(UTC)) continue;
            if (!id.equals(canonical.apply(id))) continue;
            if (!out.contains(id)) out.add(id);
        }
        if (!out.contains(UTC)) out.add(UTC);
        if (current != null && !out.contains(current) && !out.contains(canonical.apply(current))) out.add(current);
        return out;
    }

    /** The row that shows the zone in force: itself when listed, else its canonical twin when listed, else itself. */
    public static String rowFor(List<String> rows, java.util.function.Function<String, String> canonical, String current) {
        if (current == null || rows.contains(current)) return current;
        String c = canonical.apply(current);
        return c != null && rows.contains(c) ? c : current;
    }
}
