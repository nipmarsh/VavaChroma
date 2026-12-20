package org.prism.projector;

import android.net.Network;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;

import org.prism.projector.core.OtaCheck;
import org.prism.projector.core.OtaHosts;
import org.prism.projector.core.OtaRedirects;

/**
 * The update requests (check and download). Privacy and host rules, pinned by tools/tests/test_ota_texts.py:
 * <ul>
 * <li>HTTPS to GitHub's hosts only ({@link OtaHosts}); redirects are NOT followed by the library: the walk is
 *     {@link OtaRedirects#walk} (core, unit-tested): each hop is checked before it is opened, at most 5 redirects,
 *     a wrong host aborts. GitHub's hosts are also cleartext-blocked in res/xml/network_security_config.xml.</li>
 * <li>The only headers set: a fixed User-Agent, If-None-Match, Range, If-Range. Nothing about the device or its owner,
 *     no credentials of any kind (there are none on the device), no cookies (no cookie handler is installed in Prism
 *     and caches are off).</li>
 * <li>15 s connect and read timeouts; a check has an overall time limit ({@link #withDeadline}).</li>
 * <li>The job's requests go over the job's own network ({@link #forDevice(Network)}).</li>
 * </ul>
 * On a debuggable build the test base {@code persist.chroma.ota.base} may name a local server (plain http allowed
 * there only); a user build ignores it ({@link OtaStore#base()}).
 */
final class OtaHttp implements OtaCheck.Fetcher {
    static final String USER_AGENT = "VavaChroma-OTA/1";
    static final int MAX_HOPS = OtaRedirects.MAX_REDIRECTS;
    static final int TIMEOUT_MS = 15_000;
    /** Overall time limit of one check (manifest + signature, all hops). */
    static final long CHECK_LIMIT_MS = 60_000L;

    private final boolean debuggable;
    private final String overrideBase;
    private final Network network;
    /** SystemClock.elapsedRealtime() limit; Long.MAX_VALUE = none (downloads). */
    private final long deadline;

    OtaHttp(boolean debuggable, String overrideBase) {
        this(debuggable, overrideBase, null, Long.MAX_VALUE);
    }

    private OtaHttp(boolean debuggable, String overrideBase, Network network, long deadline) {
        this.debuggable = debuggable;
        this.overrideBase = debuggable ? overrideBase : null;
        this.network = network;
        this.deadline = deadline;
    }

    /** This build's rules: ro.debuggable and the test override (ignored on a user build); default network. */
    static OtaHttp forDevice() {
        return forDevice(null);
    }

    /** Same, with every connection opened on {@code n} (null = default network). */
    static OtaHttp forDevice(Network n) {
        return new OtaHttp(OtaStore.debuggable(), OtaStore.overrideBase(), n, Long.MAX_VALUE);
    }

    /** A copy whose requests all end within {@code ms} from now (connect, read and every hop). */
    OtaHttp withDeadline(long ms) {
        return new OtaHttp(debuggable, overrideBase, network, SystemClock.elapsedRealtime() + ms);
    }

    /** GET for the check: the body is read up to {@link OtaCheck#BODY_MAX} + 1 bytes (enough to refuse a big one). */
    @Override
    public OtaCheck.Response get(String url, String etag) throws IOException {
        HttpURLConnection c = open(url, etag, -1, null);
        try {
            int code = c.getResponseCode();
            String tag = c.getHeaderField("ETag");
            byte[] body = code == 200 ? read(c.getInputStream(), OtaCheck.BODY_MAX + 1) : new byte[0];
            return new OtaCheck.Response(code, tag, body, c.getURL().toString());
        } finally {
            c.disconnect();
        }
    }

    /**
     * Opens {@code url}, following up to 5 redirects by hand ({@link OtaRedirects#walk}, each hop checked by
     * {@link OtaHosts}). Returns the connection of the first non-redirect answer (the caller reads and disconnects it).
     * {@code rangeFrom} &gt;= 0 adds {@code Range: bytes=N-}, with {@code If-Range} when {@code ifRange} is set.
     */
    HttpURLConnection open(String url, String etag, long rangeFrom, String ifRange) throws IOException {
        return OtaRedirects.walk(url, debuggable, overrideBase, new OtaRedirects.Opener<HttpURLConnection>() {
            @Override
            public HttpURLConnection open(String at) throws IOException {
                URL u = new URL(at);
                URLConnection uc = network != null ? network.openConnection(u) : u.openConnection();
                if (!(uc instanceof HttpURLConnection)) throw new IOException("not http");
                HttpURLConnection c = (HttpURLConnection) uc;
                int t = timeout();
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(t);
                c.setReadTimeout(t);
                c.setRequestProperty("User-Agent", USER_AGENT);
                if (etag != null && !etag.isEmpty()) c.setRequestProperty("If-None-Match", etag);
                if (rangeFrom >= 0) {
                    c.setRequestProperty("Range", "bytes=" + rangeFrom + "-");
                    if (ifRange != null && !ifRange.isEmpty()) c.setRequestProperty("If-Range", ifRange);
                }
                return c;
            }

            @Override
            public int code(HttpURLConnection c) throws IOException {
                return c.getResponseCode();
            }

            @Override
            public String location(HttpURLConnection c) {
                return c.getHeaderField("Location");
            }

            @Override
            public void close(HttpURLConnection c) {
                c.disconnect();
            }
        }, SystemClock::elapsedRealtime, deadline);
    }

    /** 15 s, or what is left of the deadline (at least 1 ms). */
    private int timeout() throws IOException {
        if (deadline == Long.MAX_VALUE) return TIMEOUT_MS;
        long left = deadline - SystemClock.elapsedRealtime();
        if (left <= 0) throw new IOException("time limit");
        return (int) Math.min(TIMEOUT_MS, left);
    }

    private byte[] read(InputStream in, int max) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while (out.size() < max && (n = s.read(buf, 0, Math.min(buf.length, max - out.size()))) > 0) {
                out.write(buf, 0, n);
                if (deadline != Long.MAX_VALUE && SystemClock.elapsedRealtime() >= deadline) {
                    throw new IOException("time limit");
                }
            }
            return out.toByteArray();
        }
    }
}
