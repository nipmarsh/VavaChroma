package org.prism.projector;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import org.prism.projector.core.InputCards;
import org.prism.projector.core.InputIds;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The "HDMI connected" card swap for other home screens (Projectivy), ported from VavaMenu's MenuApp: for each bar
 * input exactly one of its two launcher aliases is enabled, the plain card or the connected card
 * ({@link InputCards}: connected = TIF state 0). VavaMenu was persistent and kept a TvInputCallback; Prism is not, so
 * three triggers do the same job, each a full sync from TIF:
 * <ul>
 *   <li>{@code android.smc.action.HDMI_PLUGGED} (VAVA's SmcService MonitorService, on each plug edge). Implicit:
 *       etc/sysconfig-prism.xml allows it to reach this manifest receiver. Any app could send it, so its extras are
 *       never read: it only makes Prism re-read TIF (now and once more {@link #RETRY_MS} later, in case Prism's TIF
 *       cache lags), never switch anything.</li>
 *   <li>{@code BOOT_COMPLETED}: full sync; when the inputs are not registered yet, a TvInputCallback re-syncs as they
 *       come (at most {@link #BOOT_WAIT_MS}). Best effort: the receiver has finished by then (a broadcast may not be
 *       held that long), so a cached Prism process may miss it; the Home-press sync covers that.</li>
 *   <li>Every Home press ({@link HomeForwarder#forward}): full sync, so the cards are right whenever a launcher
 *       shows.</li>
 * </ul>
 * Only an alias whose effective state differs is written (DEFAULT counts as the manifest's value; the manifest's value
 * is written back as DEFAULT). DONT_KILL_APP: Prism keeps running.
 */
public class InputCardsReceiver extends BroadcastReceiver {
    static final String TAG = "PrismCards";
    private static final long BOOT_WAIT_MS = 60_000;
    private static final long RETRY_MS = 1_500;

    private static HandlerThread thread;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        final Context app = context.getApplicationContext();
        if (InputCards.ACTION_PLUGGED.equals(action)) {
            Log.i(TAG, "plugged: sync");
            final PendingResult pr = goAsync();
            worker().post(() -> {
                try {
                    sync(app);
                } finally {
                    pr.finish();
                }
            });
            worker().postDelayed(() -> sync(app), RETRY_MS);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            final PendingResult pr = goAsync();
            worker().post(() -> {
                try {
                    sync(app);
                } finally {
                    pr.finish();
                }
                waitForInputs(app);
            });
        }
    }

    /** Full sync from TIF, off the caller's thread (Home presses). */
    static void syncLater(Context c) {
        final Context app = c.getApplicationContext();
        worker().post(() -> sync(app));
    }

    private static synchronized Handler worker() {
        if (thread == null) {
            thread = new HandlerThread("PrismCards");
            thread.start();
        }
        return new Handler(thread.getLooper());
    }

    /** Worker thread. Reads every bar input's TIF state and applies the cards. Never throws. */
    private static void sync(Context c) {
        try {
            Map<Integer, Integer> tif = new HashMap<>();
            TvInputManager tim = c.getSystemService(TvInputManager.class);
            if (tim != null) {
                Set<String> known = known(tim);
                for (int n : InputIds.BAR) {
                    String id = InputIds.tifId(n);
                    if (known.contains(id)) tif.put(n, tim.getInputState(id));
                }
            }
            apply(c, InputCards.cards(tif));
        } catch (RuntimeException e) {
            Log.w(TAG, "cards sync failed: " + e);
        }
    }

    private static void apply(Context c, Iterable<InputCards.Card> cards) {
        PackageManager pm = c.getPackageManager();
        StringBuilder changed = new StringBuilder();
        for (InputCards.Card card : cards) {
            ComponentName cn = new ComponentName(c.getPackageName(), c.getPackageName() + card.alias);
            int cur = pm.getComponentEnabledSetting(cn);
            boolean on = cur == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? card.manifestEnabled
                    : cur == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
            if (on == card.enabled) continue;
            int want = card.enabled == card.manifestEnabled ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    : card.enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP);
            changed.append(' ').append(card);
        }
        Log.i(TAG, "cards" + (changed.length() == 0 ? " unchanged" : changed.toString()));
    }

    /**
     * After boot: if some bar input is not in TIF yet (MediaTek's TV input service registers late), re-sync after each
     * one is added (delayed: TIF first reports a new input as connected) or changes state, for at most BOOT_WAIT_MS,
     * then stop listening. Worker thread. Never throws.
     */
    private static void waitForInputs(Context c) {
        try {
            final TvInputManager tim = c.getSystemService(TvInputManager.class);
            if (tim == null || missing(tim) == 0) return;
            final Handler h = worker();
            final TvInputManager.TvInputCallback cb = new TvInputManager.TvInputCallback() {
                @Override public void onInputAdded(String inputId) {
                    if (InputIds.number(inputId) != InputIds.NONE) h.postDelayed(() -> sync(c), RETRY_MS);
                }

                @Override public void onInputStateChanged(String inputId, int state) {
                    if (InputIds.number(inputId) != InputIds.NONE) sync(c);
                }
            };
            Log.i(TAG, "waiting for " + missing(tim) + " inputs");
            tim.registerCallback(cb, h);
            h.postDelayed(() -> {
                try {
                    tim.unregisterCallback(cb);
                } catch (RuntimeException e) {
                    Log.w(TAG, "cards wait end: " + e);
                }
                sync(c);
            }, BOOT_WAIT_MS);
        } catch (RuntimeException e) {
            Log.w(TAG, "cards wait failed: " + e);
        }
    }

    private static Set<String> known(TvInputManager tim) {
        Set<String> known = new HashSet<>();
        for (TvInputInfo info : tim.getTvInputList()) known.add(info.getId());
        return known;
    }

    private static int missing(TvInputManager tim) {
        Set<String> known = known(tim);
        int m = 0;
        for (int n : InputIds.BAR) if (!known.contains(InputIds.tifId(n))) m++;
        return m;
    }
}
