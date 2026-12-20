package org.prism.projector;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.provider.Settings;
import android.util.Log;

import org.prism.projector.core.PersonalizationKeyToneSession;
import org.prism.projector.core.PersonalizationScreensaverSession;
import org.prism.projector.core.PersonalizationTimedSession;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * The stores behind VAVA's Personalization screens: plain Android Settings (no SmcService, nothing here touches the
 * hardware, so none of it goes through HardwareGuard). Every write logs one line {@code write KEY=VALUE result=ok}
 * (or {@code result=failed: reason}) under the tag "Prism". Keys, tables and order are VAVA's (GFSettings
 * custom/CustomFragment, ScreenSaverFragment, TimingScreenSaverFragment, screensaver/DreamBackend).
 *
 * <p>Permissions used (declared in the manifest): WRITE_SETTINGS (Settings.System {@code sound_effects_enabled},
 * {@code screen_off_timeout}), WRITE_SECURE_SETTINGS (Settings.Global {@code gf_screen_saver},
 * {@code customer_screen_saver_timer}, {@code stay_on_while_plugged_in}; Settings.Secure {@code screensaver_*},
 * {@code sleep_timeout}, {@code attentive_timeout}; already there), READ_EXTERNAL_STORAGE and
 * READ_MEDIA_IMAGES (listing and reading /sdcard/ScreenSaver).
 */
final class PersonalizationSettings {
    private PersonalizationSettings() {}

    static final String TAG = "Prism";
    /** What VAVA's amazon alexa row starts (CustomFragment.onChildClick / onRightKeyClick), as an implicit intent. */
    static final String AVS_ACTION = "com.zeasn.avscore.action.AVS_SETTING";
    /** VAVA's picture folder (ScreenSaverFragment.initData). */
    static final String SCREEN_SAVER_DIR = "/sdcard/ScreenSaver";
    static final String SECURE_DREAM_ENABLED = "screensaver_enabled";
    static final String SECURE_DREAM_COMPONENTS = "screensaver_components";
    static final String SECURE_DREAM_ON_SLEEP = "screensaver_activate_on_sleep";
    static final String SECURE_SLEEP_TIMEOUT = "sleep_timeout";
    static final String SECURE_ATTENTIVE_TIMEOUT = "attentive_timeout";
    /** The projector's never-sleep switch (chroma-smc.sh): 7 = AC|USB|wireless, always "plugged" here. */
    static final String GLOBAL_STAY_ON = "stay_on_while_plugged_in";
    static final int STAY_ON_ALWAYS = 7;
    /** Set by chroma_tv_arm.mk in images whose PowerManagerService has the timeout guard. */
    static final String TIMEOUT_GUARD_PROP = "ro.chroma.timeout_guard";
    private static final String DREAM_ACTION = "android.service.dreams.DreamService";
    private static final String DREAM_META = "android.service.dream";

    // -----------------------------------------------------------------------------------------------------------
    // Logged writes
    // -----------------------------------------------------------------------------------------------------------

    private static boolean logged(String what, boolean ok, Exception e) {
        Log.i(TAG, "write " + what + " result=" + (ok ? "ok" : "failed" + (e == null ? "" : ": " + e)));
        return ok;
    }

    static boolean putSystemInt(ContentResolver cr, String key, int value) {
        try {
            return logged(key + "=" + value, Settings.System.putInt(cr, key, value), null);
        } catch (RuntimeException e) {
            return logged(key + "=" + value, false, e);
        }
    }

    static boolean putGlobalInt(ContentResolver cr, String key, int value) {
        try {
            return logged(key + "=" + value, Settings.Global.putInt(cr, key, value), null);
        } catch (RuntimeException e) {
            return logged(key + "=" + value, false, e);
        }
    }

    static boolean putGlobalString(ContentResolver cr, String key, String value) {
        try {
            return logged(key + "=" + value, Settings.Global.putString(cr, key, value), null);
        } catch (RuntimeException e) {
            return logged(key + "=" + value, false, e);
        }
    }

