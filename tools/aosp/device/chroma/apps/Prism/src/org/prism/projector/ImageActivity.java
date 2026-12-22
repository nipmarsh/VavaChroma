package org.prism.projector;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.prism.projector.core.AudioModeSession;
import org.prism.projector.core.HdmiMenu;
import org.prism.projector.core.ImageSession;
import org.prism.projector.core.InputIds;
import org.prism.projector.core.InputSwitchSession;
import org.prism.projector.core.LightPlan;
import org.prism.projector.core.LightPresets;
import org.prism.projector.core.LightSession;
import org.prism.projector.core.ImageValues;

/**
 * VAVA's whole Image menu (GFSettings PictureFragment and the screens under it), in one activity that keeps VAVA's
 * screen stack: Image (Image Settings, Advanced Settings, Light Source Settings, Keystone Correction, Electronic
 * Focus, Projection Mode, Reset) > Image Settings (image mode bar, brightness / contrast / chroma / hue /
 * definition sliders) and Advanced Settings (MEMC bar, dynamic contrast switch, Color temperature > mode bar and
 * red / green / blue sliders, Reset). Light, keystone, focus and projection are their own activities.
 *
 * <p>Each screen is built again every time it shows, as VAVA's fragments are (FragmentTransaction.replace, so
 * initView runs again on the way back): values are read again, and VAVA's writes-on-open happen again
 * (Advanced Settings re-writes TvConfig clr_temp, the MEMC bar re-writes the level, Color temperature fixes
 * new_g_video__clr_temp). All writes go through {@link ImageSession} (allow-lists, read-back, log, undo);
 * TvConfig through {@link HardwareGuard#tvConfigSet}. When the TvConfig door cannot be opened, the rows that need
 * it are shown as VAVA shows a row that cannot be chosen, and nothing is written.
 *
 * <p>Keys as VAVA: OK or Right opens a row with a chevron, Left does nothing, Back goes up one screen (no write);
 * in a bar Left/Right move and OK uses the value; on a slider Left/Right step by 1 and Up/Down change the
 * parameter. Runs in its own process (":image"): the MediaTek library's problems cannot take the main menu with it.
 *
 * <p>Start screen: the int extra {@link #START} = {@link #START_SETTINGS} opens Image Settings directly, with
 * nothing under it (Back closes the activity), as VAVA's ImageSettingActivity that the HDMI MENU panel opened
 * (LiveTV, compat/hook-livetv.py). Without the extra the screen starts at the Image menu, as before.
 *
 * <p>{@link #START} = {@link #START_INPUT} opens the HDMI menu (LiveTV's MENU panel, VAVA's QuickSetting; plan
 * 2026-12-18-prism-hdmi-menu): the input's rows ({@link HdmiMenu}) drawn by {@link HdmiMenuUi}, with their real
 * values. Image Mode opens Image Settings in this activity; Light, Audio, Keystone and Focus open their own screens
 * and come back to the panel; CEC Function writes VAVA's three Settings keys ({@link ImageSession#setCec}); the
 * Aspect ratio list writes TvConfig then Settings picture_format ({@link ImageSession#chooseAspect}, plan Task 9); the
 * HDR switch writes TvConfig g_video__vid_hdr then Settings hdr_enabled ({@link ImageSession#setHdr}, plan Task 10);
 * the HDMI 2.0 switch writes TvConfig g_fusion_picture__hdmi_edid_version then Settings tv_input_hdmi_edid_version
 * ({@link ImageSession#setEdid}, plan Task 11; dimmed unless it reads 0 or 1); the 3D list writes TvConfig
 * g_video__vid_3d_mode then Settings tv_picture_advance_video_3d_mode ({@link ImageSession#choose3d}, plan Task 12;
 * VAVA's toast on a stored choice; dimmed unless TvConfig reads one of VAVA's five choices) and the 3D Sync Invert
 * switch writes TvConfig g_video__vid_3d_lr_switch only ({@link ImageSession#set3dSync}; choosable only while 3D is
 * on and it reads 0 or 1). MENU closes the whole
 * activity while the panel is at the bottom of the stack (HdmiMenu.onMenu).
 *
 * <p>Test hook (tools/projector-check.sh stage3 image, through the alias .ImageHook that needs
 * WRITE_SECURE_SETTINGS): {@code --es tv KEY --ei value V} or {@code --es global KEY --ei value V} writes one
 * allowed value; {@code --ez undo true} puts back every value written since the screen opened; {@code --ez status
 * true} logs the status line. Each request ends with {@code image hook done}.
 */
public class ImageActivity extends Activity implements HardwareGuard.Listener {
    /** Int extra: the screen to start on. Only {@link #START_SETTINGS}; any other value starts at the Image menu. */
    static final String START = "org.prism.projector.image.start";
    static final int START_SETTINGS = 1;
    /** The HDMI menu (LiveTV's MENU, compat/hook-livetv.py target 16). */
    static final int START_INPUT = 2;
    private static final String TAG = HardwareGuard.TAG;
    private static final int ROOT = 0, SETTINGS = 1, ADVANCED = 2, COLOR_TEMP = 3, BAR_MODE = 4, BAR_MEMC = 5, BAR_CT = 6,
            SLIDER_IMAGE = 7, SLIDER_GAIN = 8, INPUT = 9, SUB_3D = 10, SUB_ASPECT = 11, BAR_CONTRAST = 12;
    private static final int RESET_IMAGE = 1, RESET_ADVANCED = 2;
    private static final long RESET_STEP_MS = 300;       // VAVA's ConfirmWindow handler: one step every 300 ms

