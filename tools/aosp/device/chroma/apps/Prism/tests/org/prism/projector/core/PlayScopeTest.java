package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class PlayScopeTest {
    @Test
    public void folderRoundTrips() {
        PlayScope s = PlayScope.folder("/storage/1234-ABCD/Films");
        assertEquals(s, PlayScope.decode(s.encode()));
    }

    @Test
    public void categoryRoundTripsEvenWithColonInPath() {
        PlayScope s = PlayScope.category("/storage/12:34/x", MediaKinds.Kind.AUDIO);
        assertEquals(s, PlayScope.decode(s.encode()));
    }

    @Test
    public void garbageIsSingle() {
        assertEquals(PlayScope.single(), PlayScope.decode("garbage"));
        assertEquals(PlayScope.single(), PlayScope.decode(null));
        assertEquals(PlayScope.single(), PlayScope.decode("category:NOPE:/x"));
        assertEquals(PlayScope.single(), PlayScope.decode("folder:"));
    }

    @Test
    public void orderFiltersAndSortsByNameIgnoringCase() {
        List<String> in = Arrays.asList("/d/b.mp4", "/d/A.mkv", "/d/c.mp3", "/z/a2.MP4");
        assertEquals(Arrays.asList("/d/A.mkv", "/z/a2.MP4", "/d/b.mp4"), PlayScope.order(in, MediaKinds.Kind.VIDEO));
    }

    @Test
    public void orderWorksOnBareNames() {
        List<String> in = Arrays.asList("b.mp4", "A.mkv", "c.mp3", "a2.MP4");
        assertEquals(Arrays.asList("A.mkv", "a2.MP4", "b.mp4"), PlayScope.order(in, MediaKinds.Kind.VIDEO));
    }

    @Test
    public void indexOf() {
        List<String> o = Arrays.asList("/d/a.mp4", "/d/b.mp4");
        assertEquals(1, PlayScope.indexOf(o, "/d/b.mp4"));
        assertEquals(-1, PlayScope.indexOf(o, "/d/zzz.mp4"));
    }
}
