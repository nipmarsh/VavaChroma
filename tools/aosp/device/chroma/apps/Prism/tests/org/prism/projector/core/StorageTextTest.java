package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StorageTextTest {
    @Test public void sizes() {
        assertEquals("0 B", StorageText.size(0));
        assertEquals("1023 B", StorageText.size(1023));
        assertEquals("1.0 KB", StorageText.size(1024));
        assertEquals("1.5 KB", StorageText.size(1536));
        assertEquals("1.5 GB", StorageText.size(1536L << 20));
        assertEquals("1.0 TB", StorageText.size(1L << 40));
        assertEquals("2.5 TB", StorageText.size(5L << 39));
        assertEquals("2048.0 TB", StorageText.size(2048L << 40));
    }
    @Test public void negativeIsZero() {
        assertEquals("0 B", StorageText.size(-5));
    }
    @Test public void roundsToOneDecimalHalfUp() {
        assertEquals("1.9 GB", StorageText.size((1024L * 1024 * 1024 * 195) / 100));       // 1.9499999
        assertEquals("2.0 GB", StorageText.size((1024L * 1024 * 1024 * 195) / 100 + 1));   // 1.9500000
    }
    @Test public void roundingNeverShows1024OfAUnit() {
        assertEquals("1.0 MB", StorageText.size((1024L * 1024) - 1));
        assertEquals("1023.9 KB", StorageText.size(1024L * 1024 - 100));
    }

    @Test public void usedPercent() {
        assertEquals(75, StorageText.usedPercent(25, 100));
        assertEquals(0, StorageText.usedPercent(100, 100));
        assertEquals(100, StorageText.usedPercent(0, 100));
        assertEquals(33, StorageText.usedPercent(2, 3));
    }
    @Test public void usedPercentOddInputs() {
        assertEquals(0, StorageText.usedPercent(10, 0));
        assertEquals(0, StorageText.usedPercent(0, 0));
        assertEquals(0, StorageText.usedPercent(10, -5));
        assertEquals(0, StorageText.usedPercent(200, 100));
        assertEquals(100, StorageText.usedPercent(-5, 100));
    }

    @Test public void volumeNames() {
        assertEquals("1234-ABCD", StorageText.volumeName(null, "1234-ABCD"));
        assertEquals("1234-ABCD", StorageText.volumeName("", "1234-ABCD"));
        assertEquals("1234-ABCD", StorageText.volumeName("   ", "1234-ABCD"));
        assertEquals("STICK", StorageText.volumeName("STICK", "1234-ABCD"));
        assertEquals("STICK", StorageText.volumeName("STICK", null));
        assertEquals("", StorageText.volumeName(null, null));
        assertEquals("", StorageText.volumeName("", ""));
    }
}
