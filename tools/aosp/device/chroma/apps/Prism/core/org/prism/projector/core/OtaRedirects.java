package org.prism.projector.core;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.function.LongSupplier;

/**
 * The redirect walk of every update request (check and download). The HTTP library never follows redirects itself:
 * each hop is opened here, one at a time, and the URL of every hop (the first one included) must pass
 * {@link OtaHosts#allowed} before it is opened. At most {@link #MAX_REDIRECTS} redirects (so at most 6 opens); a
 * redirect without Location, a Location that does not parse, a wrong host, a downgrade to http, or the overall
 * deadline passing aborts the request with an IOException. Relative and protocol-relative ({@code //host/x})
 * Locations are resolved against the hop that sent them, then checked like any other URL.
 */
public final class OtaRedirects {
    private OtaRedirects() {}

    public static final int MAX_REDIRECTS = 5;

    /** One hop of the request; C is the open connection type (HttpURLConnection on the device). */
    public interface Opener<C> {
        /** Opens {@code url} and sends the request (headers set by the opener). */
        C open(String url) throws IOException;

        int code(C c) throws IOException;

        String location(C c);

        void close(C c);
    }

    public static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    /**
     * Returns the open connection of the first non-redirect answer (the caller reads and closes it).
     * {@code deadline} is compared with {@code clock} before each hop; {@code Long.MAX_VALUE} = none.
     */
    public static <C> C walk(String url, boolean debuggable, String overrideBase, Opener<C> o,
            LongSupplier clock, long deadline) throws IOException {
        String at = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (deadline != Long.MAX_VALUE && clock.getAsLong() >= deadline) throw new IOException("time limit");
            if (!OtaHosts.allowed(at, debuggable, overrideBase)) throw new IOException("host not allowed");
            C c = o.open(at);
            int code;
            try {
                code = o.code(c);
            } catch (IOException | RuntimeException e) {
                o.close(c);
                throw e;
            }
            if (!isRedirect(code)) return c;
            String loc = o.location(c);
            o.close(c);
            if (loc == null || loc.isEmpty()) throw new IOException("redirect without location");
            at = resolve(at, loc);
        }
        throw new IOException("too many redirects");
    }

    static String resolve(String base, String loc) throws IOException {
        try {
            return new URL(new URL(base), loc).toString();
        } catch (MalformedURLException e) {
            throw new IOException("bad location");
        }
    }
}
