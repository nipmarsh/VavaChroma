package org.prism.projector.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Settings.Global / Settings.System for the General session tests: a map, with a write log and a failure switch. */
final class GeneralFakeStore implements GeneralStore {
    final Map<String, String> values = new HashMap<>();
    final List<String> writes = new ArrayList<>();
    boolean fail;

    GeneralFakeStore with(String table, String key, String value) {
        values.put(table + "/" + key, value);
        return this;
    }

    String value(String table, String key) {
        return values.get(table + "/" + key);
    }

    boolean has(String table, String key) {
        return values.containsKey(table + "/" + key) && values.get(table + "/" + key) != null;
    }

    @Override
    public String get(String table, String key) {
        return values.get(table + "/" + key);
    }

    @Override
    public boolean put(String table, String key, String value) {
        writes.add(table + "/" + key + "=" + value);
        if (fail) return false;
        values.put(table + "/" + key, value);
        return true;
    }
}
