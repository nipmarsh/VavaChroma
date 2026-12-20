package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaTrackTest {
    @Test
    public void chips() {
        assertEquals("AC3 5.1", MediaTrack.chip("audio/ac3", 6));
        assertEquals("DTS-HD 7.1", MediaTrack.chip("audio/vnd.dts.hd", 8));
        assertEquals("AAC 2.0", MediaTrack.chip("audio/mp4a-latm", 2));
        assertEquals("E-AC3 5.1", MediaTrack.chip("audio/eac3", 6));
        assertEquals("TrueHD 7.1", MediaTrack.chip("audio/true-hd", 8));
    }

    @Test
    public void codecLabels() {
        assertEquals("AC4", new MediaTrack(1, "en", "audio/ac4", 2, false).codecLabel());
        assertEquals("DTS", new MediaTrack(1, "en", "audio/vnd.dts", 6, false).codecLabel());
        assertEquals("MP3", new MediaTrack(1, "en", "audio/mpeg", 2, false).codecLabel());
        assertEquals("FLAC", new MediaTrack(1, "en", "audio/flac", 2, false).codecLabel());
        assertEquals("Opus", new MediaTrack(1, "en", "audio/opus", 2, false).codecLabel());
        assertEquals("Vorbis", new MediaTrack(1, "en", "audio/vorbis", 2, false).codecLabel());
        assertEquals("AMR-WB", new MediaTrack(1, "en", "audio/amr-wb", 1, false).codecLabel());
    }

    @Test
    public void channelLabels() {
        assertEquals("2.0", new MediaTrack(1, "en", "audio/ac3", 2, false).channelsLabel());
        assertEquals("5.1", new MediaTrack(1, "en", "audio/ac3", 6, false).channelsLabel());
        assertEquals("7.1", new MediaTrack(1, "en", "audio/ac3", 8, false).channelsLabel());
        assertEquals("1 ch", new MediaTrack(1, "en", "audio/ac3", 1, false).channelsLabel());
        assertEquals("4 ch", new MediaTrack(1, "en", "audio/ac3", 4, false).channelsLabel());
    }

    @Test
    public void fields() {
        MediaTrack t = new MediaTrack(7, "fr", "audio/ac3", 6, true);
        assertEquals(7, t.id);
        assertEquals("fr", t.language);
        assertTrue(t.selected);
    }
}
