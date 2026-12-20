package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AboutDeviceInfoTest {
    @Test
    public void macIsLowercasePairsWithColons() {
        assertEquals("00:1a:2b:0c:ff:10",
                AboutDeviceInfo.macText(new byte[] {0, 0x1a, 0x2b, 0x0c, (byte) 0xff, 0x10}));
        assertEquals("", AboutDeviceInfo.macText(null));
        assertEquals("", AboutDeviceInfo.macText(new byte[0]));
    }

    @Test
    public void wifiMacTexts() {
        assertEquals("Unavailable", AboutDeviceInfo.wifiMacText(null, 0, "Unavailable", "Randomized"));
        assertEquals("Unavailable", AboutDeviceInfo.wifiMacText("", 1, "Unavailable", "Randomized"));
        assertEquals("Randomized", AboutDeviceInfo.wifiMacText("02:00:00:00:00:00", 1, "Unavailable", "Randomized"));
        assertEquals("02:00:00:00:00:00", AboutDeviceInfo.wifiMacText("02:00:00:00:00:00", 0, "Unavailable", "Randomized"));
        assertEquals("aa:bb:cc:dd:ee:ff", AboutDeviceInfo.wifiMacText("aa:bb:cc:dd:ee:ff", 1, "Unavailable", "Randomized"));
    }
}
