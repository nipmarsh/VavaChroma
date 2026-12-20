package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class CopyCheckTest {
    private static Set<String> s(String... n) { return new HashSet<>(java.util.Arrays.asList(n)); }

    @Test public void fileIntoOwnFolderIsSamePath() {
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/f.txt", false, "/m/a", s("f.txt")));
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/f.txt", false, "/m/a/", s("f.txt")));
    }
    @Test public void dirIntoItselfOrBelowIsInsideSource() {
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a", true, "/a/b", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a", true, "/a", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a/", true, "/a/b/c/", s()));
    }
    @Test public void siblingWithSamePrefixIsOk() {
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/a", true, "/ab", s()));
    }
    @Test public void presentNameClashes() {
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/m/a/f.txt", false, "/m/b", s("f.txt")));
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/m/a/F.txt", false, "/m/b", s("f.txt")));
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/m/a/f.txt", false, "/m/b", s("F.TXT")));
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/m/a/f.txt", false, "/m/b", null));
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/m/a/f.txt", false, "/m/b", Collections.<String>emptySet()));
    }
    @Test public void dirIntoOwnParentIsSamePath() {
        // The destination would be the folder itself: a Replace would copy every file onto itself.
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/dir", true, "/m/a", s("dir")));
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/dir", true, "/m/a", s()));
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/dir/", true, "/m/a/", null));
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/m/a/Dir", true, "/M/A", s("dir")));
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/m/a/dir", true, "/m/b", s("DIR")));
    }
    /** Copy and cut both go through check() (FilesActivity.paste and FileCopyService): the destination folder holds the source. */
    @Test public void destinationHoldingTheSourceIsRefused() {
        // "/x/A/A" into "/x": the destination "/x/A" is the source's parent; a merge would write over the source tree
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/x/A/A", true, "/x", s("A")));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/x/A/A", true, "/x", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/x/a/A", true, "/X", s("a")));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/x/A/b/A", true, "/x", s("A")));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/x/A/A", false, "/x", s("A")));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/storage/emulated/0/Download/tfix/A/A", true,
                "/storage/emulated/0/Download/tfix/", s("A")));
        // a similar name only: "/x/A" does not hold "/x/AB/A"
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/x/AB/A", true, "/x", s("A")));
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/x/AB/A", true, "/x", s()));
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/x/A/B", true, "/x", s("A")));
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/y/A/A", true, "/x", s("A")));
    }

    @Test public void sameDestinationRefusesAFolderHoldingTheSource() {
        assertTrue(CopyCheck.sameDestination("/x/A/A", "/x", "A"));
        assertTrue(CopyCheck.sameDestination("/x/a/b/A", "/X", "A"));
        assertFalse(CopyCheck.sameDestination("/x/AB/A", "/x", "A"));
        assertFalse(CopyCheck.sameDestination("/y/A/A", "/x", "A"));
    }

    @Test public void sameDestinationComparesCanonicalPathsIgnoringCase() {
        assertTrue(CopyCheck.sameDestination("/m/a/f.txt", "/m/a", "f.txt"));
        assertTrue(CopyCheck.sameDestination("/m/a/F.txt", "/M/a/", "f.TXT"));
        assertFalse(CopyCheck.sameDestination("/m/a/f.txt", "/m/b", "f.txt"));
        assertFalse(CopyCheck.sameDestination("/m/a/f.txt", "/m/a", "g.txt"));
        assertTrue(CopyCheck.sameDestination(null, "/m/a", "f.txt"));
        assertTrue(CopyCheck.sameDestination("/m/a/../a/f", "/m/a", "f"));
    }
    @Test public void trailingSlashOnSourceIsIgnored() {
        assertEquals(CopyCheck.Result.CLASH, CopyCheck.check("/m/a/dir/", true, "/m/b/", s("dir")));
    }
    @Test public void dotDotPathsAreRejectedAsInsideSource() {
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a/../b", true, "/c", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a/b", true, "/a/x/../b2", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a/f", false, "/c/..", s()));
    }
    @Test public void doubleSlashIsNotCanonical() {
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/a//b", false, "/c", s()));
    }

    @Test public void sameVolumeInternal() {
        assertTrue(CopyCheck.sameVolume("/storage/emulated/0/x", "/storage/emulated/0/y"));
        assertFalse(CopyCheck.sameVolume("/storage/emulated/0/x", "/storage/emulated/10/y"));
    }
    @Test public void sameVolumeUsb() {
        assertFalse(CopyCheck.sameVolume("/storage/emulated/0/x", "/storage/1234-ABCD/y"));
        assertTrue(CopyCheck.sameVolume("/storage/1234-ABCD/x", "/storage/1234-ABCD/dir/y"));
        assertTrue(CopyCheck.sameVolume("/storage/1234-ABCD", "/storage/1234-ABCD/"));
        assertFalse(CopyCheck.sameVolume("/storage/1234-ABCD/x", "/storage/5678-EF01/y"));
    }
    @Test public void sameVolumeOutsideStorageIsFalse() {
        assertFalse(CopyCheck.sameVolume("/sdcard/x", "/sdcard/y"));
        assertFalse(CopyCheck.sameVolume("/data/a", "/data/b"));
        assertFalse(CopyCheck.sameVolume("/storage", "/storage"));
        assertFalse(CopyCheck.sameVolume("/storage/emulated", "/storage/emulated"));
        assertFalse(CopyCheck.sameVolume(null, "/storage/emulated/0/y"));
    }

    @Test public void androidFolderIsNotDeletable() {
        assertFalse(CopyCheck.deletable("/storage/emulated/0/Android"));
        assertFalse(CopyCheck.deletable("/storage/emulated/0/Android/"));
        assertFalse(CopyCheck.deletable("/storage/emulated/0/android"));
        assertTrue(CopyCheck.deletable("/storage/emulated/0/Android/x"));
        assertTrue(CopyCheck.deletable("/storage/emulated/0/Androids"));
        assertTrue(CopyCheck.deletable("/storage/emulated/0/Music/Android"));
    }
    @Test public void volumeRootsAreNotDeletable() {
        assertFalse(CopyCheck.deletable("/storage"));
        assertFalse(CopyCheck.deletable("/storage/"));
        assertFalse(CopyCheck.deletable("/storage/emulated"));
        assertFalse(CopyCheck.deletable("/storage/emulated/0"));
        assertFalse(CopyCheck.deletable("/storage/emulated/0/"));
        assertFalse(CopyCheck.deletable("/storage/1234-ABCD"));
        assertFalse(CopyCheck.deletable("/storage/1234-ABCD/"));
        assertFalse(CopyCheck.deletable("/"));
        assertFalse(CopyCheck.deletable(""));
        assertFalse(CopyCheck.deletable(null));
    }
    @Test public void usbAndOrdinaryFoldersAreDeletable() {
        assertTrue(CopyCheck.deletable("/storage/1234-ABCD/Movies"));
        assertTrue(CopyCheck.deletable("/storage/1234-ABCD/Android"));
        assertTrue(CopyCheck.deletable("/storage/emulated/0/DCIM/a.jpg"));
    }
    @Test public void notCanonicalPathsAreNotDeletable() {
        assertFalse(CopyCheck.deletable("/storage/emulated/0/DCIM/../Android"));
        assertFalse(CopyCheck.deletable("/storage/emulated/0/x/.."));
    }

    @Test public void caseInsensitiveInsideSourceAndSamePath() {
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/usb/A", true, "/usb/a/b", s()));
        assertEquals(CopyCheck.Result.INSIDE_SOURCE, CopyCheck.check("/usb/a", true, "/USB/A", s()));
        assertEquals(CopyCheck.Result.SAME_PATH, CopyCheck.check("/usb/Dir/f.txt", false, "/usb/dir", s()));
        assertEquals(CopyCheck.Result.OK, CopyCheck.check("/usb/a", true, "/usb/AB", s()));
    }
    @Test public void deleteAllowListRefusesAliasesAndSystemPaths() {
        String[] no = {"/sdcard", "/sdcard/", "/sdcard/Android", "/sdcard/DCIM/a.jpg", "/data", "/data/media/0",
            "/data/media/0/DCIM", "/system", "/system/app", "/mnt/sdcard/x", "/storage/self", "/storage/self/primary",
            "/storage/self/primary/Android", "/storage/self/primary/DCIM/a.jpg", 
            "/storage/emulated/0/Android/", "/storage/emulated/10/ANDROID", "/storage/emulated/x", "/storage/emulated"};
        for (String p : no) assertFalse(p, CopyCheck.deletable(p));
    }
    @Test public void deleteAllowListAcceptsRealContent() {
        assertTrue(CopyCheck.deletable("/storage/emulated/0/Music"));
        assertTrue(CopyCheck.deletable("/storage/emulated/10/Android/data"));
        assertTrue(CopyCheck.deletable("/storage/1234-ABCD/x"));
        assertTrue(CopyCheck.deletable("/storage/1234-ABCD/Android/obb"));
    }

    @Test public void fitsCountsBytesPlusOneBlockPerFile() {
        assertTrue(CopyCheck.fits(0, 0, 0));
        assertTrue(CopyCheck.fits(1000, 1, 1000 + 4096));
        assertFalse(CopyCheck.fits(1000, 1, 1000 + 4095));
        assertTrue(CopyCheck.fits(10L << 30, 3, (10L << 30) + 3 * 4096));
        assertFalse(CopyCheck.fits(10L << 30, 3, (10L << 30) + 3 * 4096 - 1));
    }
    @Test public void fitsRefusesUnknownOrNegativeFree() {
        assertFalse(CopyCheck.fits(1, 1, -1));
        assertFalse(CopyCheck.fits(1, 0, 0));
        assertTrue(CopyCheck.fits(-5, 0, 0));
    }
    @Test public void fitsDoesNotOverflow() {
        assertFalse(CopyCheck.fits(Long.MAX_VALUE, 1000, Long.MAX_VALUE - 1));
        assertFalse(CopyCheck.fits(Long.MAX_VALUE - 10, Integer.MAX_VALUE, Long.MAX_VALUE));
    }
    @Test public void partNameCarriesTheJobToken() {
        assertEquals(".f.txt.0123456789abcdef.prism-part", CopyCheck.partName("f.txt", "0123456789abcdef"));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 240; i++) b.append('x');
        String longName = CopyCheck.partName(b.toString(), "0123456789abcdef");
        assertTrue(longName.length() < 255);
        assertTrue(CopyCheck.isJobPart(longName));
    }
    @Test public void onlyTokenPartsAreJobParts() {
        assertTrue(CopyCheck.isJobPart(".f.txt.0123456789abcdef.prism-part"));
        assertTrue(CopyCheck.isJobPart(CopyCheck.partName("a b.mkv", "00000000ffffffff")));
        assertFalse(CopyCheck.isJobPart(".f.txt.prism-part"));            // a user's own name, no token
        assertFalse(CopyCheck.isJobPart("f.txt.0123456789abcdef.prism-part")); // not hidden
        assertFalse(CopyCheck.isJobPart(".f.txt.0123456789ABCDEF.prism-part")); // token is lower-case hex
        assertFalse(CopyCheck.isJobPart(".f.txt.0123456789abcde.prism-part"));  // 15 digits
        assertFalse(CopyCheck.isJobPart("..0123456789abcdef.prism-part"));      // no name
        assertFalse(CopyCheck.isJobPart(null));
    }
}
