package org.prism.projector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaDeleteGateTest {
    @Test public void secondDeleteOfTheSameFileWhileRunningIsIgnored() {
        MediaDeleteGate g = new MediaDeleteGate();
        assertTrue(g.begin("/storage/A/x.jpg"));
        assertFalse(g.begin("/storage/A/x.jpg"));
    }

    @Test public void otherFileWhileRunningIsAlsoIgnored() {
        MediaDeleteGate g = new MediaDeleteGate();
        assertTrue(g.begin("/storage/A/x.jpg"));
        assertFalse(g.begin("/storage/A/y.jpg"));
    }

    @Test public void allowedAgainAfterTheResult() {
        MediaDeleteGate g = new MediaDeleteGate();
        assertTrue(g.begin("/storage/A/x.jpg"));
        g.end();
        assertTrue(g.begin("/storage/A/y.jpg"));
    }
}
