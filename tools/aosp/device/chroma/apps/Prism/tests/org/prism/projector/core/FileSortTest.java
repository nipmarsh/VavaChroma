package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class FileSortTest {
    private static FileEntry f(String name, long size, long mod) {
        return new FileEntry("/d/" + name, name, false, size, mod);
    }
    private static FileEntry d(String name, long mod) {
        return new FileEntry("/d/" + name, name, true, 0, mod);
    }
    private static String names(List<FileEntry> l) {
        StringBuilder b = new StringBuilder();
        for (FileEntry e : l) b.append(b.length() == 0 ? "" : ",").append(e.name);
        return b.toString();
    }

    @Test public void foldersFirstForEveryOrder() {
        List<FileEntry> in = Arrays.asList(f("a.txt", 5, 5), d("zeta", 1), f("b.mp4", 9, 9), d("alpha", 2));
        for (FileSort.By by : FileSort.By.values()) {
            List<FileEntry> o = FileSort.sort(in, by);
            assertEquals(by.name(), true, o.get(0).dir);
            assertEquals(by.name(), true, o.get(1).dir);
            assertEquals(by.name(), false, o.get(2).dir);
        }
    }

    @Test public void foldersByNameForSizeAndType() {
        List<FileEntry> in = Arrays.asList(d("zeta", 1), d("alpha", 2));
        assertEquals("alpha,zeta", names(FileSort.sort(in, FileSort.By.SIZE)));
        assertEquals("alpha,zeta", names(FileSort.sort(in, FileSort.By.TYPE)));
        assertEquals("alpha,zeta", names(FileSort.sort(in, FileSort.By.NAME)));
    }

    @Test public void dateIsNewestFirst() {
        List<FileEntry> in = Arrays.asList(f("old", 1, 100), f("new", 1, 300), f("mid", 1, 200));
        assertEquals("new,mid,old", names(FileSort.sort(in, FileSort.By.DATE)));
    }

    @Test public void sizeIsLargestFirst() {
        List<FileEntry> in = Arrays.asList(f("s", 1, 1), f("l", 30, 1), f("m", 20, 1));
        assertEquals("l,m,s", names(FileSort.sort(in, FileSort.By.SIZE)));
    }

    @Test public void nameIsCaseInsensitive() {
        List<FileEntry> in = Arrays.asList(f("b", 1, 1), f("A", 1, 1), f("c", 1, 1));
        assertEquals("A,b,c", names(FileSort.sort(in, FileSort.By.NAME)));
    }

    @Test public void namesDifferingOnlyByCaseAreStable() {
        List<FileEntry> a = Arrays.asList(f("a.txt", 1, 1), f("A.txt", 1, 1));
        List<FileEntry> b = Arrays.asList(f("A.txt", 1, 1), f("a.txt", 1, 1));
        assertEquals("A.txt,a.txt", names(FileSort.sort(a, FileSort.By.NAME)));
        assertEquals("A.txt,a.txt", names(FileSort.sort(b, FileSort.By.NAME)));
    }

    @Test public void typeSortsByKindThenName() {
        List<FileEntry> in = Arrays.asList(f("z.apk", 1, 1), f("b.mp3", 1, 1), f("a.mp4", 1, 1),
            f("c.jpg", 1, 1), f("a.mp3", 1, 1), f("n.txt", 1, 1), f("x.bin", 1, 1));
        // Kind order: VIDEO, AUDIO, IMAGE, DOCUMENT, APK, OTHER
        assertEquals("a.mp4,a.mp3,b.mp3,c.jpg,n.txt,z.apk,x.bin", names(FileSort.sort(in, FileSort.By.TYPE)));
    }

    @Test public void equalKeysTieByPath() {
        FileEntry x = new FileEntry("/b/f", "f", false, 5, 7);
        FileEntry y = new FileEntry("/a/f", "f", false, 5, 7);
        for (FileSort.By by : FileSort.By.values()) {
            List<FileEntry> o = FileSort.sort(Arrays.asList(x, y), by);
            assertSame(by.name(), y, o.get(0));
            assertSame(by.name(), x, o.get(1));
        }
    }

    @Test public void hiddenNamesAreDropped() {
        List<FileEntry> in = Arrays.asList(f(".hidden", 1, 1), f("shown", 1, 1), d(".cache", 1));
        assertEquals("shown", names(FileSort.sort(in, FileSort.By.NAME)));
    }

    @Test public void nullAndEmptyGiveEmptyList() {
        assertEquals(0, FileSort.sort(null, FileSort.By.NAME).size());
        assertEquals(0, FileSort.sort(new ArrayList<FileEntry>(), FileSort.By.DATE).size());
    }

    @Test public void inputIsNotChanged() {
        List<FileEntry> in = new ArrayList<>(Arrays.asList(f("b", 1, 1), f(".h", 1, 1), f("a", 1, 1)));
        List<FileEntry> o = FileSort.sort(in, FileSort.By.NAME);
        assertEquals("b,.h,a", names(in));
        assertEquals(true, o != in);
    }

    @Test public void foldersUnderDateAreNewestFirst() {
        List<FileEntry> in = Arrays.asList(d("old", 100), f("file", 1, 999), d("new", 300), d("mid", 200));
        assertEquals("new,mid,old,file", names(FileSort.sort(in, FileSort.By.DATE)));
    }

    @Test public void nullNamesAreDropped() {
        List<FileEntry> in = Arrays.asList(new FileEntry("/d/x", null, false, 1, 1), f("ok", 1, 1));
        for (FileSort.By by : FileSort.By.values()) assertEquals("ok", names(FileSort.sort(in, by)));
    }
}
