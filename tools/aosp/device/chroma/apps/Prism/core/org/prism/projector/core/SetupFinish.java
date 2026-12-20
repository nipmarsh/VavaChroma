package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;

/** The writes of the setup's Complete, in order, each isolated: one failing write never stops the others. */
public final class SetupFinish {
    public interface Writes {
        boolean zone(String zoneId);
        boolean mtk();
        boolean provisioned();
        boolean setup();
        boolean tvSetup();
        boolean lastChannel();
        boolean done();
    }

    private SetupFinish() {
    }

    /** Dry-run writes: each one only reports its name to {@code log} ("setup dry ..."); nothing is written or disabled. */
    public static Writes dry(java.util.function.Consumer<String> log) {
        return new Writes() {
            private boolean say(String s) { log.accept("setup dry " + s); return true; }
            public boolean zone(String zoneId) { return say("zone " + zoneId); }
            public boolean mtk() { return say("mtk g_time__dt_sync_with_ts=0"); }
            public boolean provisioned() { return say("device_provisioned=1"); }
            public boolean setup() { return say("user_setup_complete=1"); }
            public boolean tvSetup() { return say("tv_user_setup_complete=1"); }
            public boolean lastChannel() { return say("general_last_channel=0"); }
            public boolean done() { return say("prism_setup_done=1"); }
        };
    }

    /** Runs all writes in order; returns the names of those that failed (false or thrown). */
    public static List<String> run(Writes w, String zoneId) {
        List<String> failed = new ArrayList<>();
        try { if (!w.zone(zoneId)) failed.add("zone"); } catch (Throwable t) { failed.add("zone"); }
        try { if (!w.mtk()) failed.add("mtk"); } catch (Throwable t) { failed.add("mtk"); }
        try { if (!w.provisioned()) failed.add("provisioned"); } catch (Throwable t) { failed.add("provisioned"); }
        try { if (!w.setup()) failed.add("setup"); } catch (Throwable t) { failed.add("setup"); }
        try { if (!w.tvSetup()) failed.add("tvSetup"); } catch (Throwable t) { failed.add("tvSetup"); }
        try { if (!w.lastChannel()) failed.add("lastChannel"); } catch (Throwable t) { failed.add("lastChannel"); }
        try { if (!w.done()) failed.add("done"); } catch (Throwable t) { failed.add("done"); }
        return failed;
    }
}
