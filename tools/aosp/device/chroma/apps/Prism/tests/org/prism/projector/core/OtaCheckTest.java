package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.prism.projector.core.OtaCheck.Kind.AVAILABLE;
import static org.prism.projector.core.OtaCheck.Kind.FAILED;
import static org.prism.projector.core.OtaCheck.Kind.NONE;
import static org.prism.projector.core.OtaCheck.Kind.RATE_LIMITED;
import static org.prism.projector.core.OtaCheck.Kind.UNCHANGED;
import static org.prism.projector.core.OtaCheck.Kind.UP_TO_DATE;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class OtaCheckTest {
    private static final String BASE = OtaCheck.BASE;
    private static final String JSON_URL = BASE + "ota.json";
    private static final String SIG_URL = BASE + "ota.json.sig";

    /** Answers from a table; records every call as "url|etag". */
    static final class Fake implements OtaCheck.Fetcher {
        final Map<String, OtaCheck.Response> answers = new HashMap<>();
        final Map<String, IOException> errors = new HashMap<>();
        final List<String> calls = new ArrayList<>();

        Fake on(String url, int code, String etag, byte[] body) {
            answers.put(url, new OtaCheck.Response(code, etag, body, url));
            return this;
        }

        @Override
        public OtaCheck.Response get(String url, String etag) throws IOException {
            calls.add(url + "|" + etag);
            if (errors.containsKey(url)) throw errors.get(url);
            OtaCheck.Response r = answers.get(url);
            if (r == null) throw new IOException("no answer for " + url);
            return r;
        }
    }

    private static Fake good() {
        return new Fake().on(JSON_URL, 200, "\"e1\"", OtaFixtures.JSON).on(SIG_URL, 200, null, OtaFixtures.SIG);
    }

    @Test
    public void newerIsAvailable() {
        Fake f = good();
        OtaCheck.Result r = OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null);
        assertEquals(AVAILABLE, r.kind);
        assertEquals("1.1.0", r.manifest.version);
        assertEquals(2, r.manifest.serial);
        assertArrayEquals(OtaFixtures.JSON, r.json);
        assertArrayEquals(OtaFixtures.SIG, r.sig);
        assertEquals("\"e1\"", r.etag);
        assertEquals(2, f.calls.size());
        assertEquals(JSON_URL + "|null", f.calls.get(0));
        assertEquals(SIG_URL + "|null", f.calls.get(1));
    }

    @Test
    public void sameIsUpToDate() {
        OtaCheck.Result r = OtaCheck.run(good(), BASE, OtaFixtures.PUB, 2, null);
        assertEquals(UP_TO_DATE, r.kind);
        assertEquals("1.1.0", r.manifest.version);
        assertEquals("\"e1\"", r.etag);
        assertEquals(UP_TO_DATE, OtaCheck.run(good(), BASE, OtaFixtures.PUB, 7, null).kind);
    }

    @Test
    public void tooOldOrBadImageIsFailed() {
        // fixture min_serial is 1: a build with serial 0 cannot take it
        OtaCheck.Result r = OtaCheck.run(good(), BASE, OtaFixtures.PUB, 0, null);
        assertEquals(FAILED, r.kind);
        assertNull(r.etag);
    }

    @Test
    public void badSignatureIsFailed() {
        byte[] sig = OtaFixtures.SIG.clone();
        sig[40] ^= 1;
        OtaCheck.Result r = OtaCheck.run(good().on(SIG_URL, 200, null, sig), BASE, OtaFixtures.PUB, 1, null);
        assertEquals(FAILED, r.kind);
        assertNull(r.manifest);
        assertNull(r.etag);
        // changed manifest under the right signature
        byte[] json = OtaFixtures.with("serial", "3");
        assertEquals(FAILED, OtaCheck.run(good().on(JSON_URL, 200, "x", json), BASE, OtaFixtures.PUB, 1, null).kind);
        // wrong key
        byte[] other = OtaFixtures.PUB.clone();
        other[0] ^= 1;
        assertEquals(FAILED, OtaCheck.run(good(), BASE, other, 1, null).kind);
        // a signature of the wrong length
        assertEquals(FAILED, OtaCheck.run(good().on(SIG_URL, 200, null, new byte[65]), BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals(FAILED, OtaCheck.run(good().on(SIG_URL, 200, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void etag304IsUnchanged() {
        Fake f = new Fake().on(JSON_URL, 304, null, new byte[0]);
        OtaCheck.Result r = OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, "\"e1\"");
        assertEquals(UNCHANGED, r.kind);
        assertEquals("\"e1\"", r.etag);
        assertNull(r.manifest);
        assertEquals(1, f.calls.size());
        assertEquals(JSON_URL + "|\"e1\"", f.calls.get(0));
    }

    @Test
    public void notModifiedWithoutSavedEtagIsFailed() {
        // a 304 we did not ask for: nothing cached to fall back on
        assertEquals(FAILED, OtaCheck.run(new Fake().on(JSON_URL, 304, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void http429IsRateLimited() {
        Fake f = new Fake().on(JSON_URL, 429, null, null);
        assertEquals(RATE_LIMITED, OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals(1, f.calls.size());
        // also when it is the signature that is refused
        assertEquals(RATE_LIMITED, OtaCheck.run(good().on(SIG_URL, 429, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void http403IsRateLimited() {
        Fake f = new Fake().on(JSON_URL, 403, null, "rate limit".getBytes());
        assertEquals(RATE_LIMITED, OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals(1, f.calls.size());
        assertEquals(RATE_LIMITED, OtaCheck.run(good().on(SIG_URL, 403, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void otherHttpCodesAreFailed() {
        for (int code : new int[] {400, 500, 502, 206, 302, 0, -1}) {
            Fake f = new Fake().on(JSON_URL, code, null, OtaFixtures.JSON);
            assertEquals("code " + code, FAILED, OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null).kind);
            assertEquals(1, f.calls.size());
        }
    }

    @Test
    public void noUpdateFileIsUpToDate() {
        // the channel holds no ota.json (none published yet, or withdrawn): nothing to install, not a failure
        for (int code : new int[] {404, 410}) {
            Fake f = new Fake().on(JSON_URL, code, null, "Not Found".getBytes());
            OtaCheck.Result r = OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, "\"e0\"");
            assertEquals("code " + code, NONE, r.kind);
            assertNull(r.manifest);
            assertNull(r.json);
            assertNull(r.sig);
            assertNull(r.etag);
            assertEquals("the signature is not asked", 1, f.calls.size());
        }
        // a release whose signature is missing is broken, not "nothing published"
        assertEquals(FAILED, OtaCheck.run(good().on(SIG_URL, 404, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void checkUsesTheFixedChannelNeverLatest() {
        // a release marked "latest" (an Android 9 Toolbox release, say) must never hide the update file
        assertEquals("https://github.com/nipmarsh/VavaChroma/releases/download/ota-stable-2/", OtaCheck.BASE);
        assertFalse(OtaCheck.BASE.contains("latest"));
        assertTrue(OtaHosts.allowed(OtaCheck.BASE + OtaCheck.JSON_NAME, false, null));
    }

    @Test
    public void assetsComeFromTheVersionsOwnRelease() {
        assertEquals("https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/",
                OtaCheck.assetBase(OtaCheck.BASE, "1.1.0"));
        // a test server (debuggable build's override) serves everything from its own base
        assertEquals("http://10.0.0.2:8000/rel/", OtaCheck.assetBase("http://10.0.0.2:8000/rel/", "1.1.0"));
        // never a URL built from a malformed version
        assertNull(OtaCheck.assetBase(OtaCheck.BASE, "../1.1.0"));
        assertNull(OtaCheck.assetBase(OtaCheck.BASE, null));
        assertNull(OtaCheck.assetBase(OtaCheck.BASE, "1.1"));
    }

    @Test
    public void networkErrorIsFailed() {
        Fake f = good();
        f.errors.put(JSON_URL, new IOException("timeout"));
        assertEquals(FAILED, OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null).kind);
        Fake g = good();
        g.errors.put(SIG_URL, new IOException("reset"));
        assertEquals(FAILED, OtaCheck.run(g, BASE, OtaFixtures.PUB, 1, null).kind);
        // a fetcher that breaks its contract (runtime exception, null answer)
        OtaCheck.Fetcher boom = (u, e) -> { throw new IllegalStateException("bug"); };
        assertEquals(FAILED, OtaCheck.run(boom, BASE, OtaFixtures.PUB, 1, null).kind);
        OtaCheck.Fetcher none = (u, e) -> null;
        assertEquals(FAILED, OtaCheck.run(none, BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void oversizeBodyIsFailed() {
        assertEquals(8192, OtaCheck.BODY_MAX);
        byte[] big = new byte[OtaCheck.BODY_MAX + 1];
        System.arraycopy(OtaFixtures.JSON, 0, big, 0, OtaFixtures.JSON.length);
        Fake f = good().on(JSON_URL, 200, null, big);
        assertEquals(FAILED, OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals("the signature is not fetched for a refused manifest", 1, f.calls.size());
        byte[] bigSig = new byte[OtaCheck.BODY_MAX + 1];
        System.arraycopy(OtaFixtures.SIG, 0, bigSig, 0, 64);
        assertEquals(FAILED, OtaCheck.run(good().on(SIG_URL, 200, null, bigSig), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void htmlInsteadOfManifestIsCheckFailed() {
        // captive portal / wrong clock: a 200 page that is not our manifest; signature or parse refuses it
        byte[] html = "<!DOCTYPE html>\n<html><head><title>Sign in to Wi-Fi</title></head><body>Login</body></html>\n"
                .getBytes();
        Fake f = new Fake().on(JSON_URL, 200, "\"p\"", html).on(SIG_URL, 200, null, html);
        OtaCheck.Result r = OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, null);
        assertEquals(FAILED, r.kind);
        assertNull(r.etag);
        Fake g = new Fake().on(JSON_URL, 200, "\"p\"", html).on(SIG_URL, 200, null, OtaFixtures.SIG);
        assertEquals(FAILED, OtaCheck.run(g, BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals(FAILED, OtaCheck.run(new Fake().on(JSON_URL, 200, null, new byte[0]), BASE, OtaFixtures.PUB, 1, null).kind);
        assertEquals(FAILED, OtaCheck.run(new Fake().on(JSON_URL, 200, null, null), BASE, OtaFixtures.PUB, 1, null).kind);
    }

    @Test
    public void sigFetchedOnlyAfterManifest200() {
        for (int code : new int[] {304, 403, 404, 429, 500}) {
            Fake f = good();
            f.on(JSON_URL, code, null, null);
            OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, "\"e0\"");
            assertEquals("code " + code, 1, f.calls.size());
            assertEquals(JSON_URL + "|\"e0\"", f.calls.get(0));
        }
        Fake f = good();
        OtaCheck.run(f, BASE, OtaFixtures.PUB, 1, "\"e0\"");
        assertEquals(2, f.calls.size());
        assertEquals("the signature is never asked with an etag", SIG_URL + "|null", f.calls.get(1));
    }

    @Test
    public void missingKeyFailsWithoutNetwork() {
        Fake f = good();
        assertEquals(FAILED, OtaCheck.run(f, BASE, null, 1, null).kind);
        assertEquals(FAILED, OtaCheck.run(f, BASE, new byte[31], 1, null).kind);
        assertEquals(0, f.calls.size());
    }

    @Test
    public void cachedVerdict() {
        assertEquals(AVAILABLE, OtaCheck.fromCache(OtaFixtures.JSON, OtaFixtures.SIG, OtaFixtures.PUB, 1).kind);
        assertEquals(UP_TO_DATE, OtaCheck.fromCache(OtaFixtures.JSON, OtaFixtures.SIG, OtaFixtures.PUB, 2).kind);
        assertEquals(FAILED, OtaCheck.fromCache(OtaFixtures.with("serial", "3"), OtaFixtures.SIG, OtaFixtures.PUB, 1).kind);
        assertEquals(FAILED, OtaCheck.fromCache(null, null, OtaFixtures.PUB, 1).kind);
        assertSame(OtaCheck.Kind.FAILED, OtaCheck.fromCache(OtaFixtures.JSON, OtaFixtures.SIG, OtaFixtures.PUB, 0).kind);
    }
}
