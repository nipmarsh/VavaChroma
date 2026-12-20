package org.prism.projector;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * LOCKED_BOOT_COMPLETED (direct boot): asks for {@link OtaBootCoolJob} as early as the system lets Prism, since
 * BOOT_COMPLETED can reach Prism too late (v18's first start: restart 9 s after boot_completed, the broadcast still on
 * other apps). Only the ask: no storage, no setting, no hardware call. The job is not direct-boot aware (its state is in
 * credential storage), so the system runs it once the user is unlocked, at once on this projector.
 */
public class BootCoolEarlyReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null || !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(i.getAction())) return;
        OtaBootCoolJob.scheduleOnce(c);
    }
}