    static boolean putSecureString(ContentResolver cr, String key, String value) {
        try {
            return logged(key + "=" + value, Settings.Secure.putString(cr, key, value), null);
        } catch (RuntimeException e) {
            return logged(key + "=" + value, false, e);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Key Tone
    // -----------------------------------------------------------------------------------------------------------

    static final class KeyTone implements PersonalizationKeyToneSession.Store {
        private final ContentResolver cr;

        KeyTone(Context c) {
            cr = c.getContentResolver();
        }

        @Override
        public int read() {
            return Settings.System.getInt(cr, PersonalizationKeyToneSession.KEY, 1);      // VAVA's default 1
        }

        @Override
        public boolean write(int value) {
            return putSystemInt(cr, PersonalizationKeyToneSession.KEY, value);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Screensaver picture
    // -----------------------------------------------------------------------------------------------------------

    static final class Screensaver implements PersonalizationScreensaverSession.Store {
        private final ContentResolver cr;

        Screensaver(Context c) {
            cr = c.getContentResolver();
        }

        @Override
        public String read() {
            return Settings.Global.getString(cr, PersonalizationScreensaverSession.KEY);
        }

        @Override
        public boolean write(String value) {
            return putGlobalString(cr, PersonalizationScreensaverSession.KEY, value);
        }

        @Override
        public List<String> fileNames() {
            List<String> out = new ArrayList<>();
            File[] files = new File(SCREEN_SAVER_DIR).listFiles();      // null when missing or unreadable: only the default
            if (files != null) {
                for (File f : files) out.add(f.getName());
            }
            return out;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Timed screensaver (and VAVA's DreamBackend, kept to what the screen uses)
    // -----------------------------------------------------------------------------------------------------------

    /** One installed screensaver (DreamBackend.DreamInfo). */
    static final class Dream {
        CharSequence caption;
        ComponentName component;
        ComponentName settings;
    }

    static final class Timed implements PersonalizationTimedSession.Store {
        private final Activity activity;
        private final ContentResolver cr;
        /** VAVA starts each screensaver's own settings screen when a time is chosen; the test hook does not. */
        boolean launchSettings = true;

        Timed(Activity a) {
            activity = a;
            cr = a.getContentResolver();
        }

        @Override
        public int readIndex() {
            return Settings.Global.getInt(cr, PersonalizationTimedSession.KEY_INDEX, 0);
        }

        @Override
        public int readTimeout() {
            return Settings.System.getInt(cr, PersonalizationTimedSession.KEY_TIMEOUT,
                    PersonalizationTimedSession.DEFAULT_TIMEOUT_MS);
        }

        @Override
        public String readDreamEnabled() {
            return Settings.Secure.getString(cr, SECURE_DREAM_ENABLED);
        }

        @Override
        public String readDreamComponents() {
            return Settings.Secure.getString(cr, SECURE_DREAM_COMPONENTS);
        }

        @Override
        public boolean writeIndex(int index) {
            return putGlobalInt(cr, PersonalizationTimedSession.KEY_INDEX, index);
        }

        @Override
        public boolean writeTimeout(int ms) {
            return putSystemInt(cr, PersonalizationTimedSession.KEY_TIMEOUT, ms);
        }

        @Override
        public boolean restoreDream(String enabled, String components) {
            boolean ok = putSecureString(cr, SECURE_DREAM_ENABLED, enabled);
            ok &= putSecureString(cr, SECURE_DREAM_COMPONENTS, components);
            return ok;
        }

        /** VAVA's TimingScreenSaverFragment.setScreenSaverState. */
        @Override
        public boolean applyScreensaver(boolean on) {
            boolean ok = true;
            if (!on) {
                if (isEnabled()) {
                    ok &= setActiveDream(null);
                    ok &= setEnabled(false);
                }
                return ok;
            }
            for (Dream d : dreams(activity)) {
                if (d == null) continue;
                if (d.settings != null && launchSettings) {
                    try {
                        activity.startActivity(new Intent().setComponent(d.settings));
                    } catch (RuntimeException e) {
                        Log.w(TAG, "screensaver settings " + d.settings.flattenToShortString() + " not started: " + e);
                    }
                }
                if (!isEnabled()) ok &= setEnabled(true);
                if (!Objects.equals(activeDream(activity), d.component)) ok &= setActiveDream(d.component);
            }
            return ok;
        }

        /** See {@link PersonalizationTimedSession.Store#keepAwake}: stay-on 0 only with an armed dream. */
        @Override
        public boolean keepAwake(boolean timed) {
            ComponentName dream = timed && isEnabled() ? installedDream(activity) : null;
            if (timed && dream == null) {
                Log.w(TAG, "timed screensaver: no enabled, installed dream; the screen stays on");
            }
            if (dream != null && !timeoutGuard()) {
                Log.w(TAG, "timed screensaver: this image has no timeout guard (" + TIMEOUT_GUARD_PROP
                        + " != 1); the screen stays on");
                dream = null;
            }
            if (dream == null) return putGlobalInt(cr, GLOBAL_STAY_ON, STAY_ON_ALWAYS);
            boolean ok = putSecureString(cr, SECURE_DREAM_ON_SLEEP, "1");
            ok &= putSecureString(cr, SECURE_SLEEP_TIMEOUT, "-1");
            ok &= putSecureString(cr, SECURE_ATTENTIVE_TIMEOUT, "-1");
            if (!ok) {
                putGlobalInt(cr, GLOBAL_STAY_ON, STAY_ON_ALWAYS);       // the dream is not armed: never sleep
                return false;
            }
            return putGlobalInt(cr, GLOBAL_STAY_ON, 0);
        }

        /** The image's PowerManagerService never dozes or sleeps on a timeout (frameworks-base.diff, chroma). */
        private static boolean timeoutGuard() {
            return "1".equals(android.os.SystemProperties.get(TIMEOUT_GUARD_PROP, ""));
        }

        /** DreamBackend.isEnabled: the stored value is exactly 1, an unset key follows config_dreamsEnabledByDefault. */
        private boolean isEnabled() {
            return Settings.Secure.getInt(cr, SECURE_DREAM_ENABLED, dreamsEnabledByDefault() ? 1 : 0) == 1;
        }

        private boolean setEnabled(boolean on) {
            return putSecureString(cr, SECURE_DREAM_ENABLED, on ? "1" : "0");
        }

        private boolean setActiveDream(ComponentName c) {
            return putSecureString(cr, SECURE_DREAM_COMPONENTS, c == null ? null : c.flattenToString());
        }
    }

    /** config_dreamsEnabledByDefault of the platform (false when it cannot be read). */
    private static boolean dreamsEnabledByDefault() {
        Resources r = Resources.getSystem();
        int id = r.getIdentifier("config_dreamsEnabledByDefault", "bool", "android");
        try {
            return id != 0 && r.getBoolean(id);
        } catch (Resources.NotFoundException e) {
            return false;
        }
    }

    /** The first screensaver of Settings.Secure {@code screensaver_components}, else the platform default (as the dream service answers). */
    static ComponentName activeDream(Context c) {
        String raw = Settings.Secure.getString(c.getContentResolver(), SECURE_DREAM_COMPONENTS);
        PackageManager pm = c.getPackageManager();
        if (raw != null) {
            for (String part : raw.split(",")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (cn == null) continue;
                try {
                    pm.getServiceInfo(cn, 0);
                    return cn;                              // the first one that exists
                } catch (PackageManager.NameNotFoundException e) {
                    // not installed any more: skipped, as the dream service does
                }
            }
        }
        return defaultDream();
    }

    /**
     * The dream the dream service would start: the first installed one of {@code screensaver_components}, else the
     * platform default when installed; null when none is installed (then stay-on keeps 7: no timeout at all; the
     * framework patch would only keep the screen on at each timeout, never doze or sleep).
     */
    static ComponentName installedDream(Context c) {
        ComponentName cn = activeDream(c);
        if (cn == null) return null;
        try {
            c.getPackageManager().getServiceInfo(cn, 0);
            return cn;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** config_dreamsDefaultComponent of the platform, or null. */
    static ComponentName defaultDream() {
        Resources r = Resources.getSystem();
        int id = r.getIdentifier("config_dreamsDefaultComponent", "string", "android");
        if (id == 0) return null;
        try {
            String s = r.getString(id);
            return s == null || s.isEmpty() ? null : ComponentName.unflattenFromString(s);
        } catch (Resources.NotFoundException e) {
            return null;
        }
    }

    /** VAVA's DreamBackend.getDreamInfos: every service that answers the dream action, the default first, then by name. */
    static List<Dream> dreams(Context c) {
        PackageManager pm = c.getPackageManager();
        final ComponentName def = defaultDream();
        List<ResolveInfo> found = pm.queryIntentServices(new Intent(DREAM_ACTION), PackageManager.GET_META_DATA);
        List<Dream> out = new ArrayList<>(found.size());
        for (ResolveInfo ri : found) {
            if (ri.serviceInfo == null) continue;
            Dream d = new Dream();
            d.caption = ri.loadLabel(pm);
            d.component = new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name);
            d.settings = settingsComponent(pm, ri.serviceInfo);
            out.add(d);
        }
        Collections.sort(out, new Comparator<Dream>() {
            private String key(Dream d) {
                return (d.component.equals(def) ? "0" : "1") + d.caption;
            }

            @Override
            public int compare(Dream a, Dream b) {
                return key(a).compareTo(key(b));
            }
        });
        return out;
    }

    /** DreamBackend.getSettingsComponentName: the settingsActivity of the service's {@code <dream>} meta-data. */
    private static ComponentName settingsComponent(PackageManager pm, ServiceInfo si) {
        XmlResourceParser parser = null;
        try {
            parser = si.loadXmlMetaData(pm, DREAM_META);
            if (parser == null) {
                Log.w(TAG, "screensaver " + si.packageName + ": no " + DREAM_META + " meta-data");
                return null;
            }
            int type;
            while ((type = parser.next()) != XmlResourceParser.END_DOCUMENT && type != XmlResourceParser.START_TAG) {
                // skip to the first tag
            }
            if (!"dream".equals(parser.getName())) {
                Log.w(TAG, "screensaver " + si.packageName + ": meta-data does not start with the dream tag");
                return null;
            }
            String name = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "settingsActivity");
            if (name == null) return null;
            if (name.indexOf('/') < 0) name = si.packageName + "/" + name;
            return ComponentName.unflattenFromString(name);
        } catch (Exception e) {
            Log.w(TAG, "screensaver " + si.packageName + ": settings not read: " + e);
            return null;
        } finally {
            if (parser != null) parser.close();
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The amazon alexa row
    // -----------------------------------------------------------------------------------------------------------

    /** True when some installed activity answers VAVA's AVS settings action (the row is shown only then). */
    static boolean alexaPresent(Context c) {
        return c.getPackageManager().resolveActivity(new Intent(AVS_ACTION), 0) != null;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Read-only status line
    // -----------------------------------------------------------------------------------------------------------

    /** One logcat line with every value this menu touches (tools/projector-check.sh stage3 personalization reads it). */
    static String statusLine(Context c) {
        ContentResolver cr = c.getContentResolver();
        return "personalization status key_tone=" + Settings.System.getInt(cr, PersonalizationKeyToneSession.KEY, 1)
                + " screensaver=" + Settings.Global.getString(cr, PersonalizationScreensaverSession.KEY)
                + " timer_index=" + Settings.Global.getInt(cr, PersonalizationTimedSession.KEY_INDEX, 0)
                + " screen_off_timeout=" + Settings.System.getInt(cr, PersonalizationTimedSession.KEY_TIMEOUT,
                        PersonalizationTimedSession.DEFAULT_TIMEOUT_MS)
                + " dream_enabled=" + Settings.Secure.getString(cr, SECURE_DREAM_ENABLED)
                + " dream_components=" + Settings.Secure.getString(cr, SECURE_DREAM_COMPONENTS)
                + " stay_on=" + Settings.Global.getString(cr, GLOBAL_STAY_ON)
                + " dream_on_sleep=" + Settings.Secure.getString(cr, SECURE_DREAM_ON_SLEEP)
                + " home=" + Settings.Global.getString(cr, "chroma_home")
                + " alexa=" + (alexaPresent(c) ? "present" : "missing");
    }
}
