package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupZonesTest {
    private static final SetupZones.ZoneOffsets OFF = id -> {
        switch (id) {
            case "Asia/Tokyo": case "Asia/Seoul": return 9 * 3600000;
            case "Europe/Paris": case "Europe/Berlin": return 3600000;
            case "America/New_York": return -5 * 3600000;
            default: return 0;
        }
    };
    private static final List<String> IDS = Arrays.asList("Europe/Paris", "Asia/Tokyo", "America/New_York",
            "Asia/Seoul", "Europe/Berlin", "UTC");

    @Test public void groupsSortedByOffset() {
        List<SetupZones.Group> g = SetupZones.groups(IDS, OFF);
        assertEquals(4, g.size());
        assertEquals(-5 * 3600000, g.get(0).offsetMillis);
        assertEquals(0, g.get(1).offsetMillis);
        assertEquals(3600000, g.get(2).offsetMillis);
        assertEquals(9 * 3600000, g.get(3).offsetMillis);
    }

    @Test public void sameOffsetSortedById() {
        List<SetupZones.Group> g = SetupZones.groups(IDS, OFF);
        assertEquals(Arrays.asList("Europe/Berlin", "Europe/Paris"), g.get(2).ids);
        assertEquals(Arrays.asList("Asia/Seoul", "Asia/Tokyo"), g.get(3).ids);
    }

    @Test public void indexOfGroupFindsZone() {
        List<SetupZones.Group> g = SetupZones.groups(IDS, OFF);
        assertEquals(3, SetupZones.indexOfGroup(g, "Asia/Tokyo"));
        assertEquals(0, SetupZones.indexOfGroup(g, "America/New_York"));
    }

    @Test public void unknownZoneIsMinusOne() {
        assertEquals(-1, SetupZones.indexOfGroup(SetupZones.groups(IDS, OFF), "Mars/Base"));
    }

    /** ICU's way round: the canonical id keeps the OLD name (CLDR), the new name is the alias. */
    private static final java.util.function.Function<String, String> ICU = id -> {
        switch (id) {
            case "US/Hawaii": return "Pacific/Honolulu";
            case "Asia/Kolkata": return "Asia/Calcutta";
            case "UTC": return "Etc/UTC";
            default: return id;
        }
    };

    @Test public void choosableKeepsCanonicalRegionZonesAndTheCurrentOne() {
        List<String> ids = Arrays.asList("Europe/Paris", "Europe/Berlin", "US/Hawaii", "Etc/GMT+5", "SystemV/AST4",
                "UTC", "Pacific/Honolulu", "Asia/Calcutta", "Asia/Kolkata");
        List<String> got = SetupZones.choosable(ids, ICU, "Europe/Paris");
        assertEquals(Arrays.asList("Europe/Paris", "Europe/Berlin", "Pacific/Honolulu", "Asia/Calcutta", "Etc/UTC"), got);
    }

    @Test public void choosableAddsACurrentZoneThatIsNotListed() {
        List<String> got = SetupZones.choosable(Arrays.asList("Europe/Paris"), ICU, "Africa/Nowhere");
        assertEquals(Arrays.asList("Europe/Paris", "Etc/UTC", "Africa/Nowhere"), got);
    }

    @Test public void aliasCurrentZoneIsOneRowWithItsCanonicalTwin() {
        List<String> ids = Arrays.asList("Asia/Calcutta", "Asia/Kolkata", "Europe/Paris");
        List<String> got = SetupZones.choosable(ids, ICU, "Asia/Kolkata");
        assertEquals(1, java.util.Collections.frequency(got, "Asia/Calcutta"));
        assertFalse(got.contains("Asia/Kolkata"));
        assertEquals("Asia/Calcutta", SetupZones.rowFor(got, ICU, "Asia/Kolkata"));
    }

    @Test public void utcIsAlwaysOfferedOnce() {
        List<String> got = SetupZones.choosable(Arrays.asList("Europe/Paris", "Etc/UTC", "UTC"), ICU, "Europe/Paris");
        assertEquals(1, java.util.Collections.frequency(got, "Etc/UTC"));
        assertFalse(got.contains("UTC"));
        List<String> cur = SetupZones.choosable(Arrays.asList("Europe/Paris"), ICU, "UTC");
        assertEquals("Etc/UTC", SetupZones.rowFor(cur, ICU, "UTC"));
        assertFalse(cur.contains("UTC"));
    }

    @Test public void rowForListedZoneIsItself() {
        assertEquals("Europe/Paris", SetupZones.rowFor(Arrays.asList("Europe/Paris"), ICU, "Europe/Paris"));
    }
}
