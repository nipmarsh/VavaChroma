package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.prism.projector.core.Slideshow;

import java.util.ArrayList;
import java.util.List;

/**
 * The photo viewer's Menu (mockup 15): a darker glass panel at the right over the photo, titled with the file name.
 * Rows: Slideshow, Interval, Effect, Repeat (switch), Rotate, Zoom, Photo info, then Set as screensaver and Delete
 * under a divider (both only for a shown image on a storage volume). Built like VideoMenu / the music menu (640
 * wide, 40 from the edges, rows 68). Keys: Up/Down move (shake at the ends), OK or Right opens or applies, Left and
 * Back go up a level (Back closes from the first level), Menu closes.
 */
final class PhotoMenu {
    static final int PANEL_W = 640, EDGE = 40, RADIUS = 36, PAD = 22, ROW_H = 68, ROW_RADIUS = 20;
    static final int[] ZOOMS = {1, 2, 4};
    static final Slideshow.Effect[] EFFECTS = {Slideshow.Effect.NONE, Slideshow.Effect.DISSOLVE,
            Slideshow.Effect.WIPE, Slideshow.Effect.BOX, Slideshow.Effect.RANDOM};

    /** What the menu reads and changes; the viewer implements it. */
    interface Host {
        FrameLayout menuRoot();
        CharSequence photoName();
        int interval();
        void setInterval(int seconds);
        Slideshow.Effect effect();
        void setEffect(Slideshow.Effect e);
        boolean repeat();
        void setRepeat(boolean on);
        void startSlideshow();
        void rotateView();
        int zoom();
        void setZoom(int z);
        /** Name, resolution, size, date, camera, on the main thread. */
        void readInfo(InfoCallback cb);
        /** Delete is offered only for a shown image on a storage volume (the viewer is exported). */
        boolean canDelete();
        void askDelete();
        /** Copies the photo on screen into the screensaver folder and selects it ({@link Screensaver#set}). */
        void setScreensaver();
        void menuClosed();
    }

    interface InfoCallback {
        void done(CharSequence[] values);
    }

    private static final int MAIN = 0, INTERVAL = 1, EFFECT = 2, ZOOM = 3, INFO = 4;
    private static final int I_SLIDES = 101, I_EFFECT = 102, I_ROTATE = 103, I_DELETE = 104, I_SAVER = 105;

    private final Context c;
    private final Host host;
    private View dim;
    private LinearLayout panel;
    private LinearLayout list;
    private final List<View> rows = new ArrayList<>();
    private final List<Runnable> oks = new ArrayList<>();
    private final List<Boolean> opens = new ArrayList<>();
    private int focus = -1, level = MAIN, mainFocus;
    /** The Delete row on the first level, or -1. */
    private int deleteRow = -1;
    private int repeatRow = -1;
    private MusicPlayerActivity.Glyph repeatSwitch;

    PhotoMenu(Context c, Host host) {
        this.c = c;
        this.host = host;
    }

    boolean isOpen() {
        return panel != null;
    }

    void open() {
        if (isOpen()) return;
        FrameLayout root = host.menuRoot();
        dim = new View(c);
        dim.setBackgroundColor(0x66000000);
        root.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        mainFocus = 0;
        showMain();
        Log.i(PlayerEngine.TAG, "media photo menu open");
    }

    /** Opens the menu with the Delete row focused: Cancel or Back on the delete question comes back to it. */
    void openAtDelete() {
        open();
        if (level == MAIN && deleteRow >= 0) {
            mainFocus = deleteRow;
            focusRow(deleteRow);
        }
    }

    void close() {
        if (panel == null) return;
        FrameLayout root = host.menuRoot();
        root.removeView(panel);
        root.removeView(dim);
        panel = null;
        dim = null;
        list = null;
        rows.clear();
        oks.clear();
        opens.clear();
        focus = -1;
        level = MAIN;
        Log.i(PlayerEngine.TAG, "media photo menu closed");
        host.menuClosed();
    }

