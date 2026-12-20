package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class SubtitlesTest {
    private static final String SRT = "1\r\n00:00:01,000 --> 00:00:02,000\r\nHello <i>there</i>\r\n\r\n"
            + "2\r\n00:00:03,500 --> 00:00:05,000\r\nSecond\r\nline\r\n";

    @Test
    public void srtCues() {
        List<SubtitleCue> c = Subtitles.parse(SRT, "srt", 25f);
        assertEquals(2, c.size());
        assertEquals(1000, c.get(0).startMs);
        assertEquals(2000, c.get(0).endMs);
        assertEquals("Hello there", Subtitles.at(c, 1500, 0));
        assertEquals("Second\nline", Subtitles.at(c, 4000, 0));
    }

    @Test
    public void srtDelay() {
        List<SubtitleCue> c = Subtitles.parse(SRT, "srt", 25f);
        assertEquals("Hello there", Subtitles.at(c, 2500, 1000));
        assertEquals("", Subtitles.at(c, 1500, 1000));
    }

    @Test
    public void noCueIsEmptyString() {
        List<SubtitleCue> c = Subtitles.parse(SRT, "srt", 25f);
        assertEquals("", Subtitles.at(c, 2500, 0));
        assertEquals("", Subtitles.at(c, 2000, 0));
        assertEquals("", Subtitles.at(null, 2500, 0));
    }

    @Test
    public void assStripsOverridesAndKeepsCommasInText() {
        String ass = "[Script Info]\nTitle: x\n\n[Events]\n"
                + "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\i1}Hi\\NThere, you\n";
        List<SubtitleCue> c = Subtitles.parse(ass, "ass", 25f);
        assertEquals(1, c.size());
        assertEquals(1000, c.get(0).startMs);
        assertEquals(2000, c.get(0).endMs);
        assertEquals("Hi\nThere, you", c.get(0).text);
    }

    @Test
    public void assWithoutFormatLineUsesDefaultColumns() {
        String ass = "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\i1}Hi\\NThere";
        assertEquals("Hi\nThere", Subtitles.parse(ass, "ssa", 25f).get(0).text);
    }

    @Test
    public void samiSync() {
        List<SubtitleCue> c = Subtitles.parse("<SAMI><BODY><SYNC Start=1000><P>Hi", "smi", 25f);
        assertEquals(1, c.size());
        assertEquals(1000, c.get(0).startMs);
        assertEquals("Hi", c.get(0).text);
    }

    @Test
    public void samiEndsAtNextSyncAndBlankSyncClears() {
        String s = "<SYNC Start=1000><P Class=EN>One<br>two\n<SYNC Start=2000><P Class=EN>&nbsp;\n<SYNC Start=3000><P>Three";
        List<SubtitleCue> c = Subtitles.parse(s, "smi", 25f);
        assertEquals(2, c.size());
        assertEquals(2000, c.get(0).endMs);
        assertEquals("One\ntwo", c.get(0).text);
        assertEquals("Three", c.get(1).text);
    }

    @Test
    public void microDvdUsesFps() {
        List<SubtitleCue> c = Subtitles.parse("{25}{50}Hi|there", "sub", 25f);
        assertEquals(1, c.size());
        assertEquals(1000, c.get(0).startMs);
        assertEquals(2000, c.get(0).endMs);
        assertEquals("Hi\nthere", c.get(0).text);
    }

    @Test
    public void microDvdFirstLineGivesFps() {
        List<SubtitleCue> c = Subtitles.parse("{1}{1}20\n{40}{60}Hi", "sub", 25f);
        assertEquals(1, c.size());
        assertEquals(2000, c.get(0).startMs);
        assertEquals(3000, c.get(0).endMs);
    }

    @Test
    public void emptyAndUnknown() {
        assertTrue(Subtitles.parse("", "srt", 25f).isEmpty());
        assertTrue(Subtitles.parse(null, "srt", 25f).isEmpty());
        assertTrue(Subtitles.parse("junk", "xyz", 25f).isEmpty());
    }
}
