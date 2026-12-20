package org.chroma.compat;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.content.Intent;
import android.util.Log;

import com.smc.gf.setting.bean.RightChildInfo;

import java.util.List;

/**
 * VAVA Settings (GFSettings), Personalization page: adds an "Interface" item that opens the home screen
 * choice (Prism's PersonalizationInterfaceActivity). Called from CustomFragment.initData() and onChildClick(),
 * where patch-vava-apks.sh (compat/hook-gfsettings.py) adds the calls. Only loaded in GFSettings.
 */
public final class SettingsHook {
    private static RightChildInfo item;
    private static ContentObserver observer;

    private SettingsHook() {}

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private static String display(Context c) {
        String home = Settings.Global.getString(c.getContentResolver(), "chroma_home");
        // the HomeChoice rule (Prism's core): Projectivy only when chosen and installed; unset, a stored "vava",
        // unknown or missing all mean Prism
        return "projectivy".equals(home) && installed(c, "com.spocky.projengmenu") ? "Projectivy" : "Prism";
    }

    /**
     * fragment: the page (CustomFragment). VAVA's page reads its values only when it is built, so after a
     * switch the item kept the old home screen: watch the choice and redraw the list when it changes.
     */
    public static void addInterfaceItem(Context c, List<Object> list, Object fragment) {
        if (c == null || list == null) return;
        // VAVA wrote this entry's name in lower case in some languages; the brand is "Amazon Alexa"
        for (Object o : list) {
            if (o instanceof RightChildInfo && "amazon alexa".equals(((RightChildInfo) o).getLabel())) {
                ((RightChildInfo) o).setLabel("Amazon Alexa");
            }
        }
        RightChildInfo i = new RightChildInfo();
        i.setShowTitleImage(false);
        i.setShowSwitch(false);
        i.setShowForward(true);
        i.setShowDisplay(true);
        i.setLabel("Interface");
        i.setDisplay(display(c));
        list.add(i);
        item = i;
        watch(c.getApplicationContext(), i, fragment);
    }

    private static void watch(final Context app, final RightChildInfo i, final Object fragment) {
        if (observer != null) {
            app.getContentResolver().unregisterContentObserver(observer);
        }
        observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                i.setDisplay(display(app));
                try {
                    // RightBaseFragment.adapter, a RecyclerView adapter
                    java.lang.reflect.Field f = Class.forName("com.smc.gf.setting.base.RightBaseFragment")
                            .getDeclaredField("adapter");
                    f.setAccessible(true);
                    Object a = f.get(fragment);
                    if (a != null) {
                        a.getClass().getMethod("notifyDataSetChanged").invoke(a);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Log.w("ChromaCompat", "cannot refresh the Interface item", e);
                }
            }
        };
        app.getContentResolver().registerContentObserver(
                Settings.Global.getUriFor("chroma_home"), false, observer);
    }

    /** True when the clicked item is ours (the page then does nothing else). */
    public static boolean onClick(Context c, List<Object> list, int position) {
        if (c == null || list == null || item == null || position < 0 || position >= list.size()
                || list.get(position) != item) {
            return false;
        }
        try {
            c.startActivity(new Intent().setClassName("org.prism.projector",
                    "org.prism.projector.PersonalizationInterfaceActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Log.w("ChromaCompat", "cannot open the home screen choice", e);
        }
        return true;
    }
}