    private static final int[] MODE_LABELS = {R.string.image_opt_standard, R.string.image_opt_film, R.string.image_opt_tv,
        R.string.image_opt_pe, R.string.image_opt_game, R.string.image_opt_pc, R.string.image_opt_customized};
    private static final int[] CONTRAST_LABELS = {R.string.image_opt_standard, R.string.image_contrast_dynamic,
        R.string.image_contrast_local, R.string.image_contrast_local_strong,
        R.string.image_contrast_both};
    private static final int[] MEMC_LABELS = {R.string.image_opt_close, R.string.image_opt_resolution,
        R.string.image_opt_standard, R.string.image_opt_smooth};
    private static final int[] CT_LABELS = {R.string.image_opt_standard, R.string.image_opt_cool, R.string.image_opt_warm,
        R.string.image_opt_customized};
    private static final int[] PARAM_NAMES = {R.string.image_brightness, R.string.image_contrast, R.string.image_chroma,
        R.string.image_hue, R.string.image_definition};
    private static final int[] PARAM_DESCS = {R.string.image_desc_brightness, R.string.image_desc_contrast,
        R.string.image_desc_chroma, R.string.image_desc_hue, R.string.image_desc_definition};
    private static final int[] GAIN_NAMES = {R.string.image_red, R.string.image_green, R.string.image_blue};
    private static final int[] LIGHT_LABELS = {R.string.light_mode0, R.string.light_mode1, R.string.light_mode2};
    /** HdmiMenu.THREE_D_TV order. */
    private static final int[] THREE_D_LABELS = {R.string.hdmimenu_off, R.string.hdmimenu_3d_lr, R.string.hdmimenu_3d_ud,
        R.string.hdmimenu_3d_fp, R.string.hdmimenu_3d_fs};
    /** HdmiMenu.ASPECT_TV order. */
    private static final int[] ASPECT_LABELS = {R.string.hdmimenu_r16_9, R.string.hdmimenu_r4_3, R.string.hdmimenu_zoom1,
        R.string.hdmimenu_zoom2, R.string.hdmimenu_r14_9, R.string.hdmimenu_auto};

    private final Handler main = new Handler(Looper.getMainLooper());
    private HardwareGuard guard;
    private MenuGuard menuGuard;        // this menu opens our screens (light, keystone...): keeps the events flowing
    private ImageSession session;
    private boolean tvOpen;
    /** The screen stack: {screen, focused row (lists) or page (sliders)}. */
    private final ArrayDeque<int[]> stack = new ArrayDeque<>();
    private FrameLayout shown;                  // the root of the screen on display
    private ViewGroup rowsGroup;                // the focusable rows (lists) or tiles (bars) of that screen
    private HdmiMenuUi.Panel subPanel;          // the 3D / Aspect ratio list on display (its radios), else null
    private final List<View> focusables = new ArrayList<>();
    private boolean childOpen;
    /** A key moved or used in the HDMI menu since it opened (else the door opening puts the focus on the first row). */
    private boolean inputFocusMoved;
    private ImageUi.Confirm confirm;
    private final Ui.Cover confirmCover = new Ui.Cover();      // the panel, hidden while the reset confirm shows
    private boolean resetting;
    private final ArrayDeque<Runnable> resetSteps = new ArrayDeque<>();     // the reset's steps not run yet
    private final Runnable resetNext = this::resetNext;
    // slider screen
    private ImageUi.Slider slider;
    private ImageValues.Param[] sliderParams;
    private int progress;

    private final ImageSession.Backend backend = new ImageSession.Backend() {
        @Override
        public Integer tvGet(String key) {
            return guard.tvConfigGet(key);
        }

        @Override
        public boolean tvSet(String key, int value, boolean restore) {
            return guard.tvConfigSet(key, value, restore);
        }

        @Override
        public Integer globalGet(String key) {
            try {
                String s = Settings.Global.getString(cr(), key);
                return s == null ? null : Integer.valueOf(s.trim());
            } catch (RuntimeException e) {
                return null;
            }
        }

        @Override
        public boolean globalPut(String key, Integer value) {
            try {
                return value == null ? Settings.Global.putString(cr(), key, null) : Settings.Global.putInt(cr(), key, value);
            } catch (RuntimeException e) {
                Log.w(TAG, "Settings.Global " + key + " not stored: " + e);
                return false;
            }
        }
    };

    /** The root every screen builder put in setContentView. */
    private FrameLayout contentRoot() {
        return (FrameLayout) ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
    }

