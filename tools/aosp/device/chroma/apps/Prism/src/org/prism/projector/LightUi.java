package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * The light screens in Prism's dark glass look ({@link Ui}), our own drawings; sizes in 1080p pixels through
 * {@link Ui#px}.
 *
 * <ul>
 * <li>Panel: Ui's floating glass side panel (680 wide, 48 from the edges, rounded 42), title 40 px semibold.</li>
 * <li>Rows 96 high with a 6 px gap: label 30 px, value 28 px secondary ink, chevron; focused: brighter glass with
 *     the white ring, scaled 1.03, text and chevron primary.</li>
 * <li>Mode info box and description box: small glass cards left of the panel (24 gap), their top at the focused
 *     row's top; lines 26 px secondary ink.</li>
 * <li>Mode bar: Ui's floating glass bottom bar, tiles 564 wide; the mode in use is the white pill with its tick,
 *     the focused tile brighter glass with the ring, scaled 1.05.</li>
 * <li>Brightness bar: a floating glass bar at the bottom: title, the slider (white 12 % track, white fill and knob),
 *     the value.</li>
 * </ul>
 */
final class LightUi {
    private LightUi() {}

    static final int TITLE_INK = Ui.INK_ON, INK = Ui.INK, INK_ON = Ui.INK_ON, CHEVRON = Ui.INK_DIM;
    static final float FOCUS_SCALE_X = Ui.ROW_SCALE, FOCUS_SCALE_Y = Ui.ROW_SCALE;
    static final int PANEL_W = Ui.PANEL_W, TITLE_H = 120, ROW_H = Ui.ROW_H, LINE_H = Ui.ROW_GAP, BOX_GAP = 24;

    private static float fpx(Context c, float v) {
        android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
        return v * Math.max(m.widthPixels, m.heightPixels) / 1920f;
    }

    private static TextView label(Context c, int size, int color) {
        TextView t = new TextView(c);
        Ui.text(t, size);
        t.setTextColor(color);
        return t;
    }

    /** The transparent full-screen root (window not dimmed, nothing painted), as Ui's screens. */
    static FrameLayout root(Activity a) {
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        FrameLayout r = new FrameLayout(a);
        r.setClipChildren(false);
        a.setContentView(r, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return r;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Side panel
    // ---------------------------------------------------------------------------------------------------------

    static final class Panel {
        LinearLayout view;
        LinearLayout list;
    }

    static Panel panel(FrameLayout root, int title) {
        Context c = root.getContext();
        Panel p = new Panel();
        p.view = new LinearLayout(c);
        p.view.setOrientation(LinearLayout.VERTICAL);
        Ui.glass(p.view, Ui.PANEL_RADIUS);
        int pad = Ui.px(c, Ui.PANEL_PAD);
        p.view.setPadding(pad, Ui.px(c, 12), pad, pad);
        Ui.noClip(p.view);      // the focused row grows into the padding: not cut flat at its sides (UI walk S14)
        TextView t = Ui.title(c, c.getText(title));
        t.setPadding(Ui.px(c, 24), 0, Ui.px(c, 24), 0);
        p.view.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, TITLE_H)));
        p.list = new LinearLayout(c);
        p.list.setOrientation(LinearLayout.VERTICAL);
        p.list.setClipChildren(false);
        p.list.setClipToPadding(false);
        p.list.setPadding(0, Ui.px(c, 4), 0, 0);
        p.view.addView(p.list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = Ui.panelParams(c);
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.gravity = Gravity.END | Gravity.TOP;
        root.addView(p.view, lp);
        return p;
    }

    static final class Row {
        LinearLayout view;
        TextView label, value;
        Chevron chevron;
    }

    /** A row with its gap under it, added to the panel's list. Focus look: see the class comment. */
    static Row row(Panel p, CharSequence text) {
        Context c = p.list.getContext();
        Row r = new Row();
        r.view = new LinearLayout(c);
        r.view.setOrientation(LinearLayout.HORIZONTAL);
        r.view.setGravity(Gravity.CENTER_VERTICAL);
        r.view.setFocusable(true);
        r.view.setClickable(true);
        r.label = label(c, 30, INK);
        r.label.setText(text);
        r.label.setMaxLines(2);
        r.label.setMaxWidth(Ui.px(c, 360));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Ui.px(c, 28));
        r.view.addView(r.label, lp);
        r.view.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        r.value = label(c, 28, CHEVRON);
        r.value.setSingleLine(true);
        r.view.addView(r.value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r.chevron = new Chevron(c);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 18), Ui.px(c, 30));
        cp.setMarginStart(Ui.px(c, 12));
        cp.setMarginEnd(Ui.px(c, 28));
        r.view.addView(r.chevron, cp);
        GradientDrawable on = Ui.shape(Ui.FILL_ON, Ui.fx(c, Ui.ROW_RADIUS), Ui.ringWidth(c), Ui.RING);
        r.view.setOnFocusChangeListener((v, has) -> focusLook(r, has));
        r.view.setTag(on);
        focusLook(r, false);
        p.list.addView(r.view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, ROW_H)));
        View line = new View(c);        // the gap between rows
        p.list.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, LINE_H)));
        return r;
    }

    /** The focus look, set at once. Screens that chain their own focus listener call this first. */
    static void focusLook(Row r, boolean has) {
        Context c = r.view.getContext();
        r.view.setBackground(has ? (Drawable) r.view.getTag() : null);
        Grow.set(r.view, has ? FOCUS_SCALE_X : 1f, has ? FOCUS_SCALE_Y : 1f);
        r.view.setElevation(0f);
        r.label.setTextColor(has ? INK_ON : INK);
        r.value.setTextColor(has ? INK_ON : CHEVRON);
        r.chevron.setColor(has ? INK_ON : CHEVRON);
    }

    /** The y (in the root) of a focused row's scaled top: the boxes are placed there. */
    static int scaledTop(Row r, FrameLayout root) {
        int[] l = new int[2], o = new int[2];
        ((View) r.view.getParent()).getLocationInWindow(l);
        root.getLocationInWindow(o);
        int top = l[1] - o[1] + r.view.getTop();
        return Math.round(top - r.view.getHeight() * (FOCUS_SCALE_Y - 1f) / 2f);
    }

    /** The forward chevron ({@link Ui#drawChevron}) in the colour set by the focus look. */
    static final class Chevron extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private int color = CHEVRON;

        Chevron(Context c) {
            super(c);
        }

        void setColor(int color) {
            this.color = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Ui.drawChevron(cv, paint, path, getWidth(), getHeight(), color, fpx(getContext(), color == INK_ON ? 3.5f : 3f));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Boxes left of the panel
    // ---------------------------------------------------------------------------------------------------------

    private static FrameLayout.LayoutParams leftOfPanel(Context c, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, w), h, Gravity.TOP | Gravity.END);
        lp.rightMargin = Ui.px(c, Ui.EDGE_GAP + PANEL_W + BOX_GAP);
        return lp;
    }

    /** The mode info box: four lines. Hidden until placed. */
    static FrameLayout infoBox(FrameLayout root, CharSequence[] lines) {
        Context c = root.getContext();
        FrameLayout box = new FrameLayout(c);
        Ui.glass(box, 28);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < lines.length; i++) {
            TextView t = label(c, 26, INK);
            t.setText(lines[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Ui.px(c, 32));
            lp.setMarginEnd(Ui.px(c, 32));
            lp.topMargin = Ui.px(c, i == 0 ? 32 : 18);
            if (i == lines.length - 1) lp.bottomMargin = Ui.px(c, 32);
            col.addView(t, lp);
        }
        box.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setVisibility(View.INVISIBLE);
        root.addView(box, leftOfPanel(c, 480, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    static final class Description {
        FrameLayout view;
        TextView text;
    }

    /** The one-line description box. Hidden until placed. */
    static Description descriptionBox(FrameLayout root) {
        Context c = root.getContext();
        Description d = new Description();
        d.view = new FrameLayout(c);
        Ui.glass(d.view, 28);
        d.text = label(c, 26, INK);
        d.text.setGravity(Gravity.CENTER_VERTICAL);
        d.text.setPadding(Ui.px(c, 32), 0, Ui.px(c, 32), 0);
        d.view.addView(d.text, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        d.view.setVisibility(View.INVISIBLE);
        root.addView(d.view, leftOfPanel(c, 500, Ui.px(c, 108)));
        return d;
    }

    /** Shows {@code box} with its top at {@code y} (root pixels). */
    static void placeAt(View box, int y) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
        lp.topMargin = y;
        box.setLayoutParams(lp);
        box.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Mode bar: a floating glass bar at the bottom centre (48 from the edge, rounded 36, 14 padding); tiles 564 x 104
    // with 6 between, label 30 px centred; the mode in use is the white pill with a dark tick left of its label, the
    // focused tile brighter glass with the ring, scaled 1.05.
    // ---------------------------------------------------------------------------------------------------------

    static final float TILE_SCALE_Y = Ui.TILE_SCALE;

    static final class ModeBar {
        FrameLayout view;
        LinearLayout tiles;
    }

    static final class Tile {
        android.widget.RelativeLayout view;
        TextView label;
        Check check;
    }

    static ModeBar modeBar(FrameLayout root) {
        Context c = root.getContext();
        ModeBar b = new ModeBar();
        b.view = new FrameLayout(c);
        b.view.setClipChildren(false);
        b.tiles = new LinearLayout(c);
        b.tiles.setOrientation(LinearLayout.HORIZONTAL);
        Ui.glass(b.tiles, 36);
        int pad = Ui.px(c, 14);
        b.tiles.setPadding(pad, pad, pad, pad);
        b.tiles.setClipChildren(false);
        b.tiles.setClipToPadding(false);
        b.view.addView(b.tiles, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 132),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        b.view.setVisibility(View.GONE);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 132), Gravity.BOTTOM);
        bp.bottomMargin = Ui.px(c, Ui.EDGE_GAP);
        root.addView(b.view, bp);
        return b;
    }

    static Tile tile(ModeBar b, CharSequence text) {
        Context c = b.tiles.getContext();
        Tile t = new Tile();
        t.view = new android.widget.RelativeLayout(c);
        t.view.setFocusable(true);
        t.view.setClickable(true);
        t.view.setBackground(Ui.focusBg(c, Ui.fx(c, 24), Ui.FILL, true));
        t.label = label(c, 30, INK);
        t.label.setTextColor(new android.content.res.ColorStateList(new int[][] {{android.R.attr.state_activated},
            {android.R.attr.state_focused}, {}}, new int[] {Ui.INK_DARK, INK_ON, INK}));
        t.label.setDuplicateParentStateEnabled(true);
        t.label.setText(text);
        t.label.setId(View.generateViewId());
        android.widget.RelativeLayout.LayoutParams lp = new android.widget.RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(android.widget.RelativeLayout.CENTER_IN_PARENT);
        t.view.addView(t.label, lp);
        t.check = new Check(c);
        android.widget.RelativeLayout.LayoutParams cp = new android.widget.RelativeLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
        cp.addRule(android.widget.RelativeLayout.START_OF, t.label.getId());
        cp.addRule(android.widget.RelativeLayout.CENTER_VERTICAL);
        cp.setMarginEnd(Ui.px(c, 12));
        t.view.addView(t.check, cp);
        t.check.setVisibility(View.INVISIBLE);
        t.view.setOnFocusChangeListener((v, has) -> {
            Grow.set(v, has ? TILE_SCALE_Y : 1f);
            v.setElevation(0f);
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Ui.px(c, 564), ViewGroup.LayoutParams.MATCH_PARENT);
        tp.setMarginStart(Ui.px(c, 3));
        tp.setMarginEnd(Ui.px(c, 3));
        b.tiles.addView(t.view, tp);
        return t;
    }

    /** The mark of the mode in use: a dark tick on the tile's white pill; showing it marks the tile (activated). */
    static final class Check extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        Check(Context c) {
            super(c);
        }

        @Override
        public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            if (getParent() instanceof View) ((View) getParent()).setActivated(visibility == View.VISIBLE);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (getParent() instanceof View) ((View) getParent()).setActivated(getVisibility() == View.VISIBLE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            Ui.drawTick(cv, paint, tick, (getWidth() - s) / 2, (getHeight() - s) / 2, s, Ui.INK_DARK, s * 0.13f);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Brightness bar (bottom_base, getType 2)
    // ---------------------------------------------------------------------------------------------------------

    static final class SliderBar {
        FrameLayout view;
        SeekBar seek;
        TextView title, value;
    }

    static SliderBar sliderBar(FrameLayout root, int title) {
        Context c = root.getContext();
        SliderBar b = new SliderBar();
        b.view = new FrameLayout(c);
        LinearLayout in = new LinearLayout(c);
        in.setOrientation(LinearLayout.HORIZONTAL);
        in.setGravity(Gravity.CENTER);
        Ui.glass(in, 36);
        b.title = label(c, 30, INK_ON);
        Ui.text(b.title, 30, 500);
        b.title.setText(title);
        in.addView(b.title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        b.seek = new SeekBar(c);
        b.seek.setBackground(null);                 // no theme focus ripple
        b.seek.setSplitTrack(false);
        b.seek.setPadding(Ui.px(c, 40), 0, Ui.px(c, 40), 0);
        b.seek.setMinHeight(Ui.px(c, 10));
        b.seek.setMaxHeight(Ui.px(c, 10));
        b.seek.setProgressDrawable(track(c));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(0xFFFFFFFF);
        thumb.setSize(Ui.px(c, 44), Ui.px(c, 44));
        b.seek.setThumb(thumb);
        b.seek.setThumbOffset(Ui.px(c, 22));
        b.seek.setMin(0);
        b.seek.setMax(9);
        b.seek.setKeyProgressIncrement(1);
        in.addView(b.seek, new LinearLayout.LayoutParams(Ui.px(c, 1250), ViewGroup.LayoutParams.WRAP_CONTENT));
        b.value = label(c, 30, Ui.INK_DIM);
        Ui.text(b.value, 30, 500);
        in.addView(b.value, new LinearLayout.LayoutParams(Ui.px(c, 74), ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 150), Gravity.BOTTOM);
        ip.leftMargin = ip.rightMargin = ip.bottomMargin = Ui.px(c, Ui.EDGE_GAP);
        b.view.addView(in, ip);
        b.view.setVisibility(View.GONE);
        root.addView(b.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 150 + Ui.EDGE_GAP), Gravity.BOTTOM));
        return b;
    }

    private static Drawable track(Context c) {
        float r = fpx(c, 5);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.TRACK);
        bg.setCornerRadius(r);
        GradientDrawable fg = new GradientDrawable();
        fg.setColor(Ui.INK_ON);
        fg.setCornerRadius(r);
        LayerDrawable l = new LayerDrawable(new Drawable[] {bg, new ClipDrawable(fg, Gravity.START, ClipDrawable.HORIZONTAL)});
        l.setId(0, android.R.id.background);
        l.setId(1, android.R.id.progress);
        return l;
    }
}
