package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

import org.prism.projector.core.AbRepeat;
import org.prism.projector.core.LoopMode;
import org.prism.projector.core.VideoFit;

/**
 * The Video menu (mockups 07, 08, 11): a right glass panel over the film with two levels. The first level lists
 * Image mode, Audio mode, Video ratio, Zoom, Subtitle, Sound Track, Speed, Loop mode, A-B repeat, Jump to time and
 * Video info, each with its value; OK opens the row's list (second level, the value in use has the filled radio),
 * starts the screen, or (A-B repeat) acts in place. The Subtitle list carries the appearance rows (Size, Colour,
 * Position, Delay, Encoding) under the choices; Left/Right (or OK, forwards) change them live. Video info is a panel
 * of its own at the bottom right. Back goes up a level, then closes; Menu closes.
 *
 * <p>The menu draws only; every value lives in {@link VideoPlayerActivity}, which logs each choice as
 * {@code media menu ROW VALUE}.
 */
final class VideoMenu {
    /** 1080p sizes (mockup 07: panel 640 wide, 40 from the edges; rows 68 high). */
    static final int PANEL_W = 640, EDGE = 40, RADIUS = 36, PAD = 22, ROW_H = 68, ROW_RADIUS = 20;

    static final int I_IMAGE = 1, I_AUDIO = 2, I_RATIO = 3, I_ZOOM = 4, I_CC = 5, I_TRACK = 6, I_SPEED = 7,
            I_LOOP = 8, I_AB = 9, I_JUMP = 10, I_INFO = 11;

    private static final int MAIN = 0, LIST = 1, SUBS = 2, INFO = 3;

    static final VideoFit.Ratio[] RATIOS = {VideoFit.Ratio.ADAPTIVE, VideoFit.Ratio.FULL, VideoFit.Ratio.R4_3,
            VideoFit.Ratio.R16_9, VideoFit.Ratio.OVERSCAN};
    static final int[] ZOOMS = {1, 2, 4};
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    static final LoopMode[] LOOPS = {LoopMode.ONCE, LoopMode.ONE, LoopMode.ALL};

    /** What a row does: OK, and (appearance rows) Left/Right. */
    private static final class Action {
        final Runnable ok;
        final IntConsumer step;
        /** OK opens a list: Right does the same on the first level. */
        final boolean opens;

        Action(Runnable ok, IntConsumer step, boolean opens) {
            this.ok = ok;
            this.step = step;
            this.opens = opens;
        }
    }

    private final VideoPlayerActivity a;
    private final FrameLayout root;
    private LinearLayout panel;
    private TextView title;
    private LinearLayout list;
    private ScrollView scroll;
    private LinearLayout infoPanel;
    private final List<View> rows = new ArrayList<>();
    /** Per row (same index as rows): its action, its radio (choices only). */
    private final List<Action> actions = new ArrayList<>();
    private final List<Radio> radios = new ArrayList<>();
    private int focus = -1, level = MAIN, mainFocus;
    /** Video info opened straight from the INFO key: Back closes. */
    private boolean infoOnly;

    VideoMenu(VideoPlayerActivity a, FrameLayout root) {
        this.a = a;
        this.root = root;
    }

    boolean isOpen() {
        return panel != null || infoPanel != null;
    }

    void open() {
        openAt(I_IMAGE);
    }

    /**
     * Opens the first level with row {@code id} (I_IMAGE ... I_INFO) focused: back from Image mode, Audio mode or the
     * Jump card, the menu comes back on the row that opened it. The first level lists the rows in I_ order (showMain).
     */
    void openAt(int id) {
        infoOnly = false;
        mainFocus = Math.max(0, id - I_IMAGE);
        showMain();
        a.log("media menu open" + (id != I_IMAGE ? " at " + id : ""));
    }

    /** Video info shows alone (opened by INFO). */
    boolean isInfoOnly() {
        return infoOnly && infoPanel != null && panel == null;
    }

    /** The INFO key: Video info alone. */
    void openInfo() {
        infoOnly = true;
        showInfo();
    }

    void close() {
        if (panel != null) root.removeView(panel);
        if (infoPanel != null) root.removeView(infoPanel);
        panel = null;
        infoPanel = null;
        list = null;
        clearRows();
        focus = -1;
        level = MAIN;
        a.log("media menu closed");
    }