    private ContentResolver cr() {
        return getContentResolver();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        guard = HardwareGuard.get(this);
        menuGuard = new MenuGuard(this);
        guard.tvConfigNewSession();     // the guard's undo check only accepts values read from here on
        session = new ImageSession(backend, line -> Log.i(TAG, line));
        // The panel shows at once, with the TvConfig rows not choosable yet. Opening TvConfig loads MediaTek's TV
        // library, whose JNI_OnLoad waits up to 10 s for MTAL ("can not open mtal in 10000000 us"); on the main thread
        // that drew nothing for 10 s and keys pressed meanwhile ended in an ANR that closed Image and the menu. So it
        // opens on its own thread, and the rows (and the test hook) follow when it is done. No TvConfig read is made
        // before then: modeName() and number() read nothing while tvOpen is false.
        push(startScreen(getIntent()));
        final boolean hookAtStart = b == null && viaHook(getIntent());
        new Thread(() -> {
            String why = guard.tvConfigOpen();
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                tvOpen = why == null;
                Log.i(TAG, "image screen opened tvconfig=" + (tvOpen ? "ok" : "closed: " + why));
                Log.i(TAG, "status " + session.status());
                // same focused row (top[1]); Image Settings when it is the start screen (its rows wait for TvConfig);
                // the HDMI menu's screens keep the row that has the focus now (its TvConfig rows become choosable),
                // or the first row (Image Mode, choosable now) when no key was pressed yet. Nothing is rebuilt while
                // one of our screens covers this one: onResume shows the values again when it closes (a new root
                // here would show the panel under the translucent Light / Audio bar).
                int[] top = stack.peek();
                if (childOpen) {
                    Log.i(TAG, "image screen: tvconfig open while a child screen is up, shown on return");
                } else if (top != null && (top[0] == INPUT || top[0] == SUB_3D || top[0] == SUB_ASPECT) && confirm == null) {
                    int f = focusables.indexOf(getCurrentFocus());
                    if (top[0] == INPUT && !inputFocusMoved) top[1] = 0;
                    else if (f >= 0) top[1] = f;
                    show();
                } else if (top != null && (top[0] == ROOT || top[0] == SETTINGS)) {
                    show();
                }
                if (hookAtStart) hook(getIntent());
            });
        }, "Prism-tvconfig-open").start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int start = startScreen(intent);
        if (start == INPUT) {
            // MENU in LiveTV again (held, or twice fast, before our window had the focus): the open panel and what
            // was opened from it stay as they are; otherwise the panel replaces the stack.
            if (!resetting && HdmiMenu.newIntentRebuilds(panelStart(), START_INPUT)) {
                confirm = null;
                stack.clear();
                push(INPUT);
            } else {
                Log.i(TAG, "hdmi menu: opened again, kept as it is");
            }
        } else if (start == SETTINGS && !resetting) {    // opened again from the HDMI MENU panel
            confirm = null;
            stack.clear();
            push(SETTINGS);
        } else if (!viaHook(intent) && start == ROOT && !resetting
                && !stack.isEmpty() && (stack.peekLast()[0] == SETTINGS || stack.peekLast()[0] == INPUT)) {
            // opened from our menu after the HDMI MENU panel: back to the normal stack, the Image menu at the bottom
            confirm = null;
            stack.clear();
            push(ROOT);
        }
        if (viaHook(intent)) hook(intent);
    }

    /** {@link #START} = {@link #START_SETTINGS}: Image Settings; {@link #START_INPUT}: the HDMI menu; anything else: the Image menu. */
    private static int startScreen(Intent i) {
        int s = i == null ? 0 : i.getIntExtra(START, 0);
        return s == START_SETTINGS ? SETTINGS : s == START_INPUT ? INPUT : ROOT;
    }

    /** True while the HDMI menu is the bottom of the stack (this activity was started as the panel). */
    private boolean panelStart() {
        return !stack.isEmpty() && stack.peekLast()[0] == INPUT;
    }

    @Override
    protected void onStart() {
        super.onStart();
        guard.start(this);          // temperatures keep coming in while the screen is open (stage3 checks them)
        menuGuard.start();          // as MainActivity: the menu's registration, held until onStop
    }

    @Override
    protected void onStop() {
        menuGuard.stop();
        guard.stop(this);
        super.onStop();
        // One live instance only (as KeystoneActivity): left = closed, unless one of its own screens covers it
        // (Keystone is opaque). A reset still running finishes its steps in onDestroy.
        if (!childOpen && !isChangingConfigurations() && !isFinishing()) finish();
    }

    /**
     * A reset still running when the screen goes away (the system closes it; keys are blocked while it runs): its
     * steps are not left to run on a dead screen; the ones not run yet run now, in order, without VAVA's 300 ms
     * pauses (each one only starts its writes; the light step goes on by itself, see {@link LightReset}).
     */
    @Override
    protected void onDestroy() {
        main.removeCallbacks(resetNext);
        if (resetting) {
            Log.w(TAG, "image reset: screen closing, " + resetSteps.size() + " step(s) run now");
            while (!resetSteps.isEmpty()) resetSteps.poll().run();
            resetting = false;
            Log.i(TAG, "image reset done; status " + session.status());
        }
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (childOpen && shown != null) shown.setVisibility(View.INVISIBLE);     // only the child screen shows
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (childOpen) {
            childOpen = false;
            show();                 // VAVA reads the values again when its screen comes back
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // screen stack
    // -----------------------------------------------------------------------------------------------------------

    private void push(int screen) {
        push(screen, 0);
    }

    private void push(int screen, int index) {
        if (screen == INPUT) inputFocusMoved = false;      // the panel is only ever pushed as a new bottom
        stack.push(new int[] {screen, index});
        show();
    }

    private void pop() {
        stack.pop();
        if (stack.isEmpty()) {
            finish();
            return;
        }
        show();
    }

    private void show() {
        confirm = null;
        slider = null;
        subPanel = null;
        focusables.clear();
        int[] top = stack.peek();
        switch (top[0]) {
            case ROOT: showRoot(); break;
            case SETTINGS: showSettings(); break;
            case ADVANCED: showAdvanced(); break;
            case COLOR_TEMP: showColorTemp(); break;
            case BAR_MODE: showBar(top[0]); break;
            case BAR_CONTRAST:
            case BAR_MEMC: showBar(top[0]); break;
            case BAR_CT: showBar(top[0]); break;
            case INPUT: showInput(); break;
            case SUB_3D: showSub(top[0]); break;
            case SUB_ASPECT: showSub(top[0]); break;
            default: showSlider(top[0], top[1]); return;
        }
        focusRow(top[1]);
    }

    private void focusRow(int i) {
        if (focusables.isEmpty()) return;
        View v = focusables.get(Math.max(0, Math.min(i, focusables.size() - 1)));
        if (!v.isFocusable()) {
            for (View f : focusables) if (f.isFocusable()) { v = f; break; }
        }
        v.requestFocus();
    }

    // -----------------------------------------------------------------------------------------------------------
    // list screens
    // -----------------------------------------------------------------------------------------------------------

    private Ui.Panel panel(int title) {
        Ui.Panel p = Ui.sidePanel(this, title);
        shown = p.root;
        rowsGroup = p.list;
        return p;
    }

    /** A row; {@code value} null = none; {@code arrow} false = VAVA's row without chevron; {@code ok} null = cannot be chosen. */
    private LinearLayout row(Ui.Panel p, int label, CharSequence value, int desc, boolean arrow, Runnable ok) {
        final LinearLayout r = Ui.row(this, getString(label), ok != null);
        if (value != null) ImageUi.addValue(r, value);
        if (!arrow) ImageUi.hideChevron(r);
        r.setTag(arrow);
        final int index = focusables.size();
        if (ok != null) {
            r.setOnClickListener(v -> {
                if (resetting || confirm != null) return;
                stack.peek()[1] = index;
                ok.run();
            });
            final Ui.Description d = Ui.description(p);
            r.setOnFocusChangeListener((v, has) -> {
                if (!has) d.hide();
                else if (desc != 0) d.focus(v, desc);
                else d.hide();
            });
        }
        focusables.add(r);
        p.list.addView(r);
        return r;
    }

    private String modeName() {
        if (!tvOpen) return "";     // TvConfig still opening (or closed): no read, see onCreate
        Integer m = session.tv(ImageValues.PICTURE_MODE);
        return m == null ? "" : getString(MODE_LABELS[ImageValues.modeIndex(m)]);
    }

    private String number(String key) {
        if (!tvOpen) return "";
        Integer v = session.tv(key);
        return v == null ? "" : String.valueOf(v);
    }

    private void showRoot() {
        Ui.Panel p = panel(R.string.image_title);
        // without TvConfig these rows cannot be chosen (null): nothing they do could be read or written
        row(p, R.string.image_settings, modeName(), R.string.image_desc_settings, true, tvOpen ? () -> push(SETTINGS) : null);
        row(p, R.string.image_advanced, null, R.string.image_desc_advanced, true, tvOpen ? () -> push(ADVANCED) : null);
        child(p, R.string.image_light, LightActivity.class.getName(), R.string.image_desc_light);
        child(p, R.string.image_keystone, KeystoneActivity.class.getName(), R.string.image_desc_keystone);
        child(p, R.string.image_focus, FocusActivity.class.getName(), R.string.image_desc_focus);
        child(p, R.string.image_projection, ProjectionActivity.class.getName(), R.string.image_desc_projection);
        row(p, R.string.image_reset, null, 0, false, tvOpen ? () -> openConfirm(RESET_IMAGE) : null);
    }

    /** A row that opens another of our screens; shown as a row that cannot be chosen while that screen is missing. */
    private void child(Ui.Panel p, int label, String cls, int desc) {
        Intent i = new Intent().setClassName(getPackageName(), cls);
        boolean there = getPackageManager().resolveActivity(i, 0) != null;
        row(p, label, null, desc, true, there ? () -> startChild(i) : null);
    }

    /** Starts one of our screens over this one: this activity stays (onStop does not finish it) and shows again on return. */
    private void startChild(Intent i) {
        childOpen = true;
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            childOpen = false;
            Log.w(TAG, "image: " + i.getComponent() + " not started: " + e);
        }
    }

    private void showSettings() {
        Ui.Panel p = panel(R.string.image_settings);
        // Without TvConfig nothing here can be chosen (before it opens, only as start screen: the menu row waits for it)
        row(p, R.string.image_mode, modeName(), 0, true, tvOpen ? () -> push(BAR_MODE) : null);
        for (int i = 0; i < ImageValues.IMAGE_PARAMS.length; i++) {
            final int page = i;
            row(p, PARAM_NAMES[i], number(ImageValues.IMAGE_PARAMS[i].key), PARAM_DESCS[i], true,
                    tvOpen ? () -> push(SLIDER_IMAGE, page) : null);
        }
    }

    private void showAdvanced() {
        Ui.Panel p = panel(R.string.image_advanced_title);
        int memc = ImageValues.memcIndex(session.memc());
        String ct = getString(CT_LABELS[ImageValues.colorTempIndex(session.colorTemp())]);
        session.openAdvanced();         // VAVA's write-on-open (logged by the session)
        row(p, R.string.image_memc, memc >= 0 ? getString(MEMC_LABELS[memc]) : "", 0, true, () -> push(BAR_MEMC));
        int contrast = session.contrast();
        row(p, R.string.image_contrast_effect, contrast >= 0 ? getString(CONTRAST_LABELS[contrast]) : "", 0, true,
                () -> push(BAR_CONTRAST));
        row(p, R.string.image_color_temperature, ct, R.string.image_desc_color_temperature, true, () -> push(COLOR_TEMP));
        row(p, R.string.image_reset, null, 0, false, () -> openConfirm(RESET_ADVANCED));
    }

    private void showColorTemp() {
        session.openColorTemp();        // VAVA's write-on-open (logged by the session)
        Ui.Panel p = panel(R.string.image_color_temp_title);
        row(p, R.string.image_color_temp_mode, getString(CT_LABELS[ImageValues.colorTempIndex(session.colorTemp())]), 0, true,
                () -> push(BAR_CT));
        for (int i = 0; i < ImageValues.GAINS.length; i++) {
            final int page = i;
            row(p, GAIN_NAMES[i], number(ImageValues.GAINS[i].key), 0, true, () -> push(SLIDER_GAIN, page));
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // HDMI menu (LiveTV's MENU panel)
    // -----------------------------------------------------------------------------------------------------------

    /** What a switch row writes; true when the value read back. */
    private interface SwitchWrite {
        boolean write(boolean on);
    }

    /** LiveTV's general_last_channel: null when unset; a value that is not a number counts as no input (-1). */
    private Integer lastChannel() {
        try {
            String s = Settings.Global.getString(cr(), InputSwitchSession.LAST);
            return s == null ? null : Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {title, sub} of the panel: the input's own name (custom label, else VAVA's) and its CEC device's name. */
    private String[] inputTitle(int source) {
        String custom = null, cec = null;
        if (InputIds.valid(source)) {
            try {
                TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
                List<TvInputInfo> list = tim == null ? null : tim.getTvInputList();
                if (list != null) {
                    for (TvInputInfo info : list) {
                        if (InputIds.number(info.getId()) == source) {
                            CharSequence l = info.loadCustomLabel(this);
                            if (l != null) custom = l.toString();
                        } else if (cec == null && InputIds.number(info.getParentId()) == source) {
                            CharSequence l = info.loadCustomLabel(this);
                            if (l == null) l = info.loadLabel(this);
                            if (l != null) cec = l.toString();
                        }
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "hdmi menu: input list not read: " + e);
            }
        }
        return HdmiMenu.title(source, custom, cec);
    }

    private void showInput() {
        int source = HdmiMenu.source(lastChannel());
        List<HdmiMenu.Row> rows = HdmiMenu.rows(source);
        String[] title = inputTitle(source);
        HdmiMenuUi.Panel p = HdmiMenuUi.panel(this, title[0], title[1]);
        shown = p.root;
        rowsGroup = p.list;
        // TvConfig is read only once its door is open (see onCreate): before that these rows show no value
        Integer v3d = tvOpen ? session.tv(ImageValues.VID_3D) : null;
        Integer sync = tvOpen ? session.tv(ImageValues.VID_3D_LR) : null;
        Integer edid = tvOpen ? session.tv(ImageValues.EDID) : null;
        Integer hdr = tvOpen ? session.tv(ImageValues.HDR) : null;
        Integer aspect = tvOpen ? session.tv(HdmiMenu.ASPECT_KEY) : null;
        final int threeD = HdmiMenu.threeDIndex(v3d);
        final int ratio = HdmiMenu.aspectIndex(aspect);
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            HdmiMenu.Row r = rows.get(i);
            if (HdmiMenu.dividerBefore(rows, i)) HdmiMenuUi.divider(p);
            names.append(i == 0 ? "" : ",").append(r.name());
            boolean can = HdmiMenu.choosable(r, tvOpen, threeD > 0);
            switch (r) {
                case IMAGE_MODE:
                    inputRow(p, VideoMenu.I_IMAGE, R.string.image_mode, modeName(), can, () -> push(SETTINGS));
                    break;
                case LIGHT_MODE:
                    inputChild(p, HdmiMenuUi.I_LIGHT, R.string.light_mode, getString(LIGHT_LABELS[
                            LightPlan.shownModel(session.global(ImageValues.LIGHT_MODEL, 1))]), can,
                            new Intent(this, LightActivity.class).putExtra(LightActivity.START, LightActivity.START_MODE_BAR));
                    break;
                case AUDIO_MODE:
                    inputChild(p, VideoMenu.I_AUDIO, R.string.audio_mode, getString(AudioActivity.MODE_LABELS[
                            AudioModeSession.labelTile(session.global(ImageValues.SOUND_STYLE, AudioModeSession.DEFAULT))]),
                            can, new Intent(this, AudioOptionsActivity.class));
                    break;
                case THREE_D:
                    // only on VAVA's five choices: unread or another MTK mode (auto, 2D to 3D...) is dimmed, never written
                    inputRow(p, HdmiMenuUi.I_3D, R.string.hdmimenu_3d, threeD >= 0 ? getString(THREE_D_LABELS[threeD]) : "",
                            can && HdmiMenu.threeDKnown(v3d), () -> push(SUB_3D, Math.max(0, threeD)));
                    break;
                case THREE_D_SYNC:
                    inputSwitch(p, HdmiMenuUi.I_SYNC, R.string.hdmimenu_3d_sync, HdmiMenu.switchOn(sync),
                            can && HdmiMenu.syncKnown(sync), on -> session.set3dSync(on));
                    break;
                case HDMI20:
                    // only on VAVA's two states: unread or MediaTek's auto (2) is shown dimmed, never written
                    inputSwitch(p, HdmiMenuUi.I_HDMI, R.string.hdmimenu_hdmi20, HdmiMenu.switchOn(edid),
                            can && HdmiMenu.edidKnown(edid), on -> session.setEdid(on));
                    break;
                case CEC:
                    inputSwitch(p, HdmiMenuUi.I_CEC, R.string.hdmimenu_cec, session.cec(), can, on -> session.setCec(on));
                    break;
                case HDR:
                    inputSwitch(p, HdmiMenuUi.I_HDR, R.string.hdmimenu_hdr, HdmiMenu.switchOn(hdr), can, on -> session.setHdr(on));
                    break;
                case KEYSTONE:
                    inputChild(p, HdmiMenuUi.I_KEYSTONE, R.string.image_keystone, null, can,
                            new Intent(this, KeystoneActivity.class));
                    break;
                case FOCUS:
                    inputChild(p, HdmiMenuUi.I_FOCUS, R.string.image_focus, null, can, new Intent(this, FocusActivity.class));
                    break;
                case ASPECT:
                    inputRow(p, VideoMenu.I_RATIO, R.string.hdmimenu_aspect, ratio >= 0 ? getString(ASPECT_LABELS[ratio]) : "",
                            can, () -> push(SUB_ASPECT, Math.max(0, ratio)));
                    break;
                default:
                    break;
            }
        }
        Log.i(TAG, "hdmi menu shown source=" + source + " rows=" + names + " tv=" + (tvOpen ? "ok" : "closed")
                + " values=3d:" + v3d + ",hdr:" + hdr + ",edid:" + edid + ",aspect:" + aspect
                + ",cec:" + session.global(ImageValues.CEC_KEYEVENT, 0));
    }

    /** A row with a chevron; {@code ok} runs on OK / Right when {@code can}, else the row is dimmed. */
    private void inputRow(HdmiMenuUi.Panel p, int icon, int label, CharSequence value, boolean can, Runnable ok) {
        LinearLayout r = HdmiMenuUi.row(p, icon, getText(label), value, true, can);
        listen(r, can ? ok : null);
    }

    /** A row that opens another of our screens; dimmed while that screen is missing. */
    private void inputChild(HdmiMenuUi.Panel p, int icon, int label, CharSequence value, boolean can, Intent i) {
        boolean there = getPackageManager().resolveActivity(i, 0) != null;
        inputRow(p, icon, label, value, can && there, () -> startChild(i));
    }

    /** A switch row; {@code w} null = no write yet (dimmed). A write that does not read back shows the value read. */
    private void inputSwitch(HdmiMenuUi.Panel p, int icon, int label, boolean on, boolean can, SwitchWrite w) {
        final boolean live = can && w != null;
        final ImageUi.SwitchView sw = HdmiMenuUi.switchRow(p, icon, getText(label), on, live);
        listen((View) sw.getParent(), live ? () -> {
            if (sw.animating()) return;
            sw.slide(!sw.isOpen(), () -> {
                boolean want = sw.isOpen();
                if (!w.write(want)) {
                    Log.w(TAG, "hdmi menu: " + getString(label) + " " + (want ? "on" : "off") + " not stored");
                    // the values as they are now (a write may have stopped half-way), same row focused
                    if (!isFinishing() && !stack.isEmpty() && stack.peek()[0] == INPUT) show();
                    else sw.set(!want);
                }
            });
        } : null);
    }

    /** OK on a panel row (one press: a held OK is filtered in onKeyDown); its index is kept for the way back. */
    private void listen(View r, Runnable ok) {
        final int index = focusables.size();
        if (ok != null) {
            r.setOnClickListener(v -> {
                if (resetting) return;
                stack.peek()[1] = index;
                ok.run();
            });
        }
        focusables.add(r);
    }

    /** The 3D or Aspect ratio list (radio). Not reachable while its write is not enabled (the row is dimmed). */
    private void showSub(int which) {
        boolean is3d = which == SUB_3D;
        int[] labels = is3d ? THREE_D_LABELS : ASPECT_LABELS;
        Integer v = tvOpen ? session.tv(is3d ? ImageValues.VID_3D : HdmiMenu.ASPECT_KEY) : null;
        int current = is3d ? HdmiMenu.threeDIndex(v) : HdmiMenu.aspectIndex(v);
        HdmiMenuUi.Panel p = HdmiMenuUi.panel(this, getText(is3d ? R.string.hdmimenu_3d : R.string.hdmimenu_aspect), null);
        shown = p.root;
        rowsGroup = p.list;
        subPanel = p;
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            listen(HdmiMenuUi.radioRow(p, getText(labels[i]), i == current), () -> chooseSub(which, k));
        }
    }

    /**
     * OK on a choice of the 3D / Aspect ratio list. Aspect (plan Task 9): {@link ImageSession#chooseAspect} (TvConfig,
     * read back, then Settings picture_format); the dot then goes to the value read back, so a refused or failed
     * write leaves it where the hardware is. 3D (plan Task 12): {@link ImageSession#choose3d} (TvConfig, read back, then
     * Settings tv_picture_advance_video_3d_mode), the dot to the value read back, and VAVA's toast
     * (three_dimensional_tips, here hdmimenu_3d_wait) when the choice was stored.
     */
    private void chooseSub(int which, int index) {
        if (which == SUB_3D && index >= 0 && index < HdmiMenu.THREE_D_TV.length) {
            boolean ok = session.choose3d(index);
            int now = HdmiMenu.threeDIndex(session.tv(ImageValues.VID_3D));
            if (subPanel != null) HdmiMenuUi.check(subPanel, now);
            if (ok) Toast.makeText(this, R.string.hdmimenu_3d_wait, Toast.LENGTH_LONG).show();
            Log.i(TAG, "hdmi menu 3d choice " + index + " value=" + HdmiMenu.THREE_D_TV[index] + " result=" + (ok ? "ok" : "failed")
                    + " shown=" + now + " toast=" + ok);
            return;
        }
        if (which == SUB_ASPECT && index >= 0 && index < HdmiMenu.ASPECT_TV.length) {
            int v = HdmiMenu.ASPECT_TV[index];
            boolean ok = session.chooseAspect(v);
            int now = HdmiMenu.aspectIndex(session.tv(HdmiMenu.ASPECT_KEY));
            if (subPanel != null) HdmiMenuUi.check(subPanel, now);
            Log.i(TAG, "hdmi menu aspect choice " + index + " value=" + v + " result=" + (ok ? "ok" : "failed") + " shown=" + now);
            return;
        }
        Log.w(TAG, "hdmi menu " + (which == SUB_3D ? "3d" : "aspect") + " choice " + index + " not written: no such choice");
    }

    // -----------------------------------------------------------------------------------------------------------
    // bars
    // -----------------------------------------------------------------------------------------------------------

    private void showBar(int which) {
        final int[] labels, values;
        int current;
        if (which == BAR_MODE) {
            labels = MODE_LABELS;
            values = ImageValues.MODES;
            Integer m = session.tv(ImageValues.PICTURE_MODE);
            current = m == null ? -1 : ImageValues.indexOf(values, m);
        } else if (which == BAR_MEMC) {
            labels = MEMC_LABELS;
            values = ImageValues.MEMC_LEVELS;
            current = ImageValues.memcIndex(session.memc());
            session.openMemc();         // VAVA's write-on-open: the level again (logged)
        } else if (which == BAR_CONTRAST) {
            labels = CONTRAST_LABELS;
            values = new int[] {0, 1, 2, 3, 4};    // index into ImageValues.CONTRASTS
            current = session.contrast();
        } else {
            labels = CT_LABELS;
            values = ImageValues.COLOR_TEMPS;
            current = ImageValues.indexOf(values, session.colorTemp());
        }
        CharSequence[] texts = new CharSequence[labels.length];
        for (int i = 0; i < texts.length; i++) texts[i] = getText(labels[i]);
        final Ui.Tile[] tiles = new Ui.Tile[texts.length];
        Ui.Bar bar = Ui.bottomBar(this, texts, tiles);
        shown = contentRoot();
        rowsGroup = bar.tiles;
        for (int i = 0; i < tiles.length; i++) {
            final int pos = i;
            tiles[i].check.setVisibility(i == current ? View.VISIBLE : View.INVISIBLE);
            tiles[i].view.setOnClickListener(v -> {
                if (resetting) return;
                int value = values[pos];
                if (which == BAR_MODE) session.chooseMode(value);
                else if (which == BAR_MEMC) session.chooseMemc(value);
                else if (which == BAR_CONTRAST) session.chooseContrast(value);
                else session.chooseColorTemp(value);
                for (int k = 0; k < tiles.length; k++) tiles[k].check.setVisibility(k == pos ? View.VISIBLE : View.INVISIBLE);
            });
            focusables.add(tiles[i].view);
        }
        stack.peek()[1] = Math.max(0, current);
    }

    // -----------------------------------------------------------------------------------------------------------
    // sliders
    // -----------------------------------------------------------------------------------------------------------

    private void showSlider(int which, int page) {
        slider = ImageUi.slider(this);
        shown = contentRoot();
        rowsGroup = null;
        sliderParams = which == SLIDER_IMAGE ? ImageValues.IMAGE_PARAMS : ImageValues.GAINS;
        slider.track.requestFocus();
        sliderPage(page);
    }

    /** Shows parameter {@code page}: its progress is read again from TvConfig, as VAVA's onPageSelected. */
    private void sliderPage(int page) {
        stack.peek()[1] = page;
        boolean image = stack.peek()[0] == SLIDER_IMAGE;
        ImageValues.Param p = sliderParams[page];
        slider.icon.set(image ? page : ImageUi.Icon.RED + page);
        slider.name.setText(image ? PARAM_NAMES[page] : GAIN_NAMES[page]);
        progress = session.sliderStart(p);
        Integer raw = session.tv(p.key);
        slider.track.set(p.max, progress);
        slider.value.setText(raw == null ? "" : String.valueOf(raw));
    }

    private void sliderStep(int dir) {
        int page = stack.peek()[1];
        ImageValues.Param p = sliderParams[page];
        progress = session.sliderStep(p, progress, dir);
        slider.track.set(p.max, progress);
        slider.value.setText(String.valueOf(progress - p.offset));
    }

    // -----------------------------------------------------------------------------------------------------------
    // reset confirmation and the resets
    // -----------------------------------------------------------------------------------------------------------

    private void openConfirm(int kind) {
        if (shown == null) return;
        confirmCover.hideChildren(shown);       // one panel at a time: the card alone, the focused row remembered
        if (rowsGroup != null) rowsGroup.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        confirm = ImageUi.confirm(shown, getText(R.string.image_confirm_tip), getText(R.string.image_reset), getText(R.string.image_cancel));
        confirm.ok.setOnClickListener(v -> runReset(kind));
        confirm.cancel.setOnClickListener(v -> closeConfirm());
        confirm.ok.requestFocus();
    }

    private void closeConfirm() {
        if (confirm == null) return;
        shown.removeView(confirm.view);
        confirm = null;
        if (rowsGroup != null) rowsGroup.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        confirmCover.show();
        focusRow(stack.peek()[1]);
    }

    private void runReset(int kind) {
        if (resetting) return;
        resetting = true;
        Log.i(TAG, "image reset " + (kind == RESET_IMAGE ? "PICTURE" : "ADVANCE") + " start");
        List<Runnable> steps = new ArrayList<>();
        if (kind == RESET_IMAGE) {
            steps.add(session::resetImageSettings);
            steps.add(this::resetLight);
            steps.add(session::resetAdvance);
            steps.add(this::resetProjector);
        } else {
            steps.add(session::resetAdvance);
        }
        resetSteps.clear();
        resetSteps.addAll(steps);
        main.post(resetNext);
    }

    /** Runs the reset's next step, then the next one {@link #RESET_STEP_MS} later; after the last, VAVA's Back. */
    private void resetNext() {
        Runnable s = resetSteps.poll();
        if (s != null) {
            s.run();
            main.postDelayed(resetNext, RESET_STEP_MS);
            return;
        }
        Log.i(TAG, "image reset done; status " + session.status());
        resetting = false;
        closeConfirm();
        pop();                      // VAVA's onConfirm: Back
    }

    /**
     * VAVA resetLight: Settings light_model = 1, light_brightness = 9, then the light preset command of row 8. Done
     * by the light screen's own path (Task 9): HardwareGuard.setLight(1, STORED) is exactly VAVA's OK on Standard
     * (light_model = 1, command row 8, light_brightness = 9), with the heat lock, the preset table and the put-back
     * when the command is not sent. Logged by the guard ("light write request=mode:1 ...").
     *
     * <p>This screen runs in ":image", with its own guard and heat lock, which starts locked: a Reset confirmed soon
     * after opening the screen would be refused. So the light step is held as the light screen holds a press
     * ({@link LightReset}): sent the moment the lock opens, if that is within {@link LightSession#START_HOLD_MS};
     * refused at once when the lock is on for a real reason (hot reading, sensor error, VAVA's warning screen), or
     * when the hold runs out. A refusal shows the light screen's own refusal toast; nothing is ever sent past the lock.
     */
    private void resetLight() {
        if (!guard.available()) {
            Log.w(TAG, "image reset: light step skipped: SmcService not available");
            return;
        }
        new LightReset(getApplicationContext(), guard).start();
    }

    /**
     * Image > Reset's light step, held while the heat lock is only starting. Not tied to the screen: it keeps the
     * guard's event registration (so the temperatures, and with them the lock, keep coming) until it ends, even if
     * the screen closes meanwhile; the refusal toast uses the application context. HardwareGuard.setLight checks the
     * lock again just before the command (under the lock). Main thread.
     */
    private static final class LightReset implements HardwareGuard.Listener, Runnable {
        private static final long POLL_MS = 250;

        private final Context app;
        private final HardwareGuard guard;
        private final Handler main = new Handler(Looper.getMainLooper());
        private long until;
        private boolean ended;

        LightReset(Context app, HardwareGuard guard) {
            this.app = app;
            this.guard = guard;
        }

        void start() {
            guard.start(this);
            String why = guard.heatLockSource();
            if (why == null) {
                send();
            } else if (!guard.heatLockStarting()) {
                refused(why, "");
            } else {
                until = SystemClock.elapsedRealtime() + LightSession.START_HOLD_MS;
                Log.i(TAG, "image reset: light step held: heat lock starting (" + why + ")");
                main.postDelayed(this, POLL_MS);
            }
        }

        @Override
        public void run() {
            if (ended) return;
            String why = guard.heatLockSource();
            if (why == null) {
                Log.i(TAG, "image reset: light step released: heat lock open");
                send();
            } else if (!guard.heatLockStarting()) {
                refused(why, " (while held)");
            } else if (SystemClock.elapsedRealtime() >= until) {
                refused(why, " (held " + LightSession.START_HOLD_MS + " ms)");
            } else {
                main.postDelayed(this, POLL_MS);
            }
        }

        @Override
        public void onServiceChanged(boolean available) {
            if (!available && !ended) {
                Log.w(TAG, "image reset: light step not sent: SmcService not available");
                end();
            }
        }

        private void send() {
            guard.setLightAsync(LightPresets.MODEL_SECOND_FIXED, LightPlan.STORED, r -> {
                Log.i(TAG, "image reset: light step " + (r.sent ? "sent" : "not sent") + " (" + r.text + ")");
                if (!r.sent && r.text != null && r.text.startsWith("refused: heat lock")) toast();
                end();
            });
        }

        private void refused(String why, String how) {
            Log.w(TAG, "image reset: light step not sent: heat lock " + why + how);
            toast();
            end();
        }

        private void toast() {
            Toast.makeText(app, R.string.light_refused, Toast.LENGTH_SHORT).show();
        }

        private void end() {
            if (ended) return;
            ended = true;
            main.removeCallbacks(this);
            guard.stop(this);
        }
    }

    /**
     * VAVA's ConfirmWindow.resetProjector: keystone read, STARTUP with those values, SET zeros, TERMINATE zeros (no
     * SAVE), then projection mode 0 (Settings projection_mode and setProjectionMirrorType) only if the keystone
     * steps all succeeded. HardwareGuard.resetProjectorLikeVavaAsync; every call is logged by the guard. Not the
     * keystone screen's own Reset (SET/SAVE zeros).
     */
    private void resetProjector() {
        if (!guard.available()) {
            Log.w(TAG, "image reset: keystone and projection steps skipped: SmcService not available");
            return;
        }
        guard.resetProjectorLikeVavaAsync((k, w) -> Log.i(TAG, "image reset: keystone steps " + (k.ok ? "ok" : "failed")
                + " (" + k.text + "), projection " + (w == null ? "not attempted" : w.text)));
    }

    // -----------------------------------------------------------------------------------------------------------
    // keys
    // -----------------------------------------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            // Started as the HDMI menu: MENU closes the whole activity, from any level opened in it (VAVA does
            // nothing; decided 2026-12-17). Started from Prism Settings: passed on as before.
            // The close waits for the key up of a press that went down here (onKeyUp): the whole press, repeats
            // included, stays with this window, so a held MENU never reaches LiveTV (which would open the panel again).
            HdmiMenu.MenuKey k = HdmiMenu.onMenu(panelStart(), event.getRepeatCount(), resetting);
            if (k == HdmiMenu.MenuKey.CLOSE) {
                event.startTracking();
                return true;
            }
            if (k == HdmiMenu.MenuKey.IGNORE) return true;
        }
        if (resetting) return true;
        if (confirm != null) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            return super.onKeyDown(keyCode, event);
        }
        int screen = stack.isEmpty() ? -1 : stack.peek()[0];
        if (screen == SLIDER_IMAGE || screen == SLIDER_GAIN) {
            int page = stack.peek()[1];
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: sliderStep(-1); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: sliderStep(1); return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (page > 0) sliderPage(page - 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (page < sliderParams.length - 1) sliderPage(page + 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: return true;
                default: return super.onKeyDown(keyCode, event);
            }
        }
        if (screen == ROOT || screen == SETTINGS || screen == ADVANCED || screen == COLOR_TEMP
                || screen == INPUT || screen == SUB_3D || screen == SUB_ASPECT) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;          // VAVA: nothing
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {                    // VAVA: Right opens a row with a chevron
                View f = getCurrentFocus();
                if (f != null && Boolean.TRUE.equals(f.getTag()) && event.getRepeatCount() == 0) f.performClick();
                return true;
            }
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() > 0) {
            return true;            // a held OK is one press
        }
        return super.onKeyDown(keyCode, event);
    }

    /**
     * Any key but MENU pressed in the HDMI menu counts as the user's own focus. Here and not in onKeyDown: the
     * panel's ScrollView takes Up/Down (it moves the focus) before onKeyDown would see them.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() != KeyEvent.KEYCODE_MENU
                && !stack.isEmpty() && stack.peek()[0] == INPUT) {
            inputFocusMoved = true;
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * MENU up: closes the HDMI menu only for a press whose down came here (tracked) and was not cancelled. The up of the
     * press that opened the panel (its down went to LiveTV) is not tracked and does nothing.
     */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && panelStart()) {
            if (event.isTracking() && !event.isCanceled() && !resetting) {
                finish();
                Log.i(TAG, "hdmi menu closed by MENU");
            }
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (resetting) return;
        if (confirm != null) {
            closeConfirm();
            return;
        }
        pop();                      // no write on Back, as VAVA
    }

    // -----------------------------------------------------------------------------------------------------------
    // test hook
    // -----------------------------------------------------------------------------------------------------------

    /** True only for an intent that came through the permission-protected alias (the plain screen ignores extras). */
    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.ImageHook".equals(i.getComponent().getClassName());
    }

    private void hook(Intent i) {
        if (!viaHook(i)) return;
        if (i.getBooleanExtra("undo", false)) {
            session.undo();
        } else if (i.hasExtra("tv") && i.hasExtra("value")) {
            session.setTv(i.getStringExtra("tv"), i.getIntExtra("value", Integer.MIN_VALUE), "hook");
        } else if (i.hasExtra("global") && i.hasExtra("value")) {
            session.putGlobal(i.getStringExtra("global"), i.getIntExtra("value", Integer.MIN_VALUE), "hook");
        } else if (!i.getBooleanExtra("status", false)) {
            Log.i(TAG, "image hook: nothing asked");
        }
        Log.i(TAG, "status " + session.status());
        Log.i(TAG, "image hook done written=" + session.written());
        if (!stack.isEmpty() && confirm == null && !resetting && !childOpen) {     // a child on top: shown on return
            int s = stack.peek()[0];
            // shows the new values (these screens write nothing on open); the 3D / Aspect lists too, so the dot follows
            // a hook undo (review 2026-12-18)
            if (s == ROOT || s == SETTINGS || s == INPUT || s == SUB_ASPECT || s == SUB_3D) show();
        }
    }
}
