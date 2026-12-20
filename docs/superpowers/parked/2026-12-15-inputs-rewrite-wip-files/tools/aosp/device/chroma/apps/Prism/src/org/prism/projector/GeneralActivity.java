package org.prism.projector;

import android.app.Activity;
import android.app.AlarmManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import com.android.internal.app.LocalePicker;

import org.prism.projector.core.GeneralBootChannelSession;
import org.prism.projector.core.GeneralClockSession;
import org.prism.projector.core.GeneralLanguageSession;
import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.GeneralSwitchSession;
import org.prism.projector.core.GeneralTimeZoneSession;
import org.prism.projector.core.GeneralTimerSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * VAVA's General menu (GFSettings GeneralFragment and its sub-screens) as a right side panel over the live picture.
 * Each VAVA fragment is a screen of this activity, shown in the same panel with its own title; Back goes to the
 * screen before (focus on the row that opened it), and closes from the General list.
 * <ul>
 * <li>General: Booting/Shutdown Settings ›, Language Settings › (the language in use), Time Settings ›, Auto-switch
 *     Signal Source (switch), Eye protection switch (switch, with VAVA's description box), Restore Factory Settings
 *     (shown, cannot be chosen: factory reset is never done by Prism), Bluetooth mouse switch (switch; only when the
 *     VAVA Remote is connected, as VAVA's).</li>
 * <li>Booting/Shutdown Settings: Default Boot Channel ›, Shutdown timer › (the timer in use), Shutdown light effect.</li>
 * <li>Default Boot Channel, Shutdown timer, Language Settings, Time Zone Setting: lists with VAVA's check mark.</li>
 * <li>Time Settings: Time Zone Setting › (GMT text of the zone in use), 24-hour clock (switch).</li>
 * </ul>
 * Keys as VAVA's: Up/Down move, OK chooses (a switch animates 200 ms and writes at its end), Right = OK on rows with
 * the forward arrow and nothing elsewhere, Left nothing, Back one screen back. Nothing is written on open or Back. All
 * values are plain Android ones (Settings.Global / Settings.System, AlarmManager.setTimeZone, LocalePicker); the
 * shutdown timer only starts VAVA's own PowerMenu TimerService, as VAVA's screen does. No SmcService write.
 * VAVA's hidden key sequences on the General list (they open VAVA's factory/sales apps) are deliberately not copied.
 *
 * <p>Test hook (tools/projector-check.sh stage3 general, through the alias .GeneralHook that needs
 * WRITE_SECURE_SETTINGS): {@code --es set auto_switch|eye_protection|light_effect|clock24 --ei value 0|1},
 * {@code --es set boot_channel --ei value 0..5}, {@code --es set time_zone --es zone <id of VAVA's list>}; then
 * {@code --ez undo true} puts back the values read just before that change. {@code --ez status true} logs the
 * read-only status line again. The shutdown timer and the language are refused through the hook.
 */
public class GeneralActivity extends Activity implements HardwareGuard.Listener {
    private static final int ROOT = 0, MACHINE = 1, BOOT = 2, TIMER = 3, LANGUAGE = 4, TIME = 5, ZONE = 6;
    private static final int[] TITLES = {R.string.general_title, R.string.general_booting, R.string.general_boot_channel,
        R.string.general_timer, R.string.general_language_title, R.string.general_time_title, R.string.general_zone_title};
    /** VAVA LanguageFragment / RightBaseFragment.getLanguageStr: language_values tag -> str_language_* */
    private static final String[] LANG_TAGS = {"en-US", "zh-TW", "de-DE", "fr-FR", "it-IT", "ar-EG", "es-ES", "ja-JP", "pt-PT"};
    private static final int[] LANG_LABELS = {R.string.general_lang_en, R.string.general_lang_zh, R.string.general_lang_de,
        R.string.general_lang_fr, R.string.general_lang_it, R.string.general_lang_ar, R.string.general_lang_es,
        R.string.general_lang_jp, R.string.general_lang_pt};
    private static final String TIMER_ACTION = "com.smc.gf.power.timer_service";
    private static final String TIMER_PACKAGE = "com.smc.gf.powermenu";
    private static final String TIMER_EXTRA = "timer-service";
    private static final String STATE_STACK = "general_stack";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<int[]> stack = new ArrayList<>();      // {screen, row focused when the next screen opened}
    private final List<GeneralRows.Row> rows = new ArrayList<>();
    private final GeneralBtMouse mouse = new GeneralBtMouse();
    private GeneralStore store;
    private HardwareGuard guard;
    private Ui.Panel panel;
    private int screen = -1;
    private boolean mouseOpen;
    private boolean closing;

    // sessions of the screen on show (read when it opens)
    private GeneralSwitchSession autoSwitch, eye, light;
    private GeneralBootChannelSession boot;
    private GeneralTimerSession timer;
    private GeneralLanguageSession language;
    private GeneralClockSession clock;
    private GeneralTimeZoneSession zone;
    private GeneralZones.Zone[] zones;

    // test hook: the undo of the last change made through it
    private BooleanSupplier hookUndo;
    private String hookKey;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SettingsStore(getContentResolver());
        guard = HardwareGuard.get(this);
        int[] saved = b == null ? null : b.getIntArray(STATE_STACK);
        if (saved != null && saved.length >= 2 && saved.length % 2 == 0) {
            for (int i = 0; i < saved.length; i += 2) stack.add(new int[] {saved[i], saved[i + 1]});
        } else {
            stack.add(new int[] {ROOT, 0});
        }
        int[] top = stack.get(stack.size() - 1);
        show(top[0], top[1]);
        logStatus("general screen opened");
        if (b == null && viaHook(getIntent())) hook(getIntent());      // not again after a re-create (locale change)
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        int[] s = new int[stack.size() * 2];
        for (int i = 0; i < stack.size(); i++) {
            s[2 * i] = stack.get(i)[0];
            s[2 * i + 1] = i == stack.size() - 1 ? focusedRow() : stack.get(i)[1];
        }
        out.putIntArray(STATE_STACK, s);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) hook(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);      // passive only: keeps the temperature lines coming while the menu is open
    }

    @Override
    protected void onStop() {
        guard.stop(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        closeMouse();
        super.onDestroy();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Screens
    // ---------------------------------------------------------------------------------------------------------

    private void show(int s, int focus) {
        if (s != ROOT) closeMouse();        // VAVA: GeneralFragment.onDestroyView -> BtMouseUtil.exit
        screen = s;
        rows.clear();
        panel = Ui.sidePanel(this, TITLES[s]);
        switch (s) {
            case ROOT: buildRoot(); break;
            case MACHINE: buildMachine(); break;
            case BOOT: buildBoot(); break;
            case TIMER: buildTimer(); break;
            case LANGUAGE: buildLanguage(); break;
            case TIME: buildTime(); break;
            default: buildZones(); break;
        }
        final Ui.Description description = Ui.description(panel);
        for (int i = 0; i < rows.size(); i++) {
            final int at = i;
            GeneralRows.Row r = rows.get(i);
            panel.list.addView(r.view);
            r.view.setOnFocusChangeListener((v, has) -> {
                // VAVA GeneralFragment: only the eye protection row (position 4) has a description
                if (has && screen == ROOT && at == 4) description.focus(v, R.string.general_desc_eye);
                else if (has) description.hide();
            });
        }
        focusRow(focus);
    }

    private void focusRow(int i) {
        if (rows.isEmpty()) return;
        int at = Math.max(0, Math.min(i, rows.size() - 1));
        if (!rows.get(at).view.isFocusable()) at = 0;
        while (at < rows.size() && !rows.get(at).view.isFocusable()) at++;
        if (at >= rows.size()) return;
        final View v = rows.get(at).view;
        v.requestFocus();
        panel.scroll.post(() -> v.requestRectangleOnScreen(new android.graphics.Rect(0, 0, v.getWidth(), v.getHeight()), true));
    }

    private int focusedRow() {
        View f = getCurrentFocus();
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).view == f) return i;
        return 0;
    }

    private void open(int s, int focus) {
        stack.get(stack.size() - 1)[1] = focusedRow();
        stack.add(new int[] {s, focus});
        show(s, focus);
    }

    /** Rebuilds the screen on show with fresh values (after a hook write). */
    private void refresh() {
        show(screen, focusedRow());
    }

    private GeneralRows.Row add(GeneralRows.Row r) {
        rows.add(r);
        return r;
    }

    // General (VAVA GeneralFragment, array_general_menu)
    private void buildRoot() {
        autoSwitch = new GeneralSwitchSession(store, GeneralSwitchSession.AUTO_SWITCH, 0);
        eye = new GeneralSwitchSession(store, GeneralSwitchSession.EYE_PROTECTION, 1);
        add(GeneralRows.forward(this, getText(R.string.general_booting), null)).view.setOnClickListener(v -> open(MACHINE, 0));
        add(GeneralRows.forward(this, getText(R.string.general_language_row), languageStr(store.get(GeneralStore.GLOBAL,
                GeneralLanguageSession.KEY)))).view.setOnClickListener(v -> open(LANGUAGE, 0));
        add(GeneralRows.forward(this, getText(R.string.general_time_row), null)).view.setOnClickListener(v -> open(TIME, 0));
        addSwitch(R.string.general_auto_switch, autoSwitch);
        addSwitch(R.string.general_eye, eye);
        add(GeneralRows.disabled(this, getText(R.string.general_factory)));     // excluded: factory reset
        if (!mouseOpen) mouseOpen = mouse.init(this);
        if (mouseOpen) {
            final GeneralRows.Row r = add(GeneralRows.toggle(this, getText(R.string.general_bt_mouse), false));
            r.view.setOnClickListener(v -> r.toggle.toggle(() -> {
                boolean ok = mouse.set(r.toggle.isOn());
                Log.i(HardwareGuard.TAG, "general write bt_mouse=" + (r.toggle.isOn() ? 1 : 0) + " result=" + (ok ? "ok" : "not ready"));
            }));
        }
    }

    private void addSwitch(int label, GeneralSwitchSession s) {
        final GeneralRows.Row r = add(GeneralRows.toggle(this, getText(label), s.open()));
        r.view.setOnClickListener(v -> r.toggle.toggle(() -> {
            boolean on = r.toggle.isOn();
            boolean ok = s.set(on);
            logWrite(s.key(), on ? "1" : "0", ok);
            if (!ok) r.toggle.set(s.isOn());
        }));
    }

    // Booting/Shutdown Settings (VAVA MachineFragment, array_booting_setting_menu)
    private void buildMachine() {
        timer = new GeneralTimerSession(store, this::sendTimer, System::currentTimeMillis);
        light = new GeneralSwitchSession(store, GeneralSwitchSession.LIGHT_EFFECT, 1);
        add(GeneralRows.forward(this, getText(R.string.general_boot_channel), null)).view.setOnClickListener(v -> {
            boot = new GeneralBootChannelSession(store);
            open(BOOT, Math.max(0, boot.open()));       // VAVA findFocus(current)
        });
        add(GeneralRows.forward(this, getText(R.string.general_timer), timerLabel(timer.checked())))
                .view.setOnClickListener(v -> open(TIMER, Math.max(0, timer.checked())));
        addSwitch(R.string.general_light_effect, light);
    }

    // Default Boot Channel (VAVA BootChannelFragment, array_boot_channel_menu)
    private void buildBoot() {
        if (boot == null) boot = new GeneralBootChannelSession(store);
        boot.open();
        CharSequence[] labels = {getText(R.string.general_last_source), getText(R.string.general_homepage),
            "HDMI 1", "HDMI 2", "HDMI 3", "AV"};
        for (int i = 0; i < labels.length; i++) {
            final int p = i;
            add(GeneralRows.check(this, labels[i], null)).view.setOnClickListener(v -> {
                logWrite(GeneralBootChannelSession.KEY, Integer.toString(p), boot.choose(p));
                checks(boot.checked());
            });
        }
        checks(boot.checked());
    }

    // Shutdown timer (VAVA TimingFragment, array_shutdown_timer_menu with str_minutes)
    private void buildTimer() {
        if (timer == null) timer = new GeneralTimerSession(store, this::sendTimer, System::currentTimeMillis);
        timer.open();
        for (int i = 0; i < GeneralTimerSession.TIMEOUT_MS.length; i++) {
            final int p = i;
            add(GeneralRows.check(this, timerLabel(i), null)).view.setOnClickListener(v -> {
                logWrite(GeneralTimerSession.KEY, Integer.toString(p), timer.choose(p));
                checks(timer.checked());
            });
        }
        checks(timer.checked());
    }

    private CharSequence timerLabel(int position) {
        if (position < 0) return "";
        if (position == 0) return getText(R.string.general_close);
        return getString(R.string.general_minutes, GeneralTimerSession.MINUTES[position]);
    }

    // Language Settings (VAVA LanguageFragment, language_values)
    private void buildLanguage() {
        String[] tags = getResources().getStringArray(R.array.general_language_tags);
        language = new GeneralLanguageSession(store, tags);
        language.open(Locale.getDefault().toLanguageTag());
        List<LocalePicker.LocaleInfo> infos = assetLocales();
        for (int i = 0; i < tags.length; i++) {
            final int p = i;
            add(GeneralRows.check(this, localeLabel(infos, tags[i]), null)).view.setOnClickListener(v -> {
                boolean ok = language.choose(p);
                logWrite(GeneralLanguageSession.KEY, language.tag(p), ok);
                checks(language.checked());
                if (ok) {
                    final String tag = language.tag(p);
                    main.postDelayed(() -> applyLocale(tag), GeneralLanguageSession.APPLY_DELAY_MS);
                }
            });
        }
        checks(language.checked());
    }

    /** VAVA: LocalePicker.getAllAssetLocales(context, developer options on). */
    private List<LocalePicker.LocaleInfo> assetLocales() {
        try {
            boolean dev = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
            return LocalePicker.getAllAssetLocales(this, dev);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general LocalePicker: " + e);
            return new ArrayList<>();
        }
    }

    /** The LocalePicker label of the tag (VAVA's row label); VAVA's str_language_* when the system has none. */
    private CharSequence localeLabel(List<LocalePicker.LocaleInfo> infos, String tag) {
        for (LocalePicker.LocaleInfo li : infos) {
            if (li.getLocale() != null && tag.equals(li.getLocale().toLanguageTag())) return li.getLabel();
        }
        return languageStr(tag);
    }

    /** VAVA RightBaseFragment.getLanguageStr: the General row's value. */
    private CharSequence languageStr(String tag) {
        for (int i = 0; i < LANG_TAGS.length; i++) if (LANG_TAGS[i].equals(tag)) return getText(LANG_LABELS[i]);
        return "";
    }

    private void applyLocale(String tag) {
        try {
            LocalePicker.updateLocale(Locale.forLanguageTag(tag));
            Log.i(HardwareGuard.TAG, "general locale=" + tag + " result=ok");
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general locale=" + tag + " result=failed: " + e);
        }
    }

    // Time Settings (VAVA TimeFragment, time_setting_labels)
    private void buildTime() {
        clock = new GeneralClockSession(store);
        add(GeneralRows.forward(this, getText(R.string.general_zone_title), GeneralZones.currentGmt()))
                .view.setOnClickListener(v -> {
                    zone = new GeneralTimeZoneSession(this::setZone);
                    open(ZONE, Math.max(0, zone.open(java.util.TimeZone.getDefault().getID())));
                });
        final GeneralRows.Row r = add(GeneralRows.toggle(this, getText(R.string.general_clock24),
                clock.open(DateFormat.is24HourFormat(this))));
        r.view.setOnClickListener(v -> r.toggle.toggle(() -> {
            boolean on = r.toggle.isOn();
            boolean ok = clock.set(on);
            logWrite(GeneralClockSession.SYSTEM_KEY, on ? "24" : "12", ok);
            if (!ok) r.toggle.set(DateFormat.is24HourFormat(this));
        }));
    }

    // Time Zone Setting (VAVA TimeZoneFragment, xml/time_zones)
    private void buildZones() {
        if (zone == null) zone = new GeneralTimeZoneSession(this::setZone);
        zone.open(java.util.TimeZone.getDefault().getID());
        zones = GeneralZones.list(this);
        for (int i = 0; i < zones.length; i++) {
            final int p = i;
            add(GeneralRows.check(this, zones[i].name, zones[i].gmt)).view.setOnClickListener(v -> {
                boolean ok = zone.choose(p);
                logWrite("time_zone", GeneralTimeZoneSession.ZONES[p], ok);
                checks(GeneralTimeZoneSession.indexOf(java.util.TimeZone.getDefault().getID()));
            });
        }
        checks(GeneralTimeZoneSession.indexOf(java.util.TimeZone.getDefault().getID()));
    }

    /** VAVA TimeZoneFragment: AlarmManager.setTimeZone (VAVA's extra MTK TV config write is not done, see the report). */
    private boolean setZone(String id) {
        try {
            getSystemService(AlarmManager.class).setTimeZone(id);
            java.util.TimeZone.setDefault(null);       // re-read the zone now, before the system broadcast arrives
            return true;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general time_zone=" + id + ": " + e);
            return false;
        }
    }

    /** The check mark on row {@code at} only (none when -1). */
    private void checks(int at) {
        for (int i = 0; i < rows.size(); i++) {
            View c = rows.get(i).check;
            if (c != null) c.setVisibility(i == at ? View.VISIBLE : View.INVISIBLE);
        }
    }

    /** VAVA TimingFragment.sendMsgToService: starts VAVA's PowerMenu TimerService with "timer-service". */
    private boolean sendTimer(int what) {
        Intent i = new Intent(TIMER_ACTION).setPackage(TIMER_PACKAGE).putExtra(TIMER_EXTRA, what);
        try {
            boolean ok = startService(i) != null;
            Log.i(HardwareGuard.TAG, "general timer-service=" + what + " result=" + (ok ? "ok" : "no service"));
            return ok;
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "general timer-service=" + what + " result=failed: " + e);
            return false;
        }
    }

    private void closeMouse() {
        if (!mouseOpen) return;
        mouse.exit();
        mouseOpen = false;
    }

    private static void logWrite(String key, String value, boolean ok) {
        Log.i(HardwareGuard.TAG, "general write " + key + "=" + value + " result=" + (ok ? "ok" : "failed"));
    }

    /** The read-only status line: every value the menu shows or writes, as stored (null = not set). */
    private void logStatus(String what) {
        String g = GeneralStore.GLOBAL;
        Log.i(HardwareGuard.TAG, what + ": " + GeneralSwitchSession.AUTO_SWITCH + "=" + store.get(g, GeneralSwitchSession.AUTO_SWITCH)
                + " " + GeneralSwitchSession.EYE_PROTECTION + "=" + store.get(g, GeneralSwitchSession.EYE_PROTECTION)
                + " " + GeneralSwitchSession.LIGHT_EFFECT + "=" + store.get(g, GeneralSwitchSession.LIGHT_EFFECT)
                + " " + GeneralBootChannelSession.KEY + "=" + store.get(g, GeneralBootChannelSession.KEY)
                + " " + GeneralTimerSession.KEY + "=" + store.get(g, GeneralTimerSession.KEY)
                + " " + GeneralTimerSession.START_KEY + "=" + store.get(g, GeneralTimerSession.START_KEY)
                + " " + GeneralClockSession.GLOBAL_KEY + "=" + store.get(g, GeneralClockSession.GLOBAL_KEY)
                + " " + GeneralClockSession.SYSTEM_KEY + "=" + store.get(GeneralStore.SYSTEM, GeneralClockSession.SYSTEM_KEY)
                + " is24=" + DateFormat.is24HourFormat(this)
                + " time_zone=" + java.util.TimeZone.getDefault().getID()
                + " " + GeneralLanguageSession.KEY + "=" + store.get(g, GeneralLanguageSession.KEY)
                + " locale=" + Locale.getDefault().toLanguageTag()
                + " bt_mouse_row=" + mouseOpen + " (read only, nothing written)");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Keys
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                // VAVA RightBaseFragment.onKeyDown: Right = OK when the focused row shows the forward arrow
                int at = focusedRow();
                if (event.getRepeatCount() == 0 && at < rows.size() && rows.get(at).display != null
                        && rows.get(at).view == getCurrentFocus()) {
                    rows.get(at).view.performClick();
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return true;            // VAVA: nothing
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (event.getRepeatCount() > 0) return true;        // a held OK is one press
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        if (stack.size() > 1) {         // VAVA: the fragment back stack, one screen per Back
            stack.remove(stack.size() - 1);
            int[] top = stack.get(stack.size() - 1);
            if (top[0] == MACHINE) boot = null;
            show(top[0], top[1]);
            return;
        }
        closing = true;                 // Back closes, no write
        super.onBackPressed();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Test hook
    // ---------------------------------------------------------------------------------------------------------

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.GeneralHook".equals(i.getComponent().getClassName());
    }

    private void hook(Intent i) {
        if (!viaHook(i)) return;
        if (i.getBooleanExtra("status", false)) {
            logStatus("general status");
            return;
        }
        if (i.getBooleanExtra("undo", false)) {
            if (hookUndo == null) {
                Log.i(HardwareGuard.TAG, "general hook undo: nothing to undo");
                return;
            }
            boolean ok = hookUndo.getAsBoolean();
            Log.i(HardwareGuard.TAG, "general hook undo " + hookKey + " result=" + (ok ? "ok" : "failed"));
            hookUndo = null;
            hookKey = null;
            refresh();
            return;
        }
        String set = i.getStringExtra("set");
        if (set == null) return;
        int value = i.getIntExtra("value", Integer.MIN_VALUE);
        String key;
        BooleanSupplier undo;
        boolean ok;
        switch (set) {
            case "auto_switch":
            case "eye_protection":
            case "light_effect": {
                key = "auto_switch".equals(set) ? GeneralSwitchSession.AUTO_SWITCH
                        : "eye_protection".equals(set) ? GeneralSwitchSession.EYE_PROTECTION : GeneralSwitchSession.LIGHT_EFFECT;
                if (!GeneralSwitchSession.valid(value)) { refuse(key, value, "not 0 or 1"); return; }
                if (!hookFree(key)) return;
                GeneralSwitchSession s = new GeneralSwitchSession(store, key, GeneralSwitchSession.defaultOf(key));
                s.open();
                ok = s.set(value == 1);
                undo = s::undo;
                break;
            }
            case "boot_channel": {
                key = GeneralBootChannelSession.KEY;
                if (!GeneralBootChannelSession.valid(value)) { refuse(key, value, "not 0..5"); return; }
                if (!hookFree(key)) return;
                GeneralBootChannelSession s = new GeneralBootChannelSession(store);
                s.open();
                ok = s.choose(value);
                undo = s::undo;
                break;
            }
            case "clock24": {
                key = GeneralClockSession.SYSTEM_KEY;
                if (!GeneralSwitchSession.valid(value)) { refuse(key, value, "not 0 or 1"); return; }
                if (!hookFree(key)) return;
                GeneralClockSession s = new GeneralClockSession(store);
                s.open(DateFormat.is24HourFormat(this));
                ok = s.set(value == 1);
                undo = s::undo;
                break;
            }
            case "time_zone": {
                key = "time_zone";
                String id = i.getStringExtra("zone");
                if (GeneralTimeZoneSession.indexOf(id) < 0) {
                    Log.w(HardwareGuard.TAG, "general write time_zone=" + id + " result=refused: not in VAVA's list");
                    return;
                }
                if (!hookFree(key)) return;
                GeneralTimeZoneSession s = new GeneralTimeZoneSession(this::setZone);
                s.open(java.util.TimeZone.getDefault().getID());
                ok = s.chooseId(id);
                undo = s::undo;
                logWrite(key, id, ok);
                hookKey = key;
                hookUndo = undo;
                refresh();
                return;
            }
            default:
                Log.w(HardwareGuard.TAG, "general hook set=" + set + " result=refused: not through the hook"
                        + " (timer starts VAVA's shutdown countdown, language restarts the screens)");
                return;
        }
        logWrite(key, Integer.toString(value), ok);
        hookKey = key;
        hookUndo = undo;
        refresh();
    }

    /** One change at a time through the hook: its undo must run first. */
    private boolean hookFree(String key) {
        if (hookUndo == null) return true;
        Log.w(HardwareGuard.TAG, "general write " + key + " result=refused: undo " + hookKey + " first");
        return false;
    }

    private static void refuse(String key, int value, String why) {
        Log.w(HardwareGuard.TAG, "general write " + key + "=" + value + " result=refused: " + why);
    }
}