    /** Values changed from outside (a new file, CAPTIONS): rebuild what shows. */
    void refresh() {
        if (panel == null) return;
        int f = focus;
        if (level == MAIN) {
            mainFocus = f;
            showMain();
        } else if (level == SUBS) {
            showSubtitles(f);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Panel
    // -----------------------------------------------------------------------------------------------------------

    private void ensurePanel() {
        if (infoPanel != null) {
            root.removeView(infoPanel);
            infoPanel = null;
        }
        if (panel != null) return;
        Context c = a;
        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        MediaUi.glass(panel, RADIUS);
        panel.setPadding(Ui.px(c, PAD), Ui.px(c, 14), Ui.px(c, PAD), Ui.px(c, PAD));
        Ui.noClip(panel);
        title = MediaUi.label(c, "", 34, 600, Ui.INK_ON);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        panel.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84)));
        scroll = new Ui.PanelScroll(c, Ui.px(c, PAD));      // clips rows to the panel
        scroll.setFocusable(false);
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Ui.px(c, 4), 0, Ui.px(c, 4));
        Ui.noClip(list);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = MediaUi.at(Ui.px(c, PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP);
        int e = Ui.px(c, EDGE);
        lp.setMargins(e, e, e, e);
        root.addView(panel, lp);
    }

    private void begin(CharSequence t, int lvl) {
        ensurePanel();
        level = lvl;
        title.setText(t);
        list.removeAllViews();
        clearRows();
        focus = -1;
    }

    private void clearRows() {
        rows.clear();
        actions.clear();
        radios.clear();
    }

    private void focusRow(int i) {
        if (rows.isEmpty()) return;
        focus = Math.max(0, Math.min(rows.size() - 1, i));
        rows.get(focus).requestFocus();
    }

    // -----------------------------------------------------------------------------------------------------------
    // First level (mockup 07)
    // -----------------------------------------------------------------------------------------------------------

    private void showMain() {
        begin(a.menuTitle(), MAIN);
        addRow(I_IMAGE, a.getText(R.string.media_image_mode), null, true,
                new Action(() -> a.openImageMode(), null, true));
        addRow(I_AUDIO, a.getText(R.string.media_audio_mode), null, true,
                new Action(() -> a.openAudioMode(), null, true));
        addRow(I_RATIO, a.getText(R.string.media_video_ratio), ratioLabel(a.ratio()), true,
                new Action(this::showRatios, null, true));
        addRow(I_ZOOM, a.getText(R.string.media_zoom), a.zoom() + "x", true,
                new Action(this::showZooms, null, true));
        addRow(I_CC, a.getText(R.string.media_subtitle), a.subtitleLabel(), true,
                new Action(() -> showSubtitles(-1), null, true));
        addRow(I_TRACK, a.getText(R.string.media_sound_track), a.soundLabel(), true,
                new Action(this::showSounds, null, true));
        addRow(I_SPEED, a.getText(R.string.media_speed), speedLabel(a.speed()), true,
                new Action(this::showSpeeds, null, true));
        addRow(I_LOOP, a.getText(R.string.media_loop_mode), loopLabel(a.loop()), true,
                new Action(this::showLoops, null, true));
        final TextView[] ab = new TextView[1];
        ab[0] = addRow(I_AB, a.getText(R.string.media_ab_repeat), abLabel(a.abState()), false,
                new Action(() -> ab[0].setText(abLabel(a.abPress())), null, false));
        addRow(I_JUMP, a.getText(R.string.media_jump_time), null, true, new Action(() -> {
            close();
            a.openJump();
        }, null, true));
        addRow(I_INFO, a.getText(R.string.media_video_info), null, true, new Action(() -> {
            infoOnly = false;
            showInfo();
        }, null, true));
        focusRow(mainFocus);
    }

    private void back() {
        if (level == MAIN || (level == INFO && infoOnly)) {
            close();
            return;
        }
        showMain();
    }

    CharSequence ratioLabel(VideoFit.Ratio r) {
        switch (r) {
            case FULL: return a.getText(R.string.media_ratio_full);
            case R4_3: return "4:3";
            case R16_9: return "16:9";
            case OVERSCAN: return a.getText(R.string.media_ratio_overscan);
            default: return a.getText(R.string.media_ratio_adaptive);
        }
    }

    static String speedLabel(float s) {
        String t = Float.toString(s);
        if (t.endsWith(".0")) t = t.substring(0, t.length() - 2);
        return t + "x";
    }

    CharSequence loopLabel(LoopMode m) {
        switch (m) {
            case ONE: return a.getText(R.string.media_repeat_current);
            case ALL: return a.getText(R.string.media_repeat_all);
            default: return a.getText(R.string.media_repeat_once);
        }
    }

    CharSequence abLabel(AbRepeat.State s) {
        switch (s) {
            case A_SET: return "A";
            case ON: return "A-B";
            default: return a.getText(R.string.media_off);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Second level: one choice per list
    // -----------------------------------------------------------------------------------------------------------

    private void showChoices(int titleRes, CharSequence[] labels, int selected, IntConsumer choose) {
        mainFocus = focus;
        begin(a.getText(titleRes), LIST);
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            addRadio(labels[i], null, i == selected, () -> {
                choose.accept(k);
                markRadio(k);
            });
        }
        focusRow(Math.max(0, selected));
    }

    private void markRadio(int k) {
        for (int i = 0; i < radios.size(); i++) {
            Radio r = radios.get(i);
            if (r != null) r.set(i == k);
        }
    }

    private void showRatios() {
        CharSequence[] l = new CharSequence[RATIOS.length];
        int sel = 0;
        for (int i = 0; i < l.length; i++) {
            l[i] = ratioLabel(RATIOS[i]);
            if (RATIOS[i] == a.ratio()) sel = i;
        }
        showChoices(R.string.media_video_ratio, l, sel, k -> a.setRatio(RATIOS[k]));
    }

    private void showZooms() {
        CharSequence[] l = new CharSequence[ZOOMS.length];
        int sel = 0;
        for (int i = 0; i < l.length; i++) {
            l[i] = ZOOMS[i] + "x";
            if (ZOOMS[i] == a.zoom()) sel = i;
        }
        showChoices(R.string.media_zoom, l, sel, k -> a.setZoom(ZOOMS[k]));
    }

    private void showSpeeds() {
        CharSequence[] l = new CharSequence[SPEEDS.length];
        int sel = 2;
        for (int i = 0; i < l.length; i++) {
            l[i] = speedLabel(SPEEDS[i]);
            if (Math.abs(SPEEDS[i] - a.speed()) < 0.01f) sel = i;
        }
        showChoices(R.string.media_speed, l, sel, k -> a.chooseSpeed(SPEEDS[k]));
    }

    private void showLoops() {
        CharSequence[] l = new CharSequence[LOOPS.length];
        int sel = 0;
        for (int i = 0; i < l.length; i++) {
            l[i] = loopLabel(LOOPS[i]);
            if (LOOPS[i] == a.loop()) sel = i;
        }
        showChoices(R.string.media_loop_mode, l, sel, k -> a.chooseLoop(LOOPS[k]));
    }

    private void showSounds() {
        List<VideoPlayerActivity.Choice> t = a.soundChoices();
        if (t.isEmpty()) {
            mainFocus = focus;
            begin(a.getText(R.string.media_sound_track), LIST);
            addNote(a.getText(R.string.media_no_audio_track));
            a.log("media menu sound none");
            return;
        }
        CharSequence[] l = new CharSequence[t.size()];
        int sel = 0;
        for (int i = 0; i < l.length; i++) {
            l[i] = t.get(i).label;
            if (t.get(i).selected) sel = i;
        }
        showChoices(R.string.media_sound_track, l, sel, k -> a.chooseSound(t.get(k)));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Subtitle list and appearance (mockup 08)
    // -----------------------------------------------------------------------------------------------------------

    private void showSubtitles(int keepFocus) {
        if (level == MAIN) mainFocus = focus;
        begin(a.getText(R.string.media_subtitle), SUBS);
        List<VideoPlayerActivity.Choice> opts = a.subtitleChoices();
        int sel = 0;
        for (int i = 0; i < opts.size(); i++) {
            final VideoPlayerActivity.Choice o = opts.get(i);
            final int k = i;
            if (o.selected) sel = i;
            addRadio(o.label, o.tag, o.selected, () -> {
                a.chooseSubtitle(o);
                markRadio(k);
            });
        }
        if (opts.size() <= 1) addNote(a.getText(R.string.media_no_subtitle));
        addDivider();
        Context c = a;
        addValueRow(a.getText(R.string.media_sub_size), sizeSample(c, a.subSize()), d -> {
            int i = indexOf(VideoPlayerActivity.SUB_SIZES, a.subSize());
            a.setSubSize(VideoPlayerActivity.SUB_SIZES[wrap(i + d, VideoPlayerActivity.SUB_SIZES.length)]);
            return sizeSample(c, a.subSize());
        });
        addValueRow(a.getText(R.string.media_sub_colour), swatch(c, a.subColour()), d -> {
            int i = indexOf(VideoPlayerActivity.SUB_COLOURS, a.subColour());
            a.setSubColour(VideoPlayerActivity.SUB_COLOURS[wrap(i + d, VideoPlayerActivity.SUB_COLOURS.length)]);
            return swatch(c, a.subColour());
        });
        addValueRow(a.getText(R.string.media_sub_position), valueText(c, String.valueOf(a.subPosition())), d -> {
            a.setSubPosition(Math.max(0, Math.min(10, a.subPosition() + d)));
            return valueText(c, String.valueOf(a.subPosition()));
        });
        addValueRow(a.getText(R.string.media_sub_delay), valueText(c, delayLabel(a.subDelay())), d -> {
            a.setSubDelay(Math.max(-10000, Math.min(10000, a.subDelay() + d * 250)));
            return valueText(c, delayLabel(a.subDelay()));
        });
        addValueRow(a.getText(R.string.media_sub_encoding), valueText(c, encodingLabel()), d -> {
            String[] e = VideoPlayerActivity.ENCODINGS;
            int i = 0;
            for (int k = 0; k < e.length; k++) if (e[k].equals(a.subEncoding())) i = k;
            a.setSubEncoding(e[wrap(i + d, e.length)]);
            return valueText(c, encodingLabel());
        });
        focusRow(keepFocus >= 0 ? keepFocus : sel);
    }

    private static int indexOf(int[] v, int x) {
        for (int i = 0; i < v.length; i++) if (v[i] == x) return i;
        return 0;
    }

    private static int wrap(int i, int n) {
        return ((i % n) + n) % n;
    }

    /** "+0.25 s" in the localised seconds unit of {@code media_seconds}. */
    private String delayLabel(int ms) {
        String n = ms == 0 ? "0" : String.format(java.util.Locale.ROOT, "%+.2f", ms / 1000f);
        return a.getString(R.string.media_seconds).replace("%1$d", n);
    }

    /** Auto shows no value (the menu has no "Auto" text); a fixed choice its charset name. */
    private String encodingLabel() {
        String e = a.subEncoding();
        return VideoPlayerActivity.ENC_AUTO.equals(e) ? "" : e;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Video info (mockup 11)
    // -----------------------------------------------------------------------------------------------------------

    private void showInfo() {
        if (panel != null) {
            if (level == MAIN) mainFocus = focus;
            root.removeView(panel);
            panel = null;
        }
        if (infoPanel != null) root.removeView(infoPanel);
        level = INFO;
        clearRows();
        focus = -1;
        Context c = a;
        LinearLayout p = new LinearLayout(c);
        p.setOrientation(LinearLayout.VERTICAL);
        MediaUi.glass(p, RADIUS);
        p.setPadding(Ui.px(c, PAD + 26), Ui.px(c, 18), Ui.px(c, PAD + 26), Ui.px(c, 30));
        TextView t = MediaUi.label(c, a.getText(R.string.media_video_info), 34, 600, Ui.INK_ON);
        t.setGravity(Gravity.CENTER_VERTICAL);
        p.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84)));
        VideoPlayerActivity.Info info = a.info();
        infoLine(p, R.string.media_info_name, info.name);
        infoLine(p, R.string.media_info_resolution, info.resolution);
        infoLine(p, R.string.media_video, info.video);
        infoLine(p, R.string.media_audio, info.audio);
        infoLine(p, R.string.media_info_size, info.size);
        infoLine(p, R.string.media_info_duration, info.duration);
        FrameLayout.LayoutParams lp = MediaUi.at(Ui.px(c, PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.BOTTOM);
        int e = Ui.px(c, EDGE);
        lp.setMargins(e, e, e, e);
        root.addView(p, lp);
        infoPanel = p;
        a.log("media menu info name=" + info.name + " resolution=" + info.resolution + " video=" + info.video
                + " audio=" + info.audio + " size=" + info.size + " duration=" + info.duration);
    }

    private void infoLine(LinearLayout p, int label, CharSequence value) {
        Context c = a;
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = MediaUi.label(c, a.getText(label), 27, 500, Ui.INK_ON);
        r.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = MediaUi.label(c, value == null || value.length() == 0 ? "-" : value, 24, 400, Ui.INK_DIM);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        MediaUi.tabular(v);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vp.leftMargin = Ui.px(c, 24);
        r.addView(v, vp);
        p.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, ROW_H)));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    /** Keys while the menu is open; false for keys it leaves to the player (media keys, volume). */
    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        Action act = focus >= 0 && focus < actions.size() ? actions.get(focus) : null;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
                if (first) back();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) close();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && !rows.isEmpty()) {
                    int to = focus + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (to < 0 || to >= rows.size()) MediaUi.shake(rows.get(focus).getParent() == list
                            ? rows.get(focus) : panel);
                    else focusRow(to);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                if (!down) return true;
                int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (act != null && act.step != null) {
                    act.step.accept(dir);
                } else if (dir < 0 && level != MAIN) {
                    if (first) back();
                } else if (dir > 0 && act != null && act.opens && first) {
                    act.ok.run();
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && act != null) {
                    if (act.step != null) act.step.accept(1);
                    else act.ok.run();
                }
                return true;
            default:
                return false;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Rows
    // -----------------------------------------------------------------------------------------------------------

    private LinearLayout baseRow() {
        Context c = a;
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setFocusableInTouchMode(true);
        r.setBackground(MediaUi.focusBg(c, Ui.fx(c, ROW_RADIUS)));
        r.setStateListAnimator(Ui.focusScale(r, MediaUi.FOCUS_SCALE));
        r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        return r;
    }

    private void add(LinearLayout r, Action act, Radio radio) {
        actions.add(act);
        radios.add(radio);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(a, ROW_H));
        lp.bottomMargin = Ui.px(a, 6);
        list.addView(r, lp);
        rows.add(r);
    }

    private TextView rowLabel(CharSequence s) {
        TextView l = MediaUi.label(a, s, 27, 500, Ui.INK_ON);
        l.setDuplicateParentStateEnabled(true);
        return l;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** First-level row: icon, label, value (may be null), chevron. Returns the value view. */
    private TextView addRow(int icon, CharSequence label, CharSequence value, boolean chevron, Action act) {
        Context c = a;
        LinearLayout r = baseRow();
        Icon ic = new Icon(c, icon);
        ic.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32));
        ip.rightMargin = Ui.px(c, 22);
        r.addView(ic, ip);
        r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = valueText(c, value == null ? "" : value);
        r.addView(v, wrap());
        addChevron(r, chevron);
        add(r, act, null);
        return v;
    }

    private void addChevron(LinearLayout r, boolean visible) {
        Context c = a;
        Ui.Chevron ch = new Ui.Chevron(c);
        ch.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 24));
        cp.leftMargin = Ui.px(c, 14);
        r.addView(ch, cp);
        if (!visible) ch.setVisibility(View.INVISIBLE);
    }

    private TextView valueText(Context c, CharSequence s) {
        TextView v = MediaUi.label(c, s, 24, 400, 0);
        v.setTextColor(Ui.valueInk());
        v.setDuplicateParentStateEnabled(true);
        v.setMaxWidth(Ui.px(c, 300));
        return v;
    }

    /** Second-level choice: radio, label, tag (External / Built-in, may be null). */
    private void addRadio(CharSequence label, CharSequence tag, boolean checked, Runnable ok) {
        Context c = a;
        LinearLayout r = baseRow();
        Radio rd = new Radio(c);
        rd.set(checked);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
        rp.rightMargin = Ui.px(c, 20);
        r.addView(rd, rp);
        r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (tag != null) {
            TextView t = valueText(c, tag);
            LinearLayout.LayoutParams tp = wrap();
            tp.leftMargin = Ui.px(c, 16);
            r.addView(t, tp);
        }
        add(r, new Action(ok, null, false), rd);
    }

    /** What an appearance row shows for its value. */
    private interface Step {
        View apply(int dir);
    }

    /** Appearance row: label, value view (replaced on each change), chevron. Left/Right step, OK steps forwards. */
    private void addValueRow(CharSequence label, View value, Step step) {
        Context c = a;
        final LinearLayout r = baseRow();
        r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout slot = new FrameLayout(c);
        slot.setDuplicateParentStateEnabled(true);
        slot.addView(value, slotParams(value));
        r.addView(slot, wrap());
        addChevron(r, true);
        add(r, new Action(null, d -> {
            View v = step.apply(d);
            slot.removeAllViews();
            v.setDuplicateParentStateEnabled(true);
            slot.addView(v, slotParams(v));
            slot.refreshDrawableState();
        }, false), null);
    }

    /** A value view's own size (the colour swatch has one), else its text's; centred at the right. */
    private static FrameLayout.LayoutParams slotParams(View v) {
        ViewGroup.LayoutParams own = v.getLayoutParams();
        FrameLayout.LayoutParams lp = MediaUi.at(own != null ? own.width : ViewGroup.LayoutParams.WRAP_CONTENT,
                own != null ? own.height : ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.END);
        return lp;
    }

    /** A line that cannot be chosen (no subtitle files, no sound tracks). */
    private void addNote(CharSequence s) {
        TextView t = MediaUi.label(a, s, 24, 400, Ui.INK_DIM);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(Ui.px(a, 26), 0, Ui.px(a, 26), 0);
        list.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(a, ROW_H)));
    }

    private void addDivider() {
        View line = new View(a);
        line.setBackgroundColor(0x24FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.px(a, 2)));
        lp.setMargins(Ui.px(a, 26), Ui.px(a, 14), Ui.px(a, 26), Ui.px(a, 14));
        list.addView(line, lp);
    }

    /** "Aa" at the subtitle size's scale (36 / 48 / 60 → 20 / 26 / 32): the size without a word. */
    private static View sizeSample(Context c, int px) {
        TextView t = MediaUi.label(c, "Aa", Math.round(px * 0.54f), 600, 0);
        t.setTextColor(Ui.valueInk());
        return t;
    }

    /** The subtitle colour as a round swatch. */
    private static View swatch(Context c, int argb) {
        View v = new View(c);
        v.setBackground(Ui.shape(argb, Ui.fx(c, 14), Math.max(1, Ui.px(c, 2)), 0x59FFFFFF));
        v.setLayoutParams(new FrameLayout.LayoutParams(Ui.px(c, 28), Ui.px(c, 28)));
        return v;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Drawings
    // -----------------------------------------------------------------------------------------------------------

    /** The radio of a choice: an outlined circle, filled dot while chosen. */
    static final class Radio extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;

        Radio(Context c) {
            super(c);
        }

        void set(boolean v) {
            if (on == v) return;
            on = v;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()), cx = getWidth() / 2f, cy = getHeight() / 2f;
            float w = Ui.fx(getContext(), 2.5f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w);
            p.setColor(on ? 0xFFFFFFFF : 0x8CFFFFFF);
            cv.drawCircle(cx, cy, s / 2 - w, p);
            if (on) {
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(cx, cy, s * 0.24f, p);
            }
        }
    }

    /** Row icons on a 24 x 24 grid, stroked as the mockup's (white, 1.8). */
    static final class Icon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final int kind;

        Icon(Context c, int kind) {
            super(c);
            this.kind = kind;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            cv.save();
            cv.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            cv.scale(s, s);
            p.setColor(Ui.INK_ON);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.8f);
            path.reset();
            switch (kind) {
                case I_IMAGE:
                    cv.drawCircle(12, 12, 4, p);
                    for (int i = 0; i < 8; i++) {
                        double t = Math.PI / 4 * i;
                        cv.drawLine(12 + (float) Math.cos(t) * 7, 12 + (float) Math.sin(t) * 7,
                                12 + (float) Math.cos(t) * 9.5f, 12 + (float) Math.sin(t) * 9.5f, p);
                    }
                    break;
                case I_AUDIO:
                    path.moveTo(4, 9.5f);
                    path.lineTo(7.5f, 9.5f);
                    path.lineTo(12, 5.5f);
                    path.lineTo(12, 18.5f);
                    path.lineTo(7.5f, 14.5f);
                    path.lineTo(4, 14.5f);
                    path.close();
                    cv.drawPath(path, p);
                    r.set(11, 8.5f, 18, 15.5f);
                    cv.drawArc(r, -60, 120, false, p);
                    r.set(11, 5, 21.5f, 19);
                    cv.drawArc(r, -60, 120, false, p);
                    break;
                case I_RATIO:
                    r.set(3, 5.5f, 21, 18.5f);
                    cv.drawRoundRect(r, 2.5f, 2.5f, p);
                    path.moveTo(6.5f, 11);
                    path.lineTo(6.5f, 9);
                    path.lineTo(8.5f, 9);
                    path.moveTo(17.5f, 13);
                    path.lineTo(17.5f, 15);
                    path.lineTo(15.5f, 15);
                    cv.drawPath(path, p);
                    break;
                case I_ZOOM:
                    cv.drawCircle(10.5f, 10.5f, 6.5f, p);
                    cv.drawLine(15.5f, 15.5f, 20.5f, 20.5f, p);
                    cv.drawLine(10.5f, 8, 10.5f, 13, p);
                    cv.drawLine(8, 10.5f, 13, 10.5f, p);
                    break;
                case I_CC:
                    r.set(3, 5.5f, 21, 18.5f);
                    cv.drawRoundRect(r, 3, 3, p);
                    r.set(6.5f, 9.5f, 11, 14.5f);
                    cv.drawArc(r, 45, 270, false, p);
                    r.set(13, 9.5f, 17.5f, 14.5f);
                    cv.drawArc(r, 45, 270, false, p);
                    break;
                case I_TRACK:
                    float[] hs = {3, 7, 12, 7, 3};
                    for (int i = 0; i < hs.length; i++) {
                        float x = 4 + i * 4;
                        cv.drawLine(x, 12 - hs[i] / 2 - 1.5f, x, 12 + hs[i] / 2 + 1.5f, p);
                    }
                    break;
                case I_SPEED:
                    r.set(3.5f, 5.5f, 20.5f, 22.5f);
                    cv.drawArc(r, 160, 220, false, p);
                    cv.drawLine(12, 14, 16, 9.5f, p);
                    break;
                case I_LOOP:
                    path.moveTo(4.5f, 11);
                    path.lineTo(4.5f, 9.5f);
                    path.quadTo(4.5f, 7, 7, 7);
                    path.lineTo(19, 7);
                    path.moveTo(16, 4);
                    path.lineTo(19, 7);
                    path.lineTo(16, 10);
                    path.moveTo(19.5f, 13);
                    path.lineTo(19.5f, 14.5f);
                    path.quadTo(19.5f, 17, 17, 17);
                    path.lineTo(5, 17);
                    path.moveTo(8, 14);
                    path.lineTo(5, 17);
                    path.lineTo(8, 20);
                    cv.drawPath(path, p);
                    break;
                case I_AB:
                    p.setStyle(Paint.Style.FILL);
                    p.setTextSize(13);
                    p.setTypeface(Ui.font(getContext(), 600));
                    p.setTextAlign(Paint.Align.CENTER);
                    p.setStrokeWidth(0);
                    cv.drawText("AB", 12, 16.5f, p);
                    break;
                case I_JUMP:
                    cv.drawCircle(12, 13, 8, p);
                    path.moveTo(12, 9);
                    path.lineTo(12, 13);
                    path.lineTo(14.5f, 15.5f);
                    path.moveTo(10, 2.5f);
                    path.lineTo(14, 2.5f);
                    cv.drawPath(path, p);
                    break;
                case I_INFO:
                    cv.drawCircle(12, 12, 9, p);
                    cv.drawLine(12, 11, 12, 16.5f, p);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(12, 7.8f, 1.1f, p);
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }
}