    private void begin(CharSequence title, int lvl) {
        FrameLayout root = host.menuRoot();
        if (panel != null) root.removeView(panel);
        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        MediaUi.glass(panel, RADIUS);
        panel.setPadding(Ui.px(c, PAD), Ui.px(c, 14), Ui.px(c, PAD), Ui.px(c, PAD));
        Ui.noClip(panel);
        TextView head = MediaUi.label(c, title, 34, 700, Ui.INK_ON);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84)));
        ScrollView scroll = new Ui.PanelScroll(c, Ui.px(c, PAD));      // clips rows to the panel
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
        level = lvl;
        rows.clear();
        oks.clear();
        opens.clear();
        focus = -1;
        repeatRow = -1;
        repeatSwitch = null;
    }

    private void showMain() {
        begin(host.photoName(), MAIN);
        addRow(I_SLIDES, c.getText(R.string.media_slideshow), null, true, () -> {
            close();
            host.startSlideshow();
        });
        addRow(VideoMenu.I_JUMP, c.getText(R.string.media_interval), seconds(host.interval()), true, () -> {
            mainFocus = focus;
            showInterval();
        });
        addRow(I_EFFECT, c.getText(R.string.media_effect), effectLabel(host.effect()), true, () -> {
            mainFocus = focus;
            showEffect();
        });
        repeatRow = rows.size();
        addRow(VideoMenu.I_LOOP, c.getText(R.string.media_repeat), null, false, () -> {
            host.setRepeat(!host.repeat());
            if (repeatSwitch != null) repeatSwitch.setOn(host.repeat());
        });
        addRow(I_ROTATE, c.getText(R.string.media_rotate), null, false, host::rotateView);
        addRow(VideoMenu.I_ZOOM, c.getText(R.string.media_zoom), host.zoom() + "x", true, () -> {
            mainFocus = focus;
            showZoom();
        });
        addRow(VideoMenu.I_INFO, c.getText(R.string.media_photo_info), null, true, () -> {
            mainFocus = focus;
            showInfo();
        });
        deleteRow = -1;
        if (!host.canDelete()) {
            focusRow(mainFocus);
            return;
        }
        View line = new View(c);
        line.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.px(c, 2)));
        dp.setMargins(Ui.px(c, 26), Ui.px(c, 10), Ui.px(c, 26), Ui.px(c, 16));
        list.addView(line, dp);
        addRow(I_SAVER, c.getText(R.string.media_set_screensaver), null, false, () -> {
            close();
            host.setScreensaver();
        });
        deleteRow = rows.size();
        addRow(I_DELETE, c.getText(R.string.media_delete), null, false, () -> {
            close();
            host.askDelete();
        });
        focusRow(mainFocus);
    }

    private void showInterval() {
        begin(c.getText(R.string.media_interval), INTERVAL);
        final List<MusicPlayerActivity.Glyph> radios = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < Slideshow.INTERVALS_S.length; i++) {
            final int k = i;
            boolean on = Slideshow.INTERVALS_S[i] == host.interval();
            if (on) sel = i;
            radios.add(addRadio(seconds(Slideshow.INTERVALS_S[i]), on, () -> {
                host.setInterval(Slideshow.INTERVALS_S[k]);
                for (int j = 0; j < radios.size(); j++) radios.get(j).setOn(j == k);
            }));
        }
        focusRow(sel);
    }

    private void showEffect() {
        begin(c.getText(R.string.media_effect), EFFECT);
        final List<MusicPlayerActivity.Glyph> radios = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < EFFECTS.length; i++) {
            final int k = i;
            boolean on = EFFECTS[i] == host.effect();
            if (on) sel = i;
            radios.add(addRadio(effectLabel(EFFECTS[i]), on, () -> {
                host.setEffect(EFFECTS[k]);
                for (int j = 0; j < radios.size(); j++) radios.get(j).setOn(j == k);
            }));
        }
        focusRow(sel);
    }

    private void showZoom() {
        begin(c.getText(R.string.media_zoom), ZOOM);
        final List<MusicPlayerActivity.Glyph> radios = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < ZOOMS.length; i++) {
            final int k = i;
            boolean on = ZOOMS[i] == host.zoom();
            if (on) sel = i;
            radios.add(addRadio(ZOOMS[i] + "x", on, () -> {
                host.setZoom(ZOOMS[k]);
                for (int j = 0; j < radios.size(); j++) radios.get(j).setOn(j == k);
            }));
        }
        focusRow(sel);
    }

    private void showInfo() {
        begin(c.getText(R.string.media_photo_info), INFO);
        final LinearLayout box = list;
        host.readInfo(v -> {
            if (panel == null || level != INFO || list != box) return;
            infoLine(R.string.media_info_name, v[0]);
            infoLine(R.string.media_info_resolution, v[1]);
            infoLine(R.string.media_info_size, v[2]);
            infoLine(R.string.media_info_date, v[3]);
            infoLine(R.string.media_info_camera, v[4]);
            Log.i(PlayerEngine.TAG, "media photo info name=" + v[0] + " resolution=" + v[1] + " size=" + v[2]
                    + " date=" + v[3] + " camera=" + v[4]);
        });
    }

    private void infoLine(int label, CharSequence value) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        r.addView(MediaUi.label(c, c.getText(label), 27, 500, Ui.INK_ON), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = MediaUi.label(c, value == null || value.length() == 0 ? "-" : value, 24, 400, Ui.INK_DIM);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        MediaUi.tabular(v);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vp.leftMargin = Ui.px(c, 24);
        r.addView(v, vp);
        list.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, ROW_H)));
    }

    private void back() {
        if (level == MAIN) close();
        else showMain();
    }

    private void focusRow(int i) {
        if (rows.isEmpty()) return;
        focus = Math.max(0, Math.min(rows.size() - 1, i));
        rows.get(focus).requestFocus();
    }

    /** Keys while the menu is open: it takes them all. */
    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        Runnable ok = focus >= 0 && focus < oks.size() ? oks.get(focus) : null;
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
                    if (to < 0 || to >= rows.size()) MediaUi.shake(rows.get(focus));
                    else focusRow(to);
                } else if (down && panel != null) {
                    MediaUi.shake(panel);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!first) return true;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && level != MAIN) back();
                else if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ok != null && opens.get(focus)) ok.run();
                else if (ok != null && level == MAIN && focus == repeatRow) ok.run(); // Repeat: Left/Right switch it
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && ok != null) ok.run();
                return true;
            default:
                return true;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Rows
    // -----------------------------------------------------------------------------------------------------------

    private CharSequence seconds(int s) {
        return c.getString(R.string.media_seconds, s);
    }

    CharSequence effectLabel(Slideshow.Effect e) {
        switch (e) {
            case DISSOLVE: return c.getText(R.string.media_effect_dissolve);
            case WIPE: return c.getText(R.string.media_effect_wipe);
            case BOX: return c.getText(R.string.media_effect_box);
            case RANDOM: return c.getText(R.string.media_effect_random);
            default: return c.getText(R.string.media_effect_none);
        }
    }

    private LinearLayout baseRow() {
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

    private void add(LinearLayout r, Runnable ok, boolean opensSomething) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(c, ROW_H));
        lp.bottomMargin = Ui.px(c, 6);
        list.addView(r, lp);
        rows.add(r);
        oks.add(ok);
        opens.add(opensSomething);
    }

    private TextView rowLabel(CharSequence s) {
        TextView l = MediaUi.label(c, s, 27, 500, Ui.INK_ON);
        l.setDuplicateParentStateEnabled(true);
        return l;
    }

    /** A first-level row: icon, label, value (or the Repeat switch), chevron for rows that open a level. */
    private TextView addRow(int icon, CharSequence label, CharSequence value, boolean chevron, Runnable ok) {
        LinearLayout r = baseRow();
        View ic = icon == I_SAVER ? new FilesActivity.Glyph(c, FilesActivity.Glyph.SAVER, Ui.INK_ON, 1.8f)
                : icon > 100 ? new Icon(c, icon) : new VideoMenu.Icon(c, icon);
        ic.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32));
        ip.rightMargin = Ui.px(c, 22);
        r.addView(ic, ip);
        r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = MediaUi.label(c, value == null ? "" : value, 24, 400, 0);
        v.setTextColor(Ui.valueInk());
        v.setDuplicateParentStateEnabled(true);
        v.setMaxWidth(Ui.px(c, 300));
        r.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (icon == VideoMenu.I_LOOP) {
            repeatSwitch = new MusicPlayerActivity.Glyph(c, MusicPlayerActivity.Glyph.SWITCH, 0);
            repeatSwitch.setOn(host.repeat());
            r.addView(repeatSwitch, new LinearLayout.LayoutParams(Ui.px(c, 64), Ui.px(c, 38)));
        }
        Ui.Chevron ch = new Ui.Chevron(c);
        ch.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 24));
        cp.leftMargin = Ui.px(c, 14);
        r.addView(ch, cp);
        if (!chevron) ch.setVisibility(View.GONE);
        add(r, ok, chevron);
        return v;
    }

    private MusicPlayerActivity.Glyph addRadio(CharSequence label, boolean checked, Runnable ok) {
        LinearLayout r = baseRow();
        MusicPlayerActivity.Glyph rd = new MusicPlayerActivity.Glyph(c, MusicPlayerActivity.Glyph.RADIO, Ui.INK_ON);
        rd.setOn(checked);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
        rp.rightMargin = Ui.px(c, 20);
        r.addView(rd, rp);
        r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        add(r, ok, false);
        return rd;
    }

    /** The photo rows' own icons on a 24 grid (white, 1.8), drawn as the mockup's: slideshow, effect, rotate, bin. */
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
                case I_SLIDES:
                    r.set(4, 3.5f, 20, 16.5f);
                    cv.drawRoundRect(r, 2.5f, 2.5f, p);
                    cv.drawLine(9, 20.5f, 15, 20.5f, p);
                    path.moveTo(10.5f, 7.5f);
                    path.lineTo(14.5f, 10);
                    path.lineTo(10.5f, 12.5f);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case I_EFFECT:
                    cv.drawLine(5, 19, 19, 5, p);
                    r.set(4, 4, 9, 9);
                    cv.drawRect(r, p);
                    r.set(15, 15, 20, 20);
                    cv.drawRect(r, p);
                    break;
                case I_ROTATE:
                    r.set(4.5f, 4.5f, 19.5f, 19.5f);
                    cv.drawArc(r, -60, 300, false, p);
                    path.moveTo(15.5f, 3.5f);
                    path.lineTo(16.5f, 7.5f);
                    path.lineTo(12.5f, 8.2f);
                    cv.drawPath(path, p);
                    break;
                case I_DELETE:
                    cv.drawLine(4, 6.5f, 20, 6.5f, p);
                    path.moveTo(9.5f, 6.5f);
                    path.lineTo(9.5f, 4);
                    path.lineTo(14.5f, 4);
                    path.lineTo(14.5f, 6.5f);
                    path.moveTo(6, 6.5f);
                    path.lineTo(7, 20);
                    path.lineTo(17, 20);
                    path.lineTo(18, 6.5f);
                    cv.drawPath(path, p);
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }
}
