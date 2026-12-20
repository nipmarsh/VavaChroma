package org.prism.projector.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Which URLs the update check and download may contact: HTTPS to GitHub and its two release-asset hosts only, on the
 * default port, without user info. Every redirect hop is checked against this list before it is opened; a URL outside
 * it aborts the request. On a debuggable build (ro.debuggable=1) the scheme, host and port of the test override
 * ({@code persist.chroma.ota.base}) are allowed too; a user build ignores the override.
 */
public final class OtaHosts {
    private OtaHosts() {}

    /** Exact host names (no subdomains, no trailing dot). */
    static final String[] HOSTS = {
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    };

    public static boolean allowed(String url, boolean debuggable, String overrideBase) {
        URI u = uri(url);
        if (u == null) return false;
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        String host = u.getHost().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme) && u.getPort() == -1) {
            for (String h : HOSTS) if (h.equals(host)) return true;
        }
        if (!debuggable || overrideBase == null || overrideBase.isEmpty()) return false;
        URI o = uri(overrideBase);
        return o != null
                && scheme.equals(o.getScheme().toLowerCase(Locale.ROOT))
                && host.equals(o.getHost().toLowerCase(Locale.ROOT))
                && u.getPort() == o.getPort();
    }

    /** An absolute http(s) URI with a host and no user info, else null. */
    private static URI uri(String s) {
        if (s == null || s.isEmpty()) return null;
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = u.getScheme();
        if (scheme == null || u.isOpaque() || u.getHost() == null || u.getRawUserInfo() != null) return null;
        String sc = scheme.toLowerCase(Locale.ROOT);
        if (!sc.equals("https") && !sc.equals("http")) return null;
        // URI accepts some authorities it cannot split into user/host/port (registry-based): refuse them
        if (u.getRawAuthority() == null) return null;
        return u;
    }
}
