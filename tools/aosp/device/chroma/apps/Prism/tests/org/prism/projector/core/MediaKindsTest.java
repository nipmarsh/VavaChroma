package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaKindsTest {
    @Test
    public void videoIsCaseInsensitive() {
        assertEquals(MediaKinds.Kind.VIDEO, MediaKinds.of("A.MKV"));
    }

    @Test
    public void vavaListsAndAdditions() {
        assertEquals(MediaKinds.Kind.VIDEO, MediaKinds.of("x.rmvb"));
        assertEquals(MediaKinds.Kind.IMAGE, MediaKinds.of("x.heic"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.of("x.opus"));
        assertEquals(MediaKinds.Kind.DOCUMENT, MediaKinds.of("x.docx"));
        assertEquals(MediaKinds.Kind.APK, MediaKinds.of("x.apk"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.of("noext"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.of("x.svg"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.of(null));
    }

    @Test
    public void lastExtensionWins() {
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.of("movie.mkv.mp3"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.of("trailing."));
    }

    @Test
    public void mimeTypes() {
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", MediaKinds.mime("a.docx"));
        assertEquals("application/vnd.android.package-archive", MediaKinds.mime("a.apk"));
        assertEquals("video/x-matroska", MediaKinds.mime("a.mkv"));
        assertEquals("application/octet-stream", MediaKinds.mime("a.zzz"));
    }

    @Test
    public void ofTypeMapsVavaPrivateAndStandard() {
        assertEquals(MediaKinds.Kind.VIDEO, MediaKinds.ofType("appo/video/*"));
        assertEquals(MediaKinds.Kind.VIDEO, MediaKinds.ofType("video/mp4"));
        assertEquals(MediaKinds.Kind.VIDEO, MediaKinds.ofType("text/texmacs"));
        assertEquals(MediaKinds.Kind.IMAGE, MediaKinds.ofType("appo/image/tiff"));
        assertEquals(MediaKinds.Kind.IMAGE, MediaKinds.ofType("image/png"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.ofType("application/x-flac"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.ofType("application/ogg"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.ofType("application/x-ogg"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.ofType("application/itunes"));
        assertEquals(MediaKinds.Kind.AUDIO, MediaKinds.ofType("appo/audio/*"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.ofType("text/plain"));
        assertEquals(MediaKinds.Kind.OTHER, MediaKinds.ofType(null));
    }

    @Test
    public void hiddenNames() {
        assertTrue(MediaKinds.hidden(".thumbs"));
        assertFalse(MediaKinds.hidden("film.mp4"));
    }
}
