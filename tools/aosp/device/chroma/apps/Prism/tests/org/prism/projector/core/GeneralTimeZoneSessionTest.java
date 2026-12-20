package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class GeneralTimeZoneSessionTest {
    private final List<String> set = new ArrayList<>();

    private GeneralTimeZoneSession session() {
        return new GeneralTimeZoneSession(id -> set.add(id));
    }

    @Test
    public void vavasList() {
        assertEquals(30, GeneralTimeZoneSession.ZONES.length);
        assertEquals("Pacific/Kwajalein", GeneralTimeZoneSession.ZONES[0]);
        assertEquals("Asia/Hong_Kong", GeneralTimeZoneSession.ZONES[GeneralTimeZoneSession.BEIJING]);
        assertEquals("Pacific/Auckland", GeneralTimeZoneSession.ZONES[29]);
    }

    @Test
    public void openFindsZoneAndSetsNothing() {
        GeneralTimeZoneSession z = session();
        assertEquals(15, z.open("Europe/Paris"));
        assertEquals(-1, session().open("Asia/Kolkata"));
        assertTrue(set.isEmpty());
    }

    @Test
    public void chooseAndUndo() {
        GeneralTimeZoneSession z = session();
        z.open("Asia/Kolkata");
        assertTrue(z.choose(25));
        assertEquals("Asia/Tokyo", set.get(0));
        assertTrue(z.undo());
        assertEquals("Asia/Kolkata", set.get(1));
    }

    @Test
    public void refusesOutsideTheList() {
        GeneralTimeZoneSession z = session();
        z.open("Europe/Paris");
        assertFalse(z.choose(30));
        assertFalse(z.chooseId("Asia/Kolkata"));
        assertTrue(z.chooseId("Europe/Berlin"));
        assertEquals(List.of("Europe/Berlin"), set);
    }

    @Test
    public void undoBeforeOpenSetsNothing() {
        assertFalse(session().undo());
        assertTrue(set.isEmpty());
    }

    @Test
    public void gmtTextAsZoneGetter() {
        String d = "0123456789";
        assertEquals("GMT+08:00", GeneralTimeZoneSession.gmtText("GMT{0}", "+HH:mm", d, 8 * 3600000));
        assertEquals("GMT-09:30", GeneralTimeZoneSession.gmtText("GMT{0}", "-HH:mm", d, -(9 * 3600000 + 30 * 60000)));
        assertEquals("GMT+5:45", GeneralTimeZoneSession.gmtText("GMT{0}", "+H:mm", d, 5 * 3600000 + 45 * 60000));
        assertEquals("GMT+12:00", GeneralTimeZoneSession.gmtText(null, "+HH:mm", d, 12 * 3600000));
        assertEquals("UTC+01:00 x", GeneralTimeZoneSession.gmtText("UTC{0} x", "+HH:mm", d, 3600000));
        assertEquals("GMT+٠٣:٠٠", GeneralTimeZoneSession.gmtText("GMT{0}", "+HH:mm", "٠١٢٣٤٥٦٧٨٩", 3 * 3600000));
    }
}
