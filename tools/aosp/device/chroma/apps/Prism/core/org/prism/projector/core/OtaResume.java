package org.prism.projector.core;

/**
 * Resuming an interrupted asset download. Each asset is written to {@code <name>.part}, with
 * {@code <name>.part.meta} beside it holding {@link Meta} (one line: {@code url etag expectedGzSize
 * expectedGzSha256}). A {@code .part} is continued only when it belongs to exactly the same file: same URL, same
 * expected size and sha256 (from the signed manifest), a known ETag that did not change, and not longer than
 * expected. Anything else starts again from byte 0. The request then carries {@code Range} and {@code If-Range}
 * with the saved ETag, and {@link #afterResponse} decides what the answer means. Whatever is resumed, the finished
 * file is still checked against the signed sha256 before it is used.
 */
public final class OtaResume {
    /** What is known about one {@code .part}. {@code etag} may be null (not known yet). */
    public static final class Meta {
        public final String url;
        public final String etag;
        public final long expectedGzSize;
        public final String expectedGzSha256;

        public Meta(String url, String etag, long expectedGzSize, String expectedGzSha256) {
            this.url = url;
            this.etag = etag;
            this.expectedGzSize = expectedGzSize;
            this.expectedGzSha256 = expectedGzSha256;
        }

        /** The {@code .part.meta} line; "-" stands for an unknown ETag. */
        public String format() {
            return url + " " + (etag == null ? "-" : etag) + " " + expectedGzSize + " " + expectedGzSha256 + "\n";
        }

        /** Reads {@link #format}'s line; null when it is not exactly that shape. */
        public static Meta parse(String line) {
            if (line == null) return null;
            String s = line.endsWith("\n") ? line.substring(0, line.length() - 1) : line;
            String[] f = s.split(" ", -1);
            if (f.length != 4) return null;
            for (String x : f) if (x.isEmpty()) return null;
            long size;
            try {
                size = Long.parseLong(f[2]);
            } catch (NumberFormatException e) {
                return null;
            }
            if (size < 0) return null;
            return new Meta(f[0], "-".equals(f[1]) ? null : f[1], size, f[3]);
        }

        /** An ETag that can go in {@code If-Range}: a strong one (weak ETags are not allowed there). */
        public boolean strongEtag() {
            return etag != null && etag.startsWith("\"") && etag.length() >= 2 && etag.endsWith("\"");
        }
    }

    /** Where the next request starts, and whether the {@code .part} must be emptied first. */
    public static final class Plan {
        public final long from;
        public final boolean truncate;

        Plan(long from, boolean truncate) {
            this.from = from;
            this.truncate = truncate;
        }

        static final Plan RESTART = new Plan(0, true);
    }

    private OtaResume() {
    }

    /**
     * @param saved      the {@code .part.meta} found (null if none or unreadable)
     * @param partLength the {@code .part}'s length now (0 if none)
     * @param wanted     the file to fetch now; its {@code etag} is the last one seen for it (normally the saved
     *                   one; a different one means the file on the server changed)
     */
    public static Plan plan(Meta saved, long partLength, Meta wanted) {
        if (saved == null || wanted == null || partLength <= 0) return Plan.RESTART;
        if (!saved.url.equals(wanted.url) || saved.expectedGzSize != wanted.expectedGzSize
                || !saved.expectedGzSha256.equals(wanted.expectedGzSha256)) {
            return Plan.RESTART;
        }
        // without a strong ETag the server cannot confirm, through If-Range, that the bytes are the same file
        if (!saved.strongEtag() || !saved.etag.equals(wanted.etag)) return Plan.RESTART;
        if (partLength > wanted.expectedGzSize) return Plan.RESTART;
        return new Plan(partLength, false);
    }

    /**
     * What the HTTP answer to a request that started at {@code from} means: 206 continues at {@code from}; 200 is
     * the whole file (with {@code from > 0} the server ignored {@code Range} or {@code If-Range} failed because the
     * file changed): empty the {@code .part} and write from 0; 416 (the range is past the end: the file is not the
     * one we had): start again from 0. Any other code is not a body to write; the caller treats it as a failed
     * request (this returns the plan to use for the next try: start again from 0).
     */
    public static Plan afterResponse(int code, long from) {
        if (code == 206 && from > 0) return new Plan(from, false);
        if (code == 200 && from == 0) return new Plan(0, false);
        return Plan.RESTART;
    }

    /**
     * Whether a 206's {@code Content-Range} is exactly the rest of the expected file:
     * {@code bytes <from>-<size-1>/<size>} (a different total means a different file: start again).
     */
    public static boolean contentRangeOk(String header, long from, long size) {
        if (header == null || from < 0 || from >= size) return false;
        return header.trim().equals("bytes " + from + "-" + (size - 1) + "/" + size);
    }

    /**
     * True when the server's ETag for an asset differs from the one saved with its {@code .part}: the release was
     * replaced on the server, so the signed manifest must be fetched again before going on (the old manifest's
     * sha256 would no longer match).
     */
    public static boolean changedOnServer(String savedEtag, String newEtag) {
        return savedEtag != null && newEtag != null && !savedEtag.equals(newEtag);
    }
}
