package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class OtaRedirectsTest {
    private static final String START = OtaCheck.BASE + "ota.json";
    private static final String ASSET = "https://release-assets.githubusercontent.com/x/ota.json?sig=1";

    /** url -> {code, location}; records opens and closes. */
    static class Fake implements OtaRedirects.Opener<String> {
        final Map<String, Object[]> table = new HashMap<>();
        final List<String> opened = new ArrayList<>();
        final List<String> closed = new ArrayList<>();
        long now;

        Fake hop(String url, int code, String location) {
            table.put(url, new Object[] {code, location});
            return this;
        }

        @Override
        public String open(String url) throws IOException {
            opened.add(url);
            if (!table.containsKey(url)) throw new IOException("unexpected " + url);
            now += 1000;
            return url;
        }

        @Override
        public int code(String c) {
            return (Integer) table.get(c)[0];
        }

        @Override
        public String location(String c) {
            return (String) table.get(c)[1];
        }

        @Override
        public void close(String c) {
            closed.add(c);
        }
    }

    private static String walk(Fake f) throws IOException {
        return OtaRedirects.walk(START, false, null, f, () -> f.now, Long.MAX_VALUE);
    }

    private static void refused(Fake f, String why) {
        try {
            String c = walk(f);
            fail(why + ": reached " + c);
        } catch (IOException expected) {
            // refused
        }
    }

    @Test
    public void githubToAssetHost() throws IOException {
        Fake f = new Fake().hop(START, 302, ASSET).hop(ASSET, 200, null);
        assertEquals(ASSET, walk(f));
        assertEquals(2, f.opened.size());
        assertEquals("the redirect hop is closed, the final one is the caller's", 1, f.closed.size());
    }

    @Test
    public void noRedirect304Passthrough() throws IOException {
        Fake f = new Fake().hop(START, 304, null);
        assertEquals(START, walk(f));
        assertEquals(0, f.closed.size());
    }

    @Test
    public void fiveRedirectsAllowedSixthRefused() throws IOException {
        Fake f = new Fake();
        String at = START;
        for (int i = 1; i <= 5; i++) {
            String next = "https://github.com/hop" + i;
            f.hop(at, 302, next);
            at = next;
        }
        f.hop(at, 200, null);
        assertEquals(at, walk(f));
        assertEquals(6, f.opened.size());

        f.hop(at, 302, "https://github.com/hop6").hop("https://github.com/hop6", 200, null);
        f.opened.clear();
        refused(f, "6th redirect");
        assertEquals("the 7th URL is never opened", 6, f.opened.size());
    }

    @Test
    public void relativeLocationStaysOnHost() throws IOException {
        String abs = "https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/ota.json";
        Fake f = new Fake().hop(START, 302, "/nipmarsh/VavaChroma/releases/download/v1.1.0/ota.json").hop(abs, 200, null);
        assertEquals(abs, walk(f));
        String rel = OtaCheck.BASE + "x/ota.json";
        Fake g = new Fake().hop(START, 302, "x/ota.json").hop(rel, 200, null);
        assertEquals(rel, walk(g));
        // a single-slash scheme is a path on the same host, never another host
        String odd = "https://github.com/github.com.evil.io";
        Fake h = new Fake().hop(START, 302, "https:/github.com.evil.io").hop(odd, 200, null);
        assertEquals(odd, walk(h));
    }

    @Test
    public void protocolRelativeLocation() throws IOException {
        String ok = "https://objects.githubusercontent.com/a";
        Fake f = new Fake().hop(START, 302, "//objects.githubusercontent.com/a").hop(ok, 200, null);
        assertEquals(ok, walk(f));
        Fake g = new Fake().hop(START, 302, "//evil.io/ota.json").hop("https://evil.io/ota.json", 200, null);
        refused(g, "protocol-relative other host");
        assertEquals(1, g.opened.size());
    }

    @Test
    public void missingLocationRefused() {
        refused(new Fake().hop(START, 302, null), "no location");
        refused(new Fake().hop(START, 301, ""), "empty location");
        refused(new Fake().hop(START, 307, "http://[bad"), "unparsable location");
    }

    @Test
    public void wrongHostHopRefused() {
        for (String bad : new String[] {"https://evil.io/ota.json", "https://github.com.evil.io/ota.json",
                "https://github.com@evil.io/ota.json", "https://github.com:8443/ota.json",
                "https://api.github.com/x"}) {
            Fake f = new Fake().hop(START, 302, bad).hop(bad, 200, null);
            refused(f, bad);
            assertEquals(bad, 1, f.opened.size());
        }
        // the first URL is checked too
        Fake f = new Fake();
        try {
            OtaRedirects.walk("https://evil.io/ota.json", false, null, f, () -> 0, Long.MAX_VALUE);
            fail("first hop");
        } catch (IOException expected) {
            assertEquals(0, f.opened.size());
        }
    }

    @Test
    public void httpsToHttpHopRefused() {
        String down = "http://objects.githubusercontent.com/a";
        Fake f = new Fake().hop(START, 302, down).hop(down, 200, null);
        refused(f, "downgrade");
        assertEquals(1, f.opened.size());
    }

    @Test
    public void overrideHopOnlyOnDebuggable() throws IOException {
        String o = "http://192.168.1.20:8000/ota/";
        String hop = o + "ota.json";
        Fake f = new Fake().hop(START, 302, hop).hop(hop, 200, null);
        assertEquals(hop, OtaRedirects.walk(START, true, o, f, () -> 0, Long.MAX_VALUE));
        Fake g = new Fake().hop(START, 302, hop).hop(hop, 200, null);
        try {
            OtaRedirects.walk(START, false, o, g, () -> 0, Long.MAX_VALUE);
            fail("override on a user build");
        } catch (IOException expected) {
            assertEquals(1, g.opened.size());
        }
    }

    @Test
    public void deadlineStopsTheWalk() {
        Fake f = new Fake();
        String at = START;
        for (int i = 1; i <= 5; i++) {
            String next = "https://github.com/hop" + i;
            f.hop(at, 302, next);
            at = next;
        }
        f.hop(at, 200, null);
        try {
            // each open takes 1 s on the fake clock; a 2.5 s budget allows 3 opens
            OtaRedirects.walk(START, false, null, f, () -> f.now, 2500);
            fail("deadline");
        } catch (IOException expected) {
            assertEquals(3, f.opened.size());
        }
    }

    @Test
    public void codeErrorClosesTheConnection() {
        Fake f = new Fake() {
            @Override
            public int code(String c) {
                throw new IllegalStateException("broken");
            }
        }.hop(START, 200, null);
        try {
            walk(f);
            fail();
        } catch (IOException | IllegalStateException expected) {
            assertTrue(f.closed.contains(START));
        }
    }
}
