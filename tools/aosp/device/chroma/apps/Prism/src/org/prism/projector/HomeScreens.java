package org.prism.projector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import org.prism.projector.core.HomeChoice;

/** The home screen choice as the Interface screens read it: installed checks, the current target, its label. */
final class HomeScreens {
    static final String PROJECTIVY_PKG = "com.spocky.projengmenu";
    static final String APTOIDE_PKG = "cm.aptoidetv.pt";

    private HomeScreens() {}

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    static String chosen(Context c) {
        return Settings.Global.getString(c.getContentResolver(), "chroma_home");
    }

    /** The home screen the Home key opens now (core rule: unset, unknown, a stored "vava" or a missing choice means Prism). */
    static HomeChoice.Target target(Context c) {
        return HomeChoice.target(chosen(c), installed(c, PROJECTIVY_PKG), false);
    }

    static String label(Context c) {
        switch (target(c)) {
            case PROJECTIVY: return c.getString(R.string.home_choice_projectivy);
            default: return c.getString(R.string.home_choice_prism);
        }
    }
}
