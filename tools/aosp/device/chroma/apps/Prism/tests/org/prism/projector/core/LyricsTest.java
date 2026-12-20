package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class LyricsTest {
    @Test public void severalStampsMakeSeveralLines() {
        Lyrics l = Lyrics.parse("[00:01.00][00:03.00]a");
        assertEquals(2, l.lines().size());
        assertEquals(1000, l.lines().get(0).ms);
        assertEquals(3000, l.lines().get(1).ms);
        assertEquals("a", l.lines().get(1).text);
    }

    @Test public void offsetShiftsEarlier() {
        Lyrics l = Lyrics.parse("[offset:500]\n[00:02.00]x");
        assertEquals(1500, l.lines().get(0).ms);
    }

    @Test public void tagIsNotALine() {
        assertEquals(1, Lyrics.parse("[ar:x]\n[ti:t]\n[al:a]\n[by:b]\n[00:01.00]y").lines().size());
    }

    @Test public void indexBeforeFirstIsMinusOne() {
        Lyrics l = Lyrics.parse("[00:01.00]a\n[00:03.00]b");
        assertEquals(-1, l.indexAt(0));
        assertEquals(0, l.indexAt(1000));
        assertEquals(0, l.indexAt(2999));
        assertEquals(1, l.indexAt(3000));
    }

    @Test public void sweepIsHalfMidway() {
        Lyrics l = Lyrics.parse("[00:01.00]a\n[00:03.00]b");
        assertEquals(0.5f, l.sweep(2000), 0.001f);
        assertEquals(0f, l.sweep(500), 0.001f);
    }

    @Test public void threeDigitStamp() {
        assertEquals(1250, Lyrics.parse("[00:01.250]a").lines().get(0).ms);
        assertEquals(1500, Lyrics.parse("[00:01.5]a").lines().get(0).ms);
        assertEquals(61000, Lyrics.parse("[01:01]a").lines().get(0).ms);
    }

    @Test public void emptyTextBecomesDots() {
        assertEquals("......", Lyrics.parse("[00:01.00]").lines().get(0).text);
    }

    @Test public void sortedByTime() {
        Lyrics l = Lyrics.parse("[00:05.00]b\n[00:01.00]a\r\n[00:03.00]c");
        assertEquals("a", l.lines().get(0).text);
        assertEquals("c", l.lines().get(1).text);
        assertEquals("b", l.lines().get(2).text);
    }

    @Test public void plainTextHasNoLines() {
        assertEquals(0, Lyrics.parse("just words\n").lines().size());
        assertEquals(-1, Lyrics.parse("").indexAt(5000));
    }

    @Test public void bomIsIgnored() {
        Lyrics l = Lyrics.parse("\uFEFF[00:01.00]a");
        assertEquals(1, l.lines().size());
        assertEquals(1000, l.lines().get(0).ms);
    }

    @Test public void negativeOffsetShiftsLater() {
        assertEquals(2500, Lyrics.parse("[offset:-500]\n[00:02.00]x").lines().get(0).ms);
    }

    @Test public void offsetClampsToZero() {
        assertEquals(0, Lyrics.parse("[offset:5000]\n[00:02.00]x").lines().get(0).ms);
    }

    @Test public void unknownTagMidLineIsSkipped() {
        Lyrics l = Lyrics.parse("[00:01.00][zz:q]a");
        assertEquals(1, l.lines().size());
        assertEquals("a", l.lines().get(0).text);
    }

    @Test public void lastLineSweepIsZero() {
        Lyrics l = Lyrics.parse("[00:01.00]a\n[00:03.00]b");
        assertEquals(1, l.indexAt(99000));
        assertEquals(0f, l.sweep(99000), 0.0001f);
    }

    @Test public void equalTimesDoNotDivideByZero() {
        Lyrics l = Lyrics.parse("[00:01.00]a\n[00:01.00]b\n[00:02.00]c");
        assertEquals(1, l.indexAt(1000));
        assertEquals(0f, l.sweep(1000), 0.0001f);
    }
}
