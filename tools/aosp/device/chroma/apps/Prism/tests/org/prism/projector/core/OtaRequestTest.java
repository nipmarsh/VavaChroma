package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class OtaRequestTest {
    @Test
    public void contentIsExactlyTheCommand() {
        for (String c : new String[] {"stage", "apply", "clear"}) {
            assertTrue(c, OtaRequest.valid(c));
            assertArrayEquals(c, (c + "\n").getBytes(StandardCharsets.US_ASCII), OtaRequest.content(c));
        }
        for (String c : new String[] {null, "", "Stage", "stage ", "stage\n", "install", "apply;reboot"}) {
            assertFalse(String.valueOf(c), OtaRequest.valid(c));
            assertNull(String.valueOf(c), OtaRequest.content(c));
        }
    }

    @Test
    public void requestFilesAreNeverDownloadFiles() {
        assertTrue(OtaRequest.isRequestFile("REQUEST"));
        assertTrue(OtaRequest.isRequestFile("REQUEST.tmp"));
        assertFalse(OtaRequest.isRequestFile("READY"));
        assertFalse(OtaRequest.isRequestFile("request"));
        assertFalse(OtaRequest.isRequestFile(null));
    }

    @Test
    public void requestFilesDoNotCountAsDownloaded() throws Exception {
        OtaManifest m = OtaManifest.parse(OtaFixtures.JSON);
        assertFalse(OtaSpace.counts("REQUEST", m, true));
        assertFalse(OtaSpace.counts("REQUEST.tmp", m, true));
    }
}
