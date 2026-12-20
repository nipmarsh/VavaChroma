package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.prism.projector.core.OtaPolicy.Verdict.BAD_IMAGE;
import static org.prism.projector.core.OtaPolicy.Verdict.NEWER;
import static org.prism.projector.core.OtaPolicy.Verdict.NOT_NEWER;
import static org.prism.projector.core.OtaPolicy.Verdict.TOO_OLD_TO_UPDATE;

import java.util.List;
import org.junit.Test;

public class OtaPolicyTest {
    /** fixture: version 1.1.0, serial 2, min_serial 1 */
    private static final OtaManifest FIX = OtaManifest.parse(OtaFixtures.JSON);

    private static OtaPolicy.Verdict judge(String key, String raw, int current) {
        return OtaPolicy.judge(OtaManifest.parse(OtaFixtures.with(key, raw)), current);
    }

    /** the fixture with every *-version name and the version itself changed */
    private static OtaManifest version(String v) {
        List<String[]> f = OtaFixtures.fields();
        for (String[] kv : f) {
            if (kv[0].equals("version")) kv[1] = "\"" + v + "\"";
            if (kv[0].equals("system_file")) kv[1] = "\"system-" + v + ".img.gz\"";
            if (kv[0].equals("boot_file")) kv[1] = "\"boot-" + v + ".img.gz\"";
            if (kv[0].equals("apply_file")) kv[1] = "\"ota-apply-" + v + ".bin\"";
        }
        return OtaManifest.parse(OtaFixtures.canonical(f));
    }

    @Test
    public void newerSerialIsNewer() {
        assertEquals(NEWER, OtaPolicy.judge(FIX, 1));
        assertEquals(NEWER, judge("serial", "999999999", 999999998));
    }

    @Test
    public void serialOutsideTheHelpersRangeIsNeverOffered() {
        // final review M9: the helper refuses a serial outside 1..999999999 at stage (after the download): never offer it
        assertEquals(OtaPolicy.SERIAL_MAX, 999_999_999);
        assertEquals(BAD_IMAGE, judge("serial", "1000000000", 2));
        assertEquals(BAD_IMAGE, judge("serial", "2147483647", 2147483646));
        assertEquals(BAD_IMAGE, judge("serial", "0", 0));
    }

    @Test
    public void sameSerialIsNotNewer() {
        assertEquals(NOT_NEWER, OtaPolicy.judge(FIX, 2));
    }

    @Test
    public void olderSerialIsNotNewer() {
        assertEquals(NOT_NEWER, OtaPolicy.judge(FIX, 3));
        assertEquals(NOT_NEWER, OtaPolicy.judge(FIX, Integer.MAX_VALUE));
    }

    @Test
    public void belowMinSerialIsTooOld() {
        assertEquals(TOO_OLD_TO_UPDATE, OtaPolicy.judge(FIX, 0));
        assertEquals(TOO_OLD_TO_UPDATE, judge("min_serial", "2", 1));
        assertEquals(NEWER, judge("min_serial", "0", 0));
    }

    @Test
    public void systemSizeOffByOneIsBad() {
        assertEquals(BAD_IMAGE, judge("system_size", "1887436801", 1));
        assertEquals(BAD_IMAGE, judge("system_size", "1887436799", 1));
        assertEquals(BAD_IMAGE, judge("system_size", "1887436288", 1)); // a 512 multiple, still not the partition
    }

    @Test
    public void bootOver32MiBIsBad() {
        assertEquals(BAD_IMAGE, judge("boot_size", "33554944", 1));
        assertEquals(BAD_IMAGE, judge("boot_size", "33554433", 1));
        assertEquals(NEWER, judge("boot_size", "33554432", 1));
        assertEquals(BAD_IMAGE, judge("boot_size", "0", 1));
        assertEquals(BAD_IMAGE, judge("boot_size", "16777217", 1)); // not a 512 multiple
        assertEquals(NEWER, judge("boot_size", "512", 1));
    }

    @Test
    public void fileNameVersionMismatchIsBad() {
        assertEquals(BAD_IMAGE, judge("system_file", "\"system-1.0.0.img.gz\"", 1));
        assertEquals(BAD_IMAGE, judge("boot_file", "\"boot-1.1.1.img.gz\"", 1));
        assertEquals(BAD_IMAGE, judge("apply_file", "\"ota-apply-1.1.0.img\"", 1));
        assertEquals(BAD_IMAGE, judge("version", "\"1.2.0\"", 1));
        assertEquals(NEWER, OtaPolicy.judge(version("10.20.30"), 1));
    }

    @Test
    public void badVersionIsBad() {
        assertEquals(BAD_IMAGE, OtaPolicy.judge(version("1.1"), 1));
        assertEquals(BAD_IMAGE, OtaPolicy.judge(version("1.1.0-rc1"), 1));
        assertEquals(BAD_IMAGE, OtaPolicy.judge(version("v1.1.0"), 1));
        assertEquals(BAD_IMAGE, OtaPolicy.judge(version("1.1.0 "), 1));
        assertEquals(BAD_IMAGE, OtaPolicy.judge(null, 1));
    }

    @Test
    public void badImageWinsOverSerial() {
        assertEquals(BAD_IMAGE, judge("system_size", "1887436801", 5));
        assertEquals(BAD_IMAGE, judge("system_size", "1887436801", 0));
    }

    @Test
    public void compressedAndApplySizesAreBounded() {
        assertEquals(BAD_IMAGE, judge("system_gz_size", "0", 1));
        assertEquals(NEWER, judge("system_gz_size", "1", 1));
        assertEquals(NEWER, judge("system_gz_size", Long.toString(OtaPolicy.SYSTEM_GZ_MAX), 1));
        assertEquals(BAD_IMAGE, judge("system_gz_size", Long.toString(OtaPolicy.SYSTEM_GZ_MAX + 1), 1));
        assertEquals(BAD_IMAGE, judge("system_gz_size", "9223372036854775807", 1));
        assertEquals(BAD_IMAGE, judge("boot_gz_size", "0", 1));
        assertEquals(NEWER, judge("boot_gz_size", Long.toString(OtaPolicy.BOOT_GZ_MAX), 1));
        assertEquals(BAD_IMAGE, judge("boot_gz_size", Long.toString(OtaPolicy.BOOT_GZ_MAX + 1), 1));
        assertEquals(BAD_IMAGE, judge("apply_size", "0", 1));
        assertEquals(NEWER, judge("apply_size", "1048576", 1));
        assertEquals(BAD_IMAGE, judge("apply_size", "1048577", 1));
        assertEquals(BAD_IMAGE, judge("apply_size", "9223372036854775807", 1));
        assertEquals(1_888_485_376L, OtaPolicy.SYSTEM_GZ_MAX);
        assertEquals(33_619_968L, OtaPolicy.BOOT_GZ_MAX);
    }

    @Test
    public void minSerialAboveSerialIsNeverNewer() {
        for (int cur = 0; cur <= 6; cur++) {
            assertNotNewerOrTooOld(judge("min_serial", "5", cur));
        }
    }

    private static void assertNotNewerOrTooOld(OtaPolicy.Verdict v) {
        if (v == NEWER) throw new AssertionError("NEWER with min_serial > serial");
    }
}
