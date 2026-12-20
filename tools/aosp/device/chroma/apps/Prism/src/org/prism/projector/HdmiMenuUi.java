package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The views of the HDMI menu (LiveTV's MENU panel, mockup build/prism-hdmi-menu/01-hdmi-menu.png): a right glass
 * panel over the playing picture with the Video menu's geometry ({@link VideoMenu#PANEL_W}, {@link VideoMenu#EDGE},
 * {@link VideoMenu#RADIUS}, {@link VideoMenu#PAD}, {@link VideoMenu#ROW_H}), no dim; the input name as title and the
 * CEC device name under it; icon rows (value and chevron), switch rows, the group separator, and the radio rows of
 * the 3D / Aspect ratio lists. Draws only: it holds no values and writes nothing ({@link ImageActivity} does).
 */
final class HdmiMenuUi {
    /** Icon kinds of this menu; the Video menu's own kinds (I_IMAGE, I_AUDIO, I_RATIO) are drawn by its Icon. */
    static final int I_LIGHT = 101, I_3D = 102, I_SYNC = 103, I_HDMI = 104, I_CEC = 105, I_HDR = 106,
            I_KEYSTONE = 107, I_FOCUS = 108;
    /** A row that cannot be chosen (mockup .row.dis). */
    static final float DIM = 0.38f;

    private HdmiMenuUi() { }

    static final class Panel {
        FrameLayout root;
        LinearLayout box;
        LinearLayout list;
        Ui.PanelScroll scroll;
        final List<VideoMenu.Radio> radios = new ArrayList<>();
    }

    /** The panel; no title block when {@code title} is null, no sub-line when {@code sub} is null. */
    static Panel panel(Activity a, CharSequence title, CharSequence sub) {
        Panel p = new Panel();
        p.root = Ui.root(a);
        p.box = new LinearLayout(a);
        p.box.setOrientation(LinearLayout.VERTICAL);
        MediaUi.glass(p.box, VideoMenu.RADIUS);
        p.box.setPadding(Ui.px(a, VideoMenu.PAD), Ui.px(a, title != null ? 18 : VideoMenu.PAD), Ui.px(a, VideoMenu.PAD),
                Ui.px(a, VideoMenu.PAD));
        Ui.noClip(p.box);
        if (title != null) {
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.VERTICAL);
            head.setPadding(Ui.px(a, 26), Ui.px(a, 6), Ui.px(a, 26), Ui.px(a, 14));
            TextView t = MediaUi.label(a, title, 34, 600, Ui.INK_ON);       // the Video menu's title
            head.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            if (sub != null) {
                TextView s = MediaUi.label(a, sub, 22, 500, Ui.INK_DIM);
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                sp.topMargin = Ui.px(a, 4);
                head.addView(s, sp);
            }
            p.box.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        p.scroll = new Ui.PanelScroll(a, Ui.px(a, VideoMenu.PAD));      // clips rows to the panel
        p.scroll.setFocusable(false);
        p.list = new LinearLayout(a);
        p.list.setOrientation(LinearLayout.VERTICAL);
        p.list.setPadding(0, Ui.px(a, 4), 0, Ui.px(a, 4));
        Ui.noClip(p.list);
        p.scroll.addView(p.list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        p.box.addView(p.scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = MediaUi.at(Ui.px(a, VideoMenu.PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP);
        int e = Ui.px(a, VideoMenu.EDGE);
        lp.setMargins(e, e, e, e);
        p.root.addView(p.box, lp);
        return p;
    }

    /**
     * An icon row: icon (32 px), label, value ({@code null} or empty = none), chevron. {@code enabled} false: dimmed
     * and not focusable. Tagged {@code Boolean.TRUE} when it has a chevron (Right opens it), else {@code false}.
     */
    static LinearLayout row(Panel p, int icon, CharSequence label, CharSequence value, boolean chevron, boolean enabled) {
        Context c = p.list.getContext();
        LinearLayout r = baseRow(c, enabled);
        addIcon(r, icon);
        r.addView(label(c, label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = MediaUi.label(c, value == null ? "" : value, 24, 400, 0);
        v.setTextColor(Ui.valueInk());
        v.setDuplicateParentStateEnabled(true);
        v.setMaxWidth(Ui.px(c, 300));
        r.addView(v, wrap());
        Ui.Chevron ch = new Ui.Chevron(c);
        ch.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 24));
        cp.leftMargin = Ui.px(c, 12);
        r.addView(ch, cp);
        if (!chevron) ch.setVisibility(View.INVISIBLE);
        r.setTag(chevron);
        add(p, r);
        return r;
    }

    /** A switch row: icon, label, the switch at the right (no chevron, tag {@code false}). The row is its parent. */
    static ImageUi.SwitchView switchRow(Panel p, int icon, CharSequence label, boolean on, boolean enabled) {
        Context c = p.list.getContext();
        LinearLayout r = baseRow(c, enabled);
        addIcon(r, icon);
        r.addView(label(c, label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageUi.SwitchView sw = new ImageUi.SwitchView(c, on);
        sw.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.px(c, 64), Ui.px(c, 38));
        sp.leftMargin = Ui.px(c, 12);
        r.addView(sw, sp);
        r.setTag(false);
        add(p, r);
        return sw;
    }

    /** The hair line between two groups of rows. */
    static void divider(Panel p) {
        Context c = p.list.getContext();
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.px(c, 1)));
        lp.setMargins(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        p.list.addView(line, lp);
    }

    /** A choice of the 3D / Aspect ratio list: the radio (white ring, dot while chosen) and the label. */
    static LinearLayout radioRow(Panel p, CharSequence label, boolean checked) {
        Context c = p.list.getContext();
        LinearLayout r = baseRow(c, true);
        VideoMenu.Radio rd = new VideoMenu.Radio(c);
        rd.set(checked);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
        rp.rightMargin = Ui.px(c, 20);
        r.addView(rd, rp);
        r.addView(label(c, label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.setTag(false);
        p.radios.add(rd);
        add(p, r);
        return r;
    }

    /** Moves the dot to radio {@code index} (-1: none). */
    static void check(Panel p, int index) {
        for (int i = 0; i < p.radios.size(); i++) p.radios.get(i).set(i == index);
    }

    // -----------------------------------------------------------------------------------------------------------

    private static LinearLayout baseRow(Context c, boolean enabled) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(enabled);
        r.setFocusableInTouchMode(enabled);
        r.setClickable(enabled);
        r.setBackground(MediaUi.focusBg(c, Ui.fx(c, VideoMenu.ROW_RADIUS)));
        // No focus scale here: scaling the full-width row (1.06 about its centre) moved the icon and label of the
        // focused row ~16 px left of the unfocused rows (device, 2026-12-18). The ring and fill show the focus; the
        // row's content stays put when the focus moves.
        r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        if (!enabled) r.setAlpha(DIM);
        return r;
    }

    private static void add(Panel p, LinearLayout r) {
        p.list.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(p.list.getContext(), VideoMenu.ROW_H)));
    }

    private static void addIcon(LinearLayout r, int kind) {
        Context c = r.getContext();
        View ic = kind > 100 ? new Icon(c, kind) : new VideoMenu.Icon(c, kind);
        ic.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32));
        ip.rightMargin = Ui.px(c, 20);
        r.addView(ic, ip);
    }

    private static TextView label(Context c, CharSequence s) {
        TextView l = MediaUi.label(c, s, 27, 500, Ui.INK_ON);
        l.setDuplicateParentStateEnabled(true);
        return l;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** This menu's row icons on the mockup's 24 x 24 grid, stroked white 1.8 (as {@link VideoMenu.Icon}). */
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
                case I_LIGHT:           // bulb: M9 18h6 M10 21h4 M12 3a6 6 0 0 0-3.5 10.9V16h7v-2.1A6 6 0 0 0 12 3z
                    r.set(6, 3, 18, 15);
                    path.addArc(r, 125.5f, 289f);
                    path.moveTo(8.5f, 13.9f);
                    path.lineTo(8.5f, 16);
                    path.lineTo(15.5f, 16);
                    path.lineTo(15.5f, 13.9f);
                    path.moveTo(9, 18);
                    path.lineTo(15, 18);
                    path.moveTo(10, 21);
                    path.lineTo(14, 21);
                    cv.drawPath(path, p);
                    break;
                case I_3D:              // cube: M3 8l9-4 9 4-9 4z M3 8v8l9 4 9-4V8 M12 12v8
                    path.moveTo(3, 8);
                    path.lineTo(12, 4);
                    path.lineTo(21, 8);
                    path.lineTo(12, 12);
                    path.close();
                    path.moveTo(3, 8);
                    path.lineTo(3, 16);
                    path.lineTo(12, 20);
                    path.lineTo(21, 16);
                    path.lineTo(21, 8);
                    path.moveTo(12, 12);
                    path.lineTo(12, 20);
                    cv.drawPath(path, p);
                    break;
                case I_SYNC:            // M4 8h13l-3-3 M20 16H7l3 3
                    path.moveTo(4, 8);
                    path.lineTo(17, 8);
                    path.lineTo(14, 5);
                    path.moveTo(20, 16);
                    path.lineTo(7, 16);
                    path.lineTo(10, 19);
                    cv.drawPath(path, p);
                    break;
                case I_HDMI:            // M3 8h18v5l-3 3H6l-3-3z M7 11h10
                    path.moveTo(3, 8);
                    path.lineTo(21, 8);
                    path.lineTo(21, 13);
                    path.lineTo(18, 16);
                    path.lineTo(6, 16);
                    path.lineTo(3, 13);
                    path.close();
                    path.moveTo(7, 11);
                    path.lineTo(17, 11);
                    cv.drawPath(path, p);
                    break;
                case I_CEC:             // remote: rect 7,2.5 10x19 rx3; circle 12,8 r1.6; M10 13h4 M10 16h4
                    r.set(7, 2.5f, 17, 21.5f);
                    cv.drawRoundRect(r, 3, 3, p);
                    cv.drawCircle(12, 8, 1.6f, p);
                    cv.drawLine(10, 13, 14, 13, p);
                    cv.drawLine(10, 16, 14, 16, p);
                    break;
                case I_HDR:             // circle r8.5, its right half filled
                    cv.drawCircle(12, 12, 8.5f, p);
                    p.setStyle(Paint.Style.FILL);
                    r.set(3.5f, 3.5f, 20.5f, 20.5f);
                    cv.drawArc(r, -90, 180, true, p);
                    break;
                case I_KEYSTONE:        // M6 5h12l3 14H3z
                    path.moveTo(6, 5);
                    path.lineTo(18, 5);
                    path.lineTo(21, 19);
                    path.lineTo(3, 19);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case I_FOCUS:           // four corners (radius 1) and a circle r3
                    path.moveTo(4, 8);
                    path.lineTo(4, 5);
                    path.quadTo(4, 4, 5, 4);
                    path.lineTo(8, 4);
                    path.moveTo(16, 4);
                    path.lineTo(19, 4);
                    path.quadTo(20, 4, 20, 5);
                    path.lineTo(20, 8);
                    path.moveTo(20, 16);
                    path.lineTo(20, 19);
                    path.quadTo(20, 20, 19, 20);
                    path.lineTo(16, 20);
                    path.moveTo(8, 20);
                    path.lineTo(5, 20);
                    path.quadTo(4, 20, 4, 19);
                    path.lineTo(4, 16);
                    cv.drawPath(path, p);
                    cv.drawCircle(12, 12, 3, p);
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }
}
