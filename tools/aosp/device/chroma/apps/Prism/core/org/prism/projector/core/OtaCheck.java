package org.prism.projector.core;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * The stable-release check: fetches {@code ota.json} from the fixed channel release {@code ota-stable-2} (never from
 * "latest": the repo also publishes Android 9 Toolbox releases, and GitHub may mark any release latest), then its
 * detached signature, verifies both with the built-in public key and judges the manifest against the running build's
 * serial. The images are fetched from the version's own release {@code v<version>} ({@link #assetBase}). Nothing about
 * the device is sent: the fetcher adds only a fixed User-Agent and the saved ETag.
 *
 * <ul>
 * <li>404/410 on {@code ota.json}: the channel holds no update file (none published yet, or withdrawn):
 *     {@link Kind#NONE}, shown as "up to date". A 404 on the signature alone is {@link Kind#FAILED}.</li>
 * <li>304 to the saved ETag: {@link Kind#UNCHANGED} (the cached manifest still holds; see {@link #fromCache}).</li>
 * <li>403 or 429 (GitHub's rate limit) on either file: {@link Kind#RATE_LIMITED}.</li>
 * <li>Any other non-200, network error, body over {@link #BODY_MAX}, bad signature, bad layout, or a manifest this
 *     build cannot take ({@code TOO_OLD_TO_UPDATE}, {@code BAD_IMAGE}): {@link Kind#FAILED}.</li>
 * <li>The signature is fetched only after the manifest answered 200 and passed the size check.</li>
 * </ul>
 * An ETag is returned only with a verified manifest, so a later 304 always refers to a manifest that was verified.
 */
public final class OtaCheck {
    private OtaCheck() {}

    /** This repo's releases (each download redirects to the asset host). */
    static final String RELEASES = "https://github.com/nipmarsh/VavaChroma/releases/download/";
    /**
     * The stable channel: a prerelease tagged {@code ota-stable-2} holding only ota.json + ota.json.sig. The first
     * channel, {@code ota-stable}, is read by 1.0.0 only and keeps 1.0.1 for good: a release that needs 1.0.1 there
     * would leave a 1.0.0 with "Could not check for updates" (user decision 2026-12-23).
     */
    public static final String BASE = RELEASES + "ota-stable-2/";
    /** As {@link OtaPolicy}'s version check (the tag is {@code v} + the signed version, as written). */
    private static final Pattern VERSION = Pattern.compile("\\d{1,9}\\.\\d{1,9}\\.\\d{1,9}");
    public static final String JSON_NAME = "ota.json";
    public static final String SIG_NAME = "ota.json.sig";
    /** Largest body accepted for ota.json or its signature. */
    public static final int BODY_MAX = 8192;
    static final int SIG_LEN = 64, PUB_LEN = 32;

    /** NONE: the channel holds no ota.json (404/410): nothing to install; a staged copy and partial files are kept. */
    public enum Kind { UP_TO_DATE, AVAILABLE, FAILED, RATE_LIMITED, UNCHANGED, NONE }

    public interface Fetcher {
        /** GET {@code url}; {@code etag} (may be null) goes in If-None-Match. Redirects are followed by the fetcher. */
        Response get(String url, String etag) throws IOException;
    }

    public static final class Response {
        public final int code;
        public final String etag;
        /** At most {@link #BODY_MAX} + 1 bytes are needed to tell an oversize body. */
        public final byte[] body;
        public final String finalUrl;

        public Response(int code, String etag, byte[] body, String finalUrl) {
            this.code = code;
            this.etag = etag;
            this.body = body;
            this.finalUrl = finalUrl;
        }
    }

    public static final class Result {
        public final Kind kind;
        /** Verified manifest for AVAILABLE / UP_TO_DATE, else null. */
        public final OtaManifest manifest;
        public final byte[] json, sig;
        /** The ETag to save (verified manifest), the saved one for UNCHANGED, else null. */
        public final String etag;

        Result(Kind kind, OtaManifest manifest, byte[] json, byte[] sig, String etag) {
            this.kind = kind;
            this.manifest = manifest;
            this.json = json;
            this.sig = sig;
            this.etag = etag;
        }

        /** A result without a manifest (e.g. RATE_LIMITED for a request held back by the 403/429 day). */
        public static Result of(Kind k) {
            return new Result(k, null, null, null, null);
        }
    }

    /**
     * Where a manifest's images are fetched from: the release {@code v<version>} when the check used {@link #BASE};
     * a test base (debuggable build's override) serves everything itself. Null for a malformed version.
     */
    public static String assetBase(String checkBase, String version) {
        if (!BASE.equals(checkBase)) return checkBase;
        if (version == null || !VERSION.matcher(version).matches()) return null;
        return RELEASES + "v" + version + "/";
    }

    public static Result run(Fetcher f, String base, byte[] pub, int currentSerial, String savedEtag) {
        if (f == null || base == null || pub == null || pub.length != PUB_LEN) return Result.of(Kind.FAILED);
        try {
            Response j = f.get(base + JSON_NAME, savedEtag);
            if (j == null) return Result.of(Kind.FAILED);
            if (j.code == 304) {
                return savedEtag == null ? Result.of(Kind.FAILED) : new Result(Kind.UNCHANGED, null, null, null, savedEtag);
            }
            if (j.code == 403 || j.code == 429) return Result.of(Kind.RATE_LIMITED);
            if (j.code == 404 || j.code == 410) return Result.of(Kind.NONE);      // no update file published
            if (j.code != 200 || !sizeOk(j.body)) return Result.of(Kind.FAILED);

            Response s = f.get(base + SIG_NAME, null);
            if (s == null) return Result.of(Kind.FAILED);
            if (s.code == 403 || s.code == 429) return Result.of(Kind.RATE_LIMITED);
            if (s.code != 200 || !sizeOk(s.body) || s.body.length != SIG_LEN) return Result.of(Kind.FAILED);

            Result r = judge(j.body, s.body, pub, currentSerial);
            return r.manifest == null ? r : new Result(r.kind, r.manifest, r.json, r.sig, j.etag);
        } catch (IOException | RuntimeException e) {
            return Result.of(Kind.FAILED);
        }
    }

    /** The verdict of a cached, previously verified manifest (re-verified here); ETag null. */
    public static Result fromCache(byte[] json, byte[] sig, byte[] pub, int currentSerial) {
        if (json == null || sig == null || pub == null || pub.length != PUB_LEN || !sizeOk(json)) {
            return Result.of(Kind.FAILED);
        }
        try {
            return judge(json, sig, pub, currentSerial);
        } catch (RuntimeException e) {
            return Result.of(Kind.FAILED);
        }
    }

    private static boolean sizeOk(byte[] b) {
        return b != null && b.length > 0 && b.length <= BODY_MAX;
    }

    /** Signature, layout and policy; a manifest is kept only for AVAILABLE / UP_TO_DATE. */
    private static Result judge(byte[] json, byte[] sig, byte[] pub, int currentSerial) {
        OtaManifest m;
        try {
            m = OtaManifest.verified(json, sig, pub);
        } catch (SecurityException | IllegalArgumentException e) {
            return Result.of(Kind.FAILED);
        }
        switch (OtaPolicy.judge(m, currentSerial)) {
            case NEWER:
                return new Result(Kind.AVAILABLE, m, json.clone(), sig.clone(), null);
            case NOT_NEWER:
                return new Result(Kind.UP_TO_DATE, m, json.clone(), sig.clone(), null);
            default:
                return Result.of(Kind.FAILED);
        }
    }
}
