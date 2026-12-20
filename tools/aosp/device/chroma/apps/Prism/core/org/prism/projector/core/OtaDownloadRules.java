package org.prism.projector.core;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * When the update download may run, the order of its steps, and what each answer or failure leads to.
 * It runs only on Wi-Fi or Ethernet, never while something plays (a video or music in an app, or a TV input such as
 * HDMI being watched: the projector's main use; downloading, unpacking 1.8 GB and hashing must not take the CPU or
 * the disk from it) and never in standby; otherwise it pauses and keeps what it has.
 */
public final class OtaDownloadRules {
    /** The steps of one download, in order; {@link #READY} is last. */
    public enum Step { DOWNLOAD_SYSTEM, DOWNLOAD_BOOT, DOWNLOAD_APPLY, GUNZIP_SYSTEM, GUNZIP_BOOT, CHECK, READY }

    /**
     * End codes of the download service's last broadcast. Not texts: the update screen maps them.
     * {@code null} = READY written.
     */
    public static final String ERR_NO_SPACE = "error_no_space";
    public static final String ERR_VERIFY = "error_verify_failed";
    public static final String ERR_FAILED = "download_failed";
    public static final String ERR_CHANGED = "manifest_changed";
    public static final String ERR_STOPPED = "stopped";

    /** Failed requests in a row (no byte received) before the manifest is asked again and the job gives up. */
    public static final int MAX_RETRIES = 5;

    /** What to do with an HTTP answer to an asset request. */
    public enum Reply {
        /** Write the body (200 from byte 0, or 206 at the asked offset). */
        WRITE,
        /** Drop the .part and ask again from 0 (416: our range does not fit the file). Counts as a failure. */
        RESTART,
        /** Ask the signed manifest again: the asset changed (new ETag, Range ignored) or is gone (404/410). */
        RECHECK,
        /** A transient failure (5xx, odd answer): wait and try again. Counts as a failure. */
        RETRY,
        /**
         * GitHub's rate limit (403/429), or a request held back inside the day after one: record the time (when it
         * was an answer), keep the .part, end {@link #ERR_FAILED}; no retry, no manifest re-check.
         */
        RATE_LIMITED
    }

    /** One asset request, sent only when {@link #request} allows it. */
    public interface Request {
        /** Sends the request; returns the HTTP status. */
        int send() throws IOException;

        /** The answer's ETag (after {@link #send}); null if none. */
        String etag();
    }

    /** The outcome of asking the manifest again. */
    public enum Recheck {
        /** Same signed manifest, the asset only changed: start that asset again from 0. */
        GO_ON,
        /** Another release that this build can take: cache it and start the download again on it. */
        NEW_RELEASE,
        /** No release to take any more (same or older, or not for this build): cache it, end {@link #ERR_CHANGED}. */
        GONE,
        /** Could not tell (network, rate limit, bad signature), or the same manifest but its asset is missing. */
        FAILED
    }

    /** Where a failure while unpacking came from. */
    public enum Fault {
        /** The {@code .gz} is not valid gzip or ends early (ZipException, EOFException): it is bad. */
        CORRUPT_INPUT,
        /** Reading the {@code .gz} failed (I/O error): the file may be fine. */
        READ,
        /** Writing the image failed (disk full, I/O error). */
        WRITE
    }

    /** What to do after an unpack fault. */
    public enum UnpackAction {
        /** Delete the {@code .gz} (fetched again next time); end {@link #ERR_VERIFY}. */
        DELETE_GZ,
        /** Keep the {@code .gz}; end {@link #ERR_FAILED}. */
        KEEP_GZ,
        /** Keep the {@code .gz}; count the space again: {@link #ERR_NO_SPACE} when some is missing. */
        KEEP_GZ_CHECK_SPACE
    }

    private OtaDownloadRules() {
    }

    public static boolean mayRun(boolean wifiOrEthernet, boolean mediaPlaying, boolean interactive) {
        return wifiOrEthernet && !mediaPlaying && interactive;
    }

