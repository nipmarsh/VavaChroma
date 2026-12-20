package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OtaResumeTest {
    private static final String URL = "https://github.com/nipmarsh/VavaChroma/releases/latest/download/system-1.1.0.img.gz";
    private static final String SHA = "0d892be8a7b01cba49b6e92616fdedeb0a3352feb3642b1910cfb29759885e04";
    private static final String SHA2 = "1d892be8a7b01cba49b6e92616fdedeb0a3352feb3642b1910cfb29759885e04";
    private static final long SIZE = 812_345_678L;
    private static final String ETAG = "\"0x8DC1A2B3C4D5E6F\"";

    private static OtaResume.Meta meta(String url, String etag, long size, String sha) {
        return new OtaResume.Meta(url, etag, size, sha);
    }

    private static void restart(OtaResume.Plan p) {
        assertEquals(0, p.from);
        assertTrue(p.truncate);
    }

    @Test
    public void sameMetaResumes() {
        OtaResume.Plan p = OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 5_000_000, meta(URL, ETAG, SIZE, SHA));
        assertEquals(5_000_000, p.from);
        assertFalse(p.truncate);
        // a part exactly as long as the file: resume at its end (the server answers 416 or an empty 206)
        assertEquals(SIZE, OtaResume.plan(meta(URL, ETAG, SIZE, SHA), SIZE, meta(URL, ETAG, SIZE, SHA)).from);
        // and 206 keeps going where we asked
        OtaResume.Plan r = OtaResume.afterResponse(206, 5_000_000);
        assertEquals(5_000_000, r.from);
        assertFalse(r.truncate);
        // the whole file from 0 is just written
        OtaResume.Plan z = OtaResume.afterResponse(200, 0);
        assertEquals(0, z.from);
        assertFalse(z.truncate);
    }

    @Test
    public void differentShaRestarts() {
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 5_000_000, meta(URL, ETAG, SIZE, SHA2)));
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 5_000_000, meta(URL, ETAG, SIZE + 1, SHA)));
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 5_000_000, meta(URL + "x", ETAG, SIZE, SHA)));
        restart(OtaResume.plan(null, 5_000_000, meta(URL, ETAG, SIZE, SHA)));
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 0, meta(URL, ETAG, SIZE, SHA)));
    }

    @Test
    public void etagChangeRestartsFromZeroAndRefetchesManifest() {
        // Review Focus 1: the server ignored Range, or If-Range failed because the file changed
        restart(OtaResume.afterResponse(200, 5_000_000));
        // a changed ETag in the plan
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), 5_000_000, meta(URL, "\"other\"", SIZE, SHA)));
        // no ETag known, or a weak one (not allowed in If-Range): nothing can prove the part is the same file
        restart(OtaResume.plan(meta(URL, null, SIZE, SHA), 5_000_000, meta(URL, null, SIZE, SHA)));
        restart(OtaResume.plan(meta(URL, "W/\"abc\"", SIZE, SHA), 5_000_000, meta(URL, "W/\"abc\"", SIZE, SHA)));
        // a new ETag from the server means the release changed: fetch the manifest again
        assertTrue(OtaResume.changedOnServer(ETAG, "\"other\""));
        assertFalse(OtaResume.changedOnServer(ETAG, ETAG));
        assertFalse(OtaResume.changedOnServer(null, ETAG));
        assertFalse(OtaResume.changedOnServer(ETAG, null));
    }

    @Test
    public void partLongerThanExpectedRestarts() {
        restart(OtaResume.plan(meta(URL, ETAG, SIZE, SHA), SIZE + 1, meta(URL, ETAG, SIZE, SHA)));
    }

    @Test
    public void http416RestartsFromZero() {
        restart(OtaResume.afterResponse(416, 5_000_000));
        restart(OtaResume.afterResponse(416, 0));
        // other answers are no body to write: next try from 0
        restart(OtaResume.afterResponse(404, 5_000_000));
        restart(OtaResume.afterResponse(206, 0));
    }

    @Test
    public void metaLineRoundTrips() {
        OtaResume.Meta m = meta(URL, ETAG, SIZE, SHA);
        OtaResume.Meta back = OtaResume.Meta.parse(m.format());
        assertEquals(URL, back.url);
        assertEquals(ETAG, back.etag);
        assertEquals(SIZE, back.expectedGzSize);
        assertEquals(SHA, back.expectedGzSha256);
        assertNull(OtaResume.Meta.parse(meta(URL, null, SIZE, SHA).format()).etag);
        assertNull(OtaResume.Meta.parse(null));
        assertNull(OtaResume.Meta.parse(""));
        assertNull(OtaResume.Meta.parse(URL + " " + ETAG + " 12x " + SHA));
        assertNull(OtaResume.Meta.parse(URL + " " + ETAG + " -1 " + SHA));
        assertNull(OtaResume.Meta.parse(URL + "  " + ETAG + " 1 " + SHA));
        assertNull(OtaResume.Meta.parse(URL + " " + ETAG + " 1"));
    }

    @Test
    public void contentRangeMustBeTheRestOfTheSameFile() {
        assertTrue(OtaResume.contentRangeOk("bytes 5000000-812345677/812345678", 5_000_000, SIZE));
        assertTrue(OtaResume.contentRangeOk(" bytes 5000000-812345677/812345678 ", 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk("bytes 5000000-812345677/*", 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk("bytes 5000000-812345678/812345679", 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk("bytes 4999999-812345677/812345678", 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk("bytes 5000000-6000000/812345678", 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk(null, 5_000_000, SIZE));
        assertFalse(OtaResume.contentRangeOk("bytes 812345678-812345677/812345678", SIZE, SIZE));
    }
}
