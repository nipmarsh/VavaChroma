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
import android.widget.TextView;

import com.android.internal.app.LocalePicker;

import org.prism.projector.core.GeneralBootChannelSession;
import org.prism.projector.core.GeneralClockSession;
import org.prism.projector.core.GeneralLanguageSession;
import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.GeneralSwitchSession;
import org.prism.projector.core.GeneralTimeZoneSession;
import org.prism.projector.core.GeneralTimerSession;
import org.prism.projector.core.SpeechLanguages;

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
 *     (Prism's own erase of user data, {@link GeneralFactory}; never Android's or VAVA's factory reset; shown but cannot
 *     be chosen while the running boot image has no erase step), Bluetooth mouse switch (switch; only when the
 *     VAVA Remote is connected, as VAVA's).</li>
 * <li>Booting/Shutdown Settings: Default Boot Channel ›, Shutdown timer › (the timer in use), Shutdown light effect.</li>
 * <li>Default Boot Channel, Shutdown timer, Language Settings, Time Zone Setting: lists with VAVA's check mark.</li>
 * <li>Voice typing (Prism's own, below Language Settings): Off and the languages; one that is not there yet is
 *     downloaded first ({@link SpeechDownloads}), its progress under its name.</li>
 * <li>Time Settings: Time Zone Setting › (GMT text of the zone in use), 24-hour clock (switch).</li>
 * </ul>
 * Keys as VAVA's: Up/Down move, OK chooses (a switch animates 200 ms and writes at its end), Right = OK on rows with
 * the forward arrow and nothing elsewhere, Left nothing, Back one screen back. Nothing is written on open or Back. All
 * values are plain Android ones (Settings.Global / Settings.System, AlarmManager.setTimeZone, LocalePicker); the
 * shutdown timer only starts Prism's own ShutdownTimerService, as VAVA's screen starts its TimerService. No SmcService write.
 * VAVA's hidden key sequences on the General list (they open VAVA's factory/sales apps) are deliberately not copied.
 *
 * <p>Test hook (tools/projector-check.sh stage3 general, through the alias .GeneralHook that needs
 * WRITE_SECURE_SETTINGS): {@code --es set auto_switch|eye_protection|light_effect|clock24 --ei value 0|1},
 * {@code --es set boot_channel --ei value 0..5}, {@code --es set time_zone --es zone <id of VAVA's list>}; then
 * {@code --ez undo true} puts back the values read just before that change. {@code --ez status true} logs the
 * read-only status line again. The shutdown timer and the language are refused through the hook.
 */
public class GeneralActivity extends Activity implements HardwareGuard.Listener {
    private static final int ROOT = 0, MACHINE = 1, BOOT = 2, TIMER = 3, LANGUAGE = 4, TIME = 5, ZONE = 6, DICTATION = 7;
    private static final int[] TITLES = {R.string.general_title, R.string.general_booting, R.string.general_boot_channel,
        R.string.general_timer, R.string.general_language_row, R.string.general_time_row, R.string.general_zone_title,
        R.string.general_dictation};
    // Language and Time screens: titled as the rows that open them (VAVA's "Language Setting" title differs: UI walk N9)
    /** VAVA LanguageFragment / RightBaseFragment.getLanguageStr: language_values tag -> str_language_* */
    // zh-CN is not in VAVA's list; Prism's first setup offers it, so the menu does too (UI walk S9)
    private static final String[] LANG_TAGS = {"en-US", "zh-TW", "zh-CN", "de-DE", "fr-FR", "it-IT", "ar-EG", "es-ES",
        "ja-JP", "pt-PT"};
    private static final int[] LANG_LABELS = {R.string.general_lang_en, R.string.general_lang_zh,
        R.string.general_lang_zh_cn, R.string.general_lang_de,
        R.string.general_lang_fr, R.string.general_lang_it, R.string.general_lang_ar, R.string.general_lang_es,
        R.string.general_lang_jp, R.string.general_lang_pt};
    private static final String STATE_STACK = "general_stack";

    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable pendingLocale;     // a chosen language waiting for VAVA's 500 ms; run at once if the screen closes
    private final List<int[]> stack = new ArrayList<>();      // {screen, row focused when the next screen opened}
    private final List<GeneralRows.Row> rows = new ArrayList<>();
    private final GeneralBtMouse mouse = new GeneralBtMouse();
    private final GeneralFactory factory = new GeneralFactory(this);
    private GeneralStore store;
    private HardwareGuard guard;
    private Ui.Panel panel;
    private int screen = -1;
    private boolean mouseOpen;
    private GeneralRows.Row mouseRow;       // the Bluetooth mouse row while the General list shows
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
        factory.attach();
        SpeechDownloads.listen(code -> showDictation());
        showDictation();
    }

    @Override
    protected void onStop() {
        factory.detach();
        SpeechDownloads.listen(null);
        guard.stop(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        factory.destroy();
        if (pendingLocale != null) {        // general_language is already stored: the system locale must follow it
            Runnable r = pendingLocale;
            pendingLocale = null;
            r.run();
        }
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
            case DICTATION: buildDictation(); break;
            default: buildZones(); break;
        }
        final Ui.Description description = Ui.description(panel);
        for (int i = 0; i < rows.size(); i++) {
            final int at = i;
            GeneralRows.Row r = rows.get(i);
            panel.list.addView(r.view);
            r.view.setOnFocusChangeListener((v, has) -> {
                // VAVA GeneralFragment: only the eye protection row (position 5 here) has a description
                if (has && screen == ROOT && at == 5) description.focus(v, R.string.general_desc_eye);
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
        add(GeneralRows.forward(this, getText(R.string.general_dictation), dictationLabel(SpeechDownloads.current(this))))
                .view.setOnClickListener(v -> open(DICTATION, 1 + SpeechLanguages.ALL.indexOf(
                        SpeechLanguages.of(SpeechDownloads.current(this)))));
        add(GeneralRows.forward(this, getText(R.string.general_time_row), null)).view.setOnClickListener(v -> open(TIME, 0));
        addSwitch(R.string.general_auto_switch, autoSwitch);
        addSwitch(R.string.general_eye, eye);
        if (GeneralFactory.available()) {
            // Prism's own erase (GeneralFactory): confirmation card first
            add(GeneralRows.forward(this, getText(R.string.general_factory), null))
                    .view.setOnClickListener(v -> factory.open(panel.root));
        } else {
            add(GeneralRows.disabled(this, getText(R.string.general_factory)));     // boot image without the erase step
        }
        mouseRow = null;
        if (!mouseOpen) mouseOpen = mouse.init(this);
        if (mouseOpen) {
            // the remote's value: last read/acknowledged one now, then the read that init() asked for (VAVA's handler 0x6f)
            final GeneralRows.Row r = add(GeneralRows.toggle(this, getText(R.string.general_bt_mouse), mouse.shown()));
            mouseRow = r;
            mouse.listen(this::showMouse);
            r.view.setOnClickListener(v -> r.toggle.toggle(() -> {
                boolean on = r.toggle.isOn();
                boolean ok = mouse.set(on);
                Log.i(HardwareGuard.TAG, "general write bt_mouse=" + (on ? 1 : 0) + " result=" + (ok ? "queued" : "not ready"));
                if (!ok) r.toggle.set(mouse.shown());
            }));
        }
    }

    /** A read or write callback of the Bluetooth mouse: the switch shows the remote's value (not mid-animation). */
    private void showMouse() {
        GeneralRows.Row r = mouseRow;
        if (screen != ROOT || r == null || r.toggle.animating()) return;
        r.toggle.set(mouse.shown());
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
            getText(R.string.tile_hdmi1), getText(R.string.tile_hdmi2), getText(R.string.tile_hdmi3),
            getText(R.string.tile_av)};      // the inputs' names as on Home and the inputs bar (UI walk N8)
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
                if (timer.clearedDryRun()) {
                    Log.w(HardwareGuard.TAG, "general: stale " + GeneralTimerSession.DRY_RUN_KEY + "=1 cleared before a real timer start");
                } else if (timer.dryRunClearFailed()) {
                    Log.e(HardwareGuard.TAG, "general: stale " + GeneralTimerSession.DRY_RUN_KEY + "=1 clear failed before a real timer start");
                }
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
        List<LocalePicker.LocaleInfo> infos = Locales.assetLocales(this);
        for (int i = 0; i < tags.length; i++) {
            final int p = i;
            add(GeneralRows.check(this, localeLabel(infos, tags[i]), null)).view.setOnClickListener(v -> {
                boolean ok = language.choose(p);
                logWrite(GeneralLanguageSession.KEY, language.tag(p), ok);
                checks(language.checked());
                if (ok) {
                    final String tag = language.tag(p);
                    if (pendingLocale != null) main.removeCallbacks(pendingLocale);     // the newest choice only
                    pendingLocale = () -> {
                        pendingLocale = null;
                        applyLocale(tag);
                    };
                    main.postDelayed(pendingLocale, GeneralLanguageSession.APPLY_DELAY_MS);
                }
            });
        }
        checks(language.checked());
    }

    /** The LocalePicker label of the tag (VAVA's row label); VAVA's str_language_* when the system has none. */
    private CharSequence localeLabel(List<LocalePicker.LocaleInfo> infos, String tag) {
        CharSequence l = Locales.label(infos, tag);
        return l != null ? l : languageStr(tag);
    }

    /** VAVA RightBaseFragment.getLanguageStr: the General row's value. */
    private CharSequence languageStr(String tag) {
        for (int i = 0; i < LANG_TAGS.length; i++) if (LANG_TAGS[i].equals(tag)) return getText(LANG_LABELS[i]);
        return "";
    }

    private void applyLocale(String tag) {
        Locales.apply(tag);
    }

    // Voice typing: Off, then the languages (row = 1 + its place in SpeechLanguages.ALL)
    private void buildDictation() {
        add(GeneralRows.check(this, getText(R.string.general_close), null)).view.setOnClickListener(v -> {
            if (SpeechDownloads.busy()) return;         // the download chooses its language when it ends
            SpeechDownloads.choose(this, SpeechLanguages.OFF);
            showDictation();
        });
        for (SpeechLanguages.Language l : SpeechLanguages.ALL) {
            add(GeneralRows.check(this, dictationLabel(l.code), "")).view.setOnClickListener(v -> {
                if (SpeechDownloads.busy()) return;
                if (SpeechDownloads.installed(this, l.code)) SpeechDownloads.choose(this, l.code);
                else SpeechDownloads.start(this, l);
                showDictation();
            });
        }
        showDictation();
    }

    private void showDictation() {
        if (screen != DICTATION) return;
        String current = SpeechDownloads.current(this);
        checks(1 + SpeechLanguages.ALL.indexOf(SpeechLanguages.of(current)));
        for (int i = 0; i < SpeechLanguages.ALL.size(); i++) {
            SpeechLanguages.Language l = SpeechLanguages.ALL.get(i);
            TextView t = rows.get(1 + i).second;
            CharSequence s = dictationState(l);
            t.setText(s);
            t.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
        }
    }

    /** The line under a language: what its download does, its size when it is not there, nothing when it is. */
    private CharSequence dictationState(SpeechLanguages.Language l) {
        SpeechDownloads.State s = SpeechDownloads.state(l.code);
        if (s == SpeechDownloads.State.DOWNLOADING) return getString(R.string.home_percent, SpeechDownloads.percent());
        if (s == SpeechDownloads.State.INSTALLING) return getText(R.string.general_dictation_installing);
        if (SpeechDownloads.installed(this, l.code)) return "";
        if (s == SpeechDownloads.State.FAILED) return getText(R.string.general_dictation_failed);
        if (s == SpeechDownloads.State.NO_SPACE) return getText(R.string.general_dictation_space);
        return getString(R.string.general_dictation_get, l.megabytes());
    }

    private CharSequence dictationLabel(String code) {
        switch (code) {
            case "en": return getText(R.string.general_lang_en);
            case "de": return getText(R.string.general_lang_de);
            case "fr": return getText(R.string.general_lang_fr);
            case "es": return getText(R.string.general_lang_es);
            case "ja": return getText(R.string.general_lang_jp);
            case "ru": return getText(R.string.general_lang_ru);
            case "zh": return getText(R.string.general_lang_zh_cn);
            default: return getText(R.string.general_close);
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

    /** VAVA TimingFragment.sendMsgToService: starts Prism's own ShutdownTimerService with "timer-service". */
    private boolean sendTimer(int what) {
        return ShutdownTimerService.send(this, what);
    }

    private void closeMouse() {
        mouseRow = null;
        if (!mouseOpen) return;
        mouse.listen(null);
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
        if (factory.back()) return;     // a Restore Factory Settings card: Back = Cancel / OK, nothing while erasing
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
                        + " (timer starts Prism's shutdown countdown, language restarts the screens)");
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
