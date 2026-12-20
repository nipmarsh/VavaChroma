package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class PersonalizationTimedSessionTest {
    private static class Fake implements PersonalizationTimedSession.Store {
        int index, timeout = PersonalizationTimedSession.DEFAULT_TIMEOUT_MS;
        String enabled, components;
        int stayOn = 7;
        final List<String> log = new ArrayList<>();

        @Override
        public int readIndex() {
            return index;
        }

        @Override
        public int readTimeout() {
            return timeout;
        }

        @Override
        public String readDreamEnabled() {
            return enabled;
        }

        @Override
        public String readDreamComponents() {
            return components;
        }

        @Override
        public boolean writeIndex(int i) {
            log.add("index=" + i);
            index = i;
            return true;
        }

        @Override
        public boolean writeTimeout(int ms) {
            log.add("timeout=" + ms);
            timeout = ms;
            return true;
        }

        @Override
        public boolean applyScreensaver(boolean on) {
            log.add("saver=" + on);
            enabled = on ? "1" : "0";
            components = on ? "x/y" : null;
            return true;
        }

        @Override
        public boolean restoreDream(String e, String c) {
            log.add("dream=" + e + "," + c);
            enabled = e;
            components = c;
            return true;
        }

        @Override
        public boolean keepAwake(boolean timed) {
            boolean armed = timed && "1".equals(enabled) && components != null;
            log.add("stayOn=" + (armed ? 0 : 7));
            stayOn = armed ? 0 : 7;
            return true;
        }
    }

    @Test
    public void valuesMatchVava() {
        assertEquals(5, PersonalizationTimedSession.count());
        int[] ms = {2147483647, 60000, 120000, 300000, 600000};
        int[] min = {0, 1, 2, 5, 10};
        for (int i = 0; i < 5; i++) {
            assertEquals(ms[i], PersonalizationTimedSession.timeMs(i));
            assertEquals(min[i], PersonalizationTimedSession.minutes(i));
        }
        assertEquals(1800000, PersonalizationTimedSession.DEFAULT_TIMEOUT_MS);
    }

    @Test
    public void openReadsClampsAndWritesNothing() {
        Fake f = new Fake();
        f.index = 9;                              // VAVA would crash; we show the last position
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        assertEquals(4, s.open());
        f.index = -3;
        assertEquals(0, s.open());
        assertTrue(f.log.isEmpty());
    }

    @Test
    public void chooseWritesInVavasOrder() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        assertTrue(s.choose(3));
        // Android 13: stay-on goes only after VAVA's three writes armed the dream
        assertEquals(Arrays.asList("index=3", "timeout=300000", "saver=true", "stayOn=0"), f.log);
        assertEquals(3, s.index());
        f.log.clear();
        assertTrue(s.choose(0));
        // Close: never-sleep comes back before anything else
        assertEquals(Arrays.asList("stayOn=7", "index=0", "timeout=2147483647", "saver=false"), f.log);
        assertEquals(7, f.stayOn);
    }

    @Test
    public void chooseClampsTheRequest() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        s.choose(77);
        assertEquals(4, f.index);
        assertEquals(600000, f.timeout);
        s.choose(-1);
        assertEquals(0, f.index);
        assertEquals(2147483647, f.timeout);
    }

    @Test
    public void undoRestoresTheRawValuesReadOnOpen() {
        Fake f = new Fake();
        f.index = 9;                               // raw value outside the range
        f.timeout = 1234;
        f.enabled = "1";
        f.components = "a/b,c/d";
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        assertTrue(s.undo(false));                 // nothing changed: nothing written
        assertTrue(f.log.isEmpty());
        s.choose(2);
        f.log.clear();
        assertTrue(s.undo(false));
        assertEquals(9, f.index);
        assertEquals(1234, f.timeout);
        assertEquals("1", f.enabled);
        assertEquals("a/b,c/d", f.components);
        // raw 9 is not a time (chroma-smc.sh: never), so stay-on stays 7
        assertEquals(Arrays.asList("stayOn=7", "index=9", "timeout=1234", "dream=1,a/b,c/d"), f.log);
        assertEquals(7, f.stayOn);
    }

    @Test
    public void undoWritesOnlyWhatDiffers() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        f.timeout = 60000;                          // only the timeout changed
        assertTrue(s.undo(false));
        assertEquals(Arrays.asList("stayOn=7", "timeout=" + PersonalizationTimedSession.DEFAULT_TIMEOUT_MS), f.log);
    }

    @Test
    public void undoRestoresUnsetDreamKeysAsUnset() {
        Fake f = new Fake();                        // enabled and components unset
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        s.choose(1);
        assertEquals("1", f.enabled);
        assertTrue(s.undo(false));
        assertEquals(null, f.enabled);
        assertEquals(null, f.components);
        assertEquals(0, f.index);
    }

    @Test
    public void forcedUndoWritesEverything() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        assertTrue(s.undo(true));
        assertEquals(Arrays.asList("stayOn=7", "index=0", "timeout=" + PersonalizationTimedSession.DEFAULT_TIMEOUT_MS,
                "dream=null,null"), f.log);
    }

    @Test
    public void undoToATimedChoiceArmsItAgainLast() {
        Fake f = new Fake();
        f.index = 2;
        f.timeout = 120000;
        f.enabled = "1";
        f.components = "a/b";
        f.stayOn = 0;
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        s.choose(0);
        assertEquals(7, f.stayOn);
        f.log.clear();
        assertTrue(s.undo(false));
        assertEquals("stayOn=7", f.log.get(0));
        assertEquals("stayOn=0", f.log.get(f.log.size() - 1));
        assertEquals(0, f.stayOn);
    }

    @Test
    public void timedWithoutAnArmedDreamKeepsTheScreenOn() {
        Fake f = new Fake() {
            @Override
            public boolean applyScreensaver(boolean on) {
                log.add("saver=" + on);
                return true;                          // no dream installed: nothing got enabled
            }
        };
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        s.choose(1);
        assertEquals(7, f.stayOn);
    }

    @Test
    public void onlyOneToFourAreTimed() {
        assertFalse(PersonalizationTimedSession.isTimed(0));
        assertTrue(PersonalizationTimedSession.isTimed(1));
        assertTrue(PersonalizationTimedSession.isTimed(4));
        assertFalse(PersonalizationTimedSession.isTimed(5));
        assertFalse(PersonalizationTimedSession.isTimed(-1));
    }

    @Test
    public void unopenedSessionWritesNothing() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        assertFalse(s.choose(1));
        assertTrue(f.log.isEmpty());
    }

    @Test
    public void refreshReadsTheDisplayWithoutMovingTheUndoBaseline() {
        Fake f = new Fake();
        PersonalizationTimedSession s = new PersonalizationTimedSession(f);
        s.open();
        f.index = 3;
        assertEquals(3, s.refresh());
        assertEquals(0, s.openIndex());
        assertTrue(s.undo(false));
        assertEquals(0, f.index);
    }
}
