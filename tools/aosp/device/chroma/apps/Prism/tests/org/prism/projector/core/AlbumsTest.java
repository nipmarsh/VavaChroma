package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class AlbumsTest {
    private static final String R = "/storage/emulated/0";

    @Test public void sevenPathsTwoFolders() {
        List<String> p = Arrays.asList(
            R + "/DCIM/e.jpg", R + "/DCIM/a.jpg", R + "/DCIM/c.jpg", R + "/DCIM/b.jpg", R + "/DCIM/d.jpg",
            R + "/z.jpg", R + "/y.jpg");
        List<Albums.Album> a = Albums.group(p);
        assertEquals(2, a.size());
        assertEquals(R, a.get(0).dir);
        assertEquals(2, a.get(0).count);
        assertEquals(R + "/DCIM", a.get(1).dir);
        assertEquals(5, a.get(1).count);
    }

    @Test public void firstFourSortedByName() {
        List<String> p = Arrays.asList(
            R + "/DCIM/e.jpg", R + "/DCIM/a.jpg", R + "/DCIM/c.jpg", R + "/DCIM/b.jpg", R + "/DCIM/d.jpg");
        Albums.Album a = Albums.group(p).get(0);
        assertEquals(Arrays.asList(R + "/DCIM/a.jpg", R + "/DCIM/b.jpg", R + "/DCIM/c.jpg", R + "/DCIM/d.jpg"),
            a.firstFour);
        assertEquals(5, a.count);
    }

    @Test public void rootComesFirstEvenWhenNameSortsLater() {
        List<Albums.Album> a = Albums.group(Arrays.asList(
            "/storage/emulated/0/Alpha/1.jpg", "/storage/emulated/0/1.jpg"));
        assertEquals("/storage/emulated/0", a.get(0).dir);
        assertEquals("/storage/emulated/0/Alpha", a.get(1).dir);
    }

    @Test public void usbVolumeRootIsARoot() {
        List<Albums.Album> a = Albums.group(Arrays.asList(
            "/storage/1234-ABCD/Zed/1.jpg", "/storage/1234-ABCD/1.jpg", "/storage/emulated/0/Alpha/1.jpg"));
        assertEquals("/storage/1234-ABCD", a.get(0).dir);
        assertEquals("/storage/1234-ABCD/Zed", a.get(1).dir);
        assertEquals("/storage/emulated/0/Alpha", a.get(2).dir);
    }

    @Test public void foldersOrderedByNameIgnoringCase() {
        List<Albums.Album> a = Albums.group(Arrays.asList(
            R + "/b/1.jpg", R + "/A/1.jpg", R + "/c/1.jpg"));
        assertEquals(R + "/A", a.get(0).dir);
        assertEquals(R + "/b", a.get(1).dir);
        assertEquals(R + "/c", a.get(2).dir);
    }

    @Test public void emptyList() {
        assertEquals(0, Albums.group(new ArrayList<String>()).size());
        assertEquals(0, Albums.group(null).size());
    }

    @Test public void singleFolderSinglePhoto() {
        List<Albums.Album> a = Albums.group(Arrays.asList(R + "/Pics/x.jpg"));
        assertEquals(1, a.size());
        assertEquals(1, a.get(0).count);
        assertEquals(Arrays.asList(R + "/Pics/x.jpg"), a.get(0).firstFour);
    }

    @Test public void fewerThanFourKeepsAll() {
        List<Albums.Album> a = Albums.group(Arrays.asList(R + "/P/b.jpg", R + "/P/a.jpg"));
        assertEquals(2, a.get(0).firstFour.size());
    }

    @Test public void duplicatePathsCountOnce() {
        List<Albums.Album> a = Albums.group(Arrays.asList(R + "/P/a.jpg", R + "/P/a.jpg", R + "/P/b.jpg"));
        assertEquals(2, a.get(0).count);
        assertEquals(2, a.get(0).firstFour.size());
    }

    @Test public void pathWithoutSlashHasEmptyDir() {
        List<Albums.Album> a = Albums.group(Arrays.asList("a.jpg"));
        assertEquals(1, a.size());
        assertEquals("", a.get(0).dir);
        assertEquals(1, a.get(0).count);
    }

    @Test public void slashPathIsTheRootDir() {
        List<Albums.Album> a = Albums.group(Arrays.asList("/"));
        assertEquals(1, a.size());
        assertEquals("/", a.get(0).dir);
        assertEquals(1, a.get(0).count);
    }

    @Test public void namesDifferingOnlyByCaseKeepAStableOrder() {
        List<Albums.Album> a = Albums.group(Arrays.asList(R + "/P/a.jpg", R + "/P/A.jpg"));
        assertEquals(Arrays.asList(R + "/P/A.jpg", R + "/P/a.jpg"), a.get(0).firstFour);
        List<Albums.Album> b = Albums.group(Arrays.asList(R + "/P/A.jpg", R + "/P/a.jpg"));
        assertEquals(a.get(0).firstFour, b.get(0).firstFour);
    }
}
