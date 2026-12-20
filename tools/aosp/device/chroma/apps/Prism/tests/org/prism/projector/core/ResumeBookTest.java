package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ResumeBookTest {
    private static final String K = "/storage/x/a.mp4";

    @Test
    public void tooEarlyIsIgnored() {
        ResumeBook b = new ResumeBook();
        b.put(K, 1999, 60000);
        assertEquals(0, b.get(K));
    }

    @Test
    public void middleIsStored() {
        ResumeBook b = new ResumeBook();
        b.put(K, 30000, 60000);
        assertEquals(30000, b.get(K));
    }

    @Test
    public void nearEndRemoves() {
        ResumeBook b = new ResumeBook();
        b.put(K, 30000, 60000);
        b.put(K, 55000, 60000);
        assertEquals(0, b.get(K));
    }

    @Test
    public void unknownDurationNotSaved() {
        ResumeBook b = new ResumeBook();
        b.put(K, 30000, 0);
        assertEquals(0, b.get(K));
    }

    @Test
    public void keepsNewest200() {
        ResumeBook b = new ResumeBook();
        for (int i = 0; i <= 200; i++) b.put("/k" + i, 30000, 600000);
        assertEquals(0, b.get("/k0"));
        assertEquals(30000, b.get("/k1"));
        assertEquals(30000, b.get("/k200"));
        assertEquals(200, b.size());
    }

    @Test
    public void updatingMakesNewest() {
        ResumeBook b = new ResumeBook();
        for (int i = 0; i < 200; i++) b.put("/k" + i, 30000, 600000);
        b.put("/k0", 40000, 600000);
        b.put("/new", 30000, 600000);
        assertEquals(40000, b.get("/k0"));
        assertEquals(0, b.get("/k1"));
    }

    @Test
    public void saveLoadRoundTripsAwkwardPaths() {
        ResumeBook b = new ResumeBook();
        String odd = "/storage/x/a|b=c\nd 中文.mp4";
        b.put(odd, 12345, 600000);
        b.put(K, 23456, 600000);
        ResumeBook r = ResumeBook.load(b.save());
        assertEquals(12345, r.get(odd));
        assertEquals(23456, r.get(K));
    }

    @Test
    public void savedBookHasNoNewlinesAndRoundTrips() {
        ResumeBook b = new ResumeBook();
        b.put("/storage/emulated/0/Movies/a b.mp4", 12345, 600000);
        b.put(K, 23456, 600000);
        String s = b.save();
        assertEquals(-1, s.indexOf('\n'));
        ResumeBook r = ResumeBook.load(s);
        assertEquals(2, r.size());
        assertEquals(12345, r.get("/storage/emulated/0/Movies/a b.mp4"));
        assertEquals(23456, r.get(K));
    }

    @Test
    public void oldNewlineBookStillLoads() {
        // the earlier format, as the prefs file gave it back: newline-separated, with indentation after the last one
        String old = "%2Fstorage%2Femulated%2F0%2FMovies%2Fh264-1080p.mp4|22828\n%2Fk|30000\n    ";
        ResumeBook r = ResumeBook.load(old);
        assertEquals(2, r.size());
        assertEquals(22828, r.get("/storage/emulated/0/Movies/h264-1080p.mp4"));
        assertEquals(30000, r.get("/k"));
    }

    @Test
    public void corruptLoadIsEmpty() {
        assertEquals(0, ResumeBook.load("%%%").size());
        assertEquals(0, ResumeBook.load(null).size());
        assertEquals(0, ResumeBook.load("a|notanumber").size());
    }

    @Test
    public void removeDeletes() {
        ResumeBook b = new ResumeBook();
        b.put(K, 30000, 60000);
        b.remove(K);
        assertEquals(0, b.get(K));
    }
}
