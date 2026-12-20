package org.prism.projector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OtaHostsTest {
    private static boolean ok(String url) {
        return OtaHosts.allowed(url, false, null);
    }

    @Test
    public void githubAllowed() {
        assertTrue(ok("https://github.com/nipmarsh/VavaChroma/releases/latest/download/ota.json"));
        assertTrue(ok(OtaCheck.BASE + "ota.json.sig"));
        assertTrue(ok("https://GitHub.com/nipmarsh/VavaChroma/releases/download/v1.1.0/ota.json"));
    }

    @Test
    public void assetHostsAllowed() {
        assertTrue(ok("https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/2?X-Amz-Signature=ab"));
        assertTrue(ok("https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sp=r&sig=x"));
    }

    @Test
    public void httpRefused() {
        assertFalse(ok("http://github.com/nipmarsh/VavaChroma/releases/latest/download/ota.json"));
        assertFalse(ok("ftp://github.com/x"));
        assertFalse(ok("//github.com/x"));
        assertFalse(ok("github.com/x"));
    }

    @Test
    public void otherHostRefused() {
        assertFalse(ok("https://api.github.com/repos/nipmarsh/VavaChroma/releases/latest"));
        assertFalse(ok("https://raw.githubusercontent.com/x"));
        assertFalse(ok("https://example.com/ota.json"));
        assertFalse(ok("https://192.0.2.1/ota.json"));
        assertFalse(ok(null));
        assertFalse(ok(""));
        assertFalse(ok("not a url"));
    }

    @Test
    public void lookalikeHostRefused() {
        assertFalse(ok("https://github.com.evil.io/ota.json"));
        assertFalse(ok("https://evilgithub.com/ota.json"));
        assertFalse(ok("https://github.com./ota.json"));
        assertFalse(ok("https://evil.objects.githubusercontent.com/x"));
        assertFalse(ok("https://github.com@evil.io/ota.json"));
        assertFalse(ok("https://evil.io\\@github.com/ota.json"));
        assertFalse(ok("https://user:pw@github.com/ota.json"));
    }

    @Test
    public void portRefused() {
        assertFalse(ok("https://github.com:8443/ota.json"));
        assertFalse(ok("https://github.com:443/ota.json"));
        assertFalse(ok("https://objects.githubusercontent.com:80/x"));
    }

    @Test
    public void overrideIgnoredWhenNotDebuggable() {
        String o = "http://192.168.1.20:8000/ota/";
        assertFalse(OtaHosts.allowed("http://192.168.1.20:8000/ota/ota.json", false, o));
        assertTrue(OtaHosts.allowed("http://192.168.1.20:8000/ota/ota.json", true, o));
        // the override's scheme, host and port only
        assertFalse(OtaHosts.allowed("https://192.168.1.20:8000/ota/ota.json", true, o));
        assertFalse(OtaHosts.allowed("http://192.168.1.20:8001/ota/ota.json", true, o));
        assertFalse(OtaHosts.allowed("http://192.168.1.21:8000/ota/ota.json", true, o));
        // GitHub stays allowed on a debuggable build, other hosts stay refused
        assertTrue(OtaHosts.allowed(OtaCheck.BASE + "ota.json", true, o));
        assertFalse(OtaHosts.allowed("https://example.com/ota.json", true, o));
        // a broken or non-web override allows nothing extra
        assertFalse(OtaHosts.allowed("file:///data/ota.json", true, "file:///data/"));
        assertFalse(OtaHosts.allowed("https://example.com/ota.json", true, "not a url"));
        assertTrue(OtaHosts.allowed(OtaCheck.BASE + "ota.json", true, ""));
    }
}
