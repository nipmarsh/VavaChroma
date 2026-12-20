package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OtaSpaceTest {
    /**
     * fixture: system gz 812,345,678 raw 1,887,436,800; boot gz 9,876,543 raw 16,777,216. Worked by hand:
     * download = 812,345,678 + 9,876,543 + 1,887,436,800 + 16,777,216 = 2,726,436,237
     * rollback = 1,887,436,800 + 33,554,432 = 1,920,991,232
     * need     = 2,726,436,237 + 1,920,991,232 + 524,288,000 = 5,171,715,469
     */
    private static final OtaManifest M = OtaManifest.parse(OtaFixtures.JSON);
    private static final long NEED = 5_171_715_469L;

    @Test
    public void enoughIsZero() {
        assertEquals(0, OtaSpace.missing(NEED, M, 0, 0));
        assertEquals(0, OtaSpace.missing(NEED + 1, M, 0, 0));
        assertEquals(0, OtaSpace.missing(64L << 30, M, 0, 0));
    }

    @Test
    public void missingIsExact() {
        assertEquals(1, OtaSpace.missing(NEED - 1, M, 0, 0));
        assertEquals(NEED, OtaSpace.missing(0, M, 0, 0));
        // 3 GB free: 5,171,715,469 - 3,000,000,000 = 2,171,715,469
        assertEquals(2_171_715_469L, OtaSpace.missing(3_000_000_000L, M, 0, 0));
    }

    @Test
    public void rollbackAlwaysCounted() {
        // free exactly covers the download + margin: the rollback copy (system + 32 MiB) is still missing
        long downloadAndMargin = 2_726_436_237L + 524_288_000L;
        assertEquals(1_887_436_800L + 33_554_432L, OtaSpace.missing(downloadAndMargin, M, 0, 0));
        // an existing rollback copy only offsets its own part, never more than one full copy
        assertEquals(0, OtaSpace.missing(downloadAndMargin, M, 0, 1_920_991_232L));
        assertEquals(0, OtaSpace.missing(downloadAndMargin, M, 0, 10_000_000_000L));
        assertEquals(1_000, OtaSpace.missing(downloadAndMargin, M, 0, 1_920_990_232L));
    }

    @Test
    public void alreadyDownloadedSubtracted() {
        // 500,000,000 bytes of the system gz already in incoming/: 3 GB free now misses 1,671,715,469
        assertEquals(1_671_715_469L, OtaSpace.missing(3_000_000_000L, M, 500_000_000L, 0));
        // never more than the download itself: rollback + margin still needed
        assertEquals(1_920_991_232L + 524_288_000L, OtaSpace.missing(0, M, 50_000_000_000L, 0));
        // negative inputs count as 0
        assertEquals(NEED, OtaSpace.missing(-5, M, -5, -5));
    }

    @Test
    public void marginIs500MiB() {
        assertEquals(500L * 1024 * 1024, OtaSpace.MARGIN);
        assertEquals(32L * 1024 * 1024, OtaSpace.BOOT_MAX);
        assertEquals(1_887_436_800L, OtaSpace.SYSTEM);
        // free = everything but the margin: the margin is what is missing
        assertEquals(OtaSpace.MARGIN, OtaSpace.missing(NEED - OtaSpace.MARGIN, M, 0, 0));
    }

    @Test
    public void onlyKeptFilesCountAsDownloaded() {
        for (String n : new String[] {"ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin",
            "system-1.1.0.img.gz", "boot-1.1.0.img.gz"}) {
            assertTrue(n, OtaSpace.counts(n, M, false));
        }
        assertTrue(OtaSpace.counts("system-1.1.0.img.gz.part", M, true));
        assertTrue(OtaSpace.counts("ota-apply-1.1.0.bin.part", M, true));
        // a .part about to be dropped, temp files, metas, other releases' names, READY
        assertFalse(OtaSpace.counts("system-1.1.0.img.gz.part", M, false));
        for (String n : new String[] {"system.img.tmp", "ota.json.tmp", "system-1.1.0.img.gz.part.meta",
            "system-1.0.0.img.gz", "system-1.0.0.img.gz.part", "READY", null}) {
            assertFalse(String.valueOf(n), OtaSpace.counts(n, M, true));
        }
    }
}