    /**
     * Whether a TV input (HDMI...) is being watched: walking the recent tasks' top activities from the most recent
     * ({@code "package/class"}), Prism's own screens are skipped (its menus are overlays over the picture), except
     * its home screens, which mean nothing is watched; the first other task decides: the TV app = watched.
     * An empty list = not watched (other apps' playback is caught by the audio check). A list that cannot be read
     * (null) = watched: the download waits rather than risk the picture.
     */
    public static boolean tvInUse(List<String> topActivities, String ownPackage, Set<String> homeClasses,
                                  String tvPackage) {
        if (topActivities == null) return true;
        for (String c : topActivities) {
            if (c == null) continue;
            int slash = c.indexOf('/');
            String pkg = slash < 0 ? c : c.substring(0, slash);
            String cls = slash < 0 ? "" : c.substring(slash + 1);
            if (cls.startsWith(".")) cls = pkg + cls;
            if (pkg.equals(ownPackage)) {
                if (homeClasses.contains(cls)) return false;
                continue;
            }
            return pkg.equals(tvPackage);
        }
        return false;
    }

    /** The step after {@code done}; {@link Step#READY} stays {@link Step#READY}. */
    public static Step next(Step done) {
        Step[] all = Step.values();
        int i = done.ordinal();
        return i + 1 < all.length ? all[i + 1] : Step.READY;
    }

    /**
     * An asset answer: {@code code} for a request starting at {@code from}; {@code etagChanged} when the answer's
     * ETag differs from the one saved with the .part ({@link OtaResume#changedOnServer}).
     */
    public static Reply onResponse(int code, long from, boolean etagChanged) {
        if (code == 403 || code == 429) return Reply.RATE_LIMITED;
        if (code == 404 || code == 410) return Reply.RECHECK;
        if (from > 0 && (etagChanged || code == 200)) return Reply.RECHECK;
        if ((code == 200 && from == 0) || (code == 206 && from > 0)) return Reply.WRITE;
        if (code == 416) return Reply.RESTART;
        return Reply.RETRY;
    }

    /**
     * Sends one asset request unless inside the day after a 403/429 ({@link OtaSchedule#requestAllowed}; then nothing
     * is sent and the answer is {@link Reply#RATE_LIMITED}), and reads its answer with {@link #onResponse}.
     *
     * @param rateLimitedAt when GitHub last answered 403/429 (0 = never)
     * @param savedEtag     the ETag saved with the .part (resuming from {@code from > 0})
     */
    public static Reply request(long now, long rateLimitedAt, long from, String savedEtag, Request r)
            throws IOException {
        if (!OtaSchedule.requestAllowed(now, rateLimitedAt)) return Reply.RATE_LIMITED;
        int code = r.send();
        return onResponse(code, from, from > 0 && OtaResume.changedOnServer(savedEtag, r.etag()));
    }

    /** After {@code failures} failed tries in a row: try again, or (the last one) ask the manifest again. */
    public static Reply afterFailures(int failures) {
        return failures >= MAX_RETRIES ? Reply.RECHECK : Reply.RETRY;
    }

    /**
     * @param kind      the new check's result kind
     * @param same      its signed bytes equal the manifest being downloaded
     * @param gaveUp    the recheck comes from a 404/410 or the last failed try (not from a changed ETag): the same
     *                  manifest then cannot help, the job ends
     */
    public static Recheck afterRecheck(OtaCheck.Kind kind, boolean same, boolean gaveUp) {
        if (kind == OtaCheck.Kind.AVAILABLE) {
            if (!same) return Recheck.NEW_RELEASE;
            return gaveUp ? Recheck.FAILED : Recheck.GO_ON;
        }
        if (kind == OtaCheck.Kind.UP_TO_DATE) return Recheck.GONE;
        return Recheck.FAILED;
    }

    public static UnpackAction onUnpackFault(Fault f) {
        switch (f) {
            case CORRUPT_INPUT: return UnpackAction.DELETE_GZ;
            case WRITE: return UnpackAction.KEEP_GZ_CHECK_SPACE;
            default: return UnpackAction.KEEP_GZ;
        }
    }

    /** The end code after a write error (download or unpack), given the space missing counted again. */
    public static String afterWriteError(long missing) {
        return missing > 0 ? ERR_NO_SPACE : ERR_FAILED;
    }
}
