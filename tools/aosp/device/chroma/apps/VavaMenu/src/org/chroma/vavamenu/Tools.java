package org.chroma.vavamenu;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** What each tool opens. Same targets as the VAVA home screen (com.appo.launcher6) used. */
final class Tools {
    static final String TAG = "VavaMenu";

    /** The TV app's input numbers, as the VAVA home screen sends them (HDMIInputService/HWn). */
    static final int HDMI1 = 7, HDMI2 = 6, HDMI3 = 5, AV = 2;

    static final String STORE = "cn.zeasn.sunvalley.mtk9669.vstoresubclient";
    /** Prism Files (in Prism), started by component. */
    static final String FILES = "org.prism.projector";
    static final String SETTINGS = "com.smc.gf.setting";
    /** Our own projector settings app (Prism). */
    static final String PRISM = "org.prism.projector";

    private Tools() {}

    static void open(Context c, String tool) {
        switch (tool) {
            case "hdmi1": openInput(c, HDMI1); break;
            case "hdmi2": openInput(c, HDMI2); break;
            case "hdmi3": openInput(c, HDMI3); break;
            case "av": openInput(c, AV); break;
            case "help":
                start(c, new Intent().setComponent(
                        new ComponentName(SETTINGS, SETTINGS + ".about.policy.HelpActivity")));
                break;
            case "apps": start(c, new Intent("android.settings.MANAGE_APPLICATIONS_SETTINGS")); break;
            case "store": openApp(c, STORE); break;
            case "files":
                start(c, new Intent().setComponent(new ComponentName(FILES, FILES + ".FilesActivity")));
                break;
            case "settings":
                start(c, new Intent().setComponent(new ComponentName(PRISM, PRISM + ".MainActivity")));
                break;
            case "system": start(c, new Intent("android.settings.SETTINGS")); break;
            default: Log.w(TAG, "unknown tool " + tool);
        }
    }

    /** Opens one input directly, without the source search (the TV app's input panel does the switch). */
    static void openInput(Context c, int source) {
        start(c, new Intent("com.android.tv.action.VIEW_INPUTS").putExtra("showSourceId", source));
    }

    static void openApp(Context c, String pkg) {
        Intent i = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) { Log.w(TAG, pkg + " is not installed"); return; }
        start(c, i);
    }

    static void start(Context c, Intent i) {
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "cannot open " + i, e);
        }
    }
}
