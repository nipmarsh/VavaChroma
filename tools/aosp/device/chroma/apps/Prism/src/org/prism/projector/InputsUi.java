package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.InputIds;

/**
 * The input bar in Prism's dark glass look, drawn by our own code over the live picture. Sizes are 1080p pixels
 * scaled like {@link Ui}: a floating glass card at the bottom centre (48 from the edge, rounded 48, 30 padding)
 * holding the tiles left to right with 21 between; a tile is 252 x 180, rounded 33, white 6 % at rest: the icon at
 * its top left (42), the name at its bottom left (26, medium) with a green dot before it while the input is
 * connected. The focused tile is brighter glass with the white ring, scaled 1.05, its icon filled. The icons are
 * Canvas drawings (outline while normal, filled while focused); no VAVA image is used. No text other than the tile
 * names.
 */
final class InputsUi {
    private InputsUi() {}

    /** Tile text and the icon strokes. */
    private static final int INK = Ui.INK_ON;
    /** HDMI icon's inner bar. */
    private static final int BAR_INK = 0xD9F5F5F7;
    /** The connected dot. */
    private static final int DOT = Ui.GREEN;

    /** One tile: {@code view} is the focusable cell, {@code box} the 252 x 180 box that gets the focus look. */
    static final class Tile {
        final int number;
        final FrameLayout view;
        final FrameLayout box;
        private final View dot;
        private final TextView label;

        private Tile(Context c, int number) {
            this.number = number;
            view = new FrameLayout(c);
            view.setFocusable(true);
            view.setDefaultFocusHighlightEnabled(false);      // VAVA draws no theme highlight over the tile
            Ui.noClip(view);
            box = new FrameLayout(c);
            Ui.noClip(box);
            box.setBackground(boxBg(c));
            view.addView(box, new FrameLayout.LayoutParams(Ui.px(c, 252), Ui.px(c, 180), Gravity.CENTER));
            FrameLayout.LayoutParams icp = new FrameLayout.LayoutParams(Ui.px(c, 64), Ui.px(c, 64), Gravity.TOP | Gravity.START);
            icp.leftMargin = Ui.px(c, 18);
            icp.topMargin = Ui.px(c, 16);
            box.addView(new Icon(c, number), icp);
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            dot = new View(c);
            dot.setBackground(dotShape());
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 14));
            dp.setMarginEnd(Ui.px(c, 12));
            row.addView(dot, dp);
            label = new TextView(c);
            label.setTextColor(INK);
            Ui.text(label, 26, 500);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 42),
                    Gravity.BOTTOM | Gravity.START);
            rp.leftMargin = Ui.px(c, 27);
            rp.rightMargin = Ui.px(c, 18);
            rp.bottomMargin = Ui.px(c, 22);
            box.addView(row, rp);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(Ui.px(c, 264), Ui.px(c, 192));
            vp.setMarginStart(Ui.px(c, 4));
            vp.setMarginEnd(Ui.px(c, 4));
            view.setLayoutParams(vp);
            view.setOnFocusChangeListener((v, focused) -> {
                box.setSelected(focused);
                Grow.set(box, focused ? Ui.TILE_SCALE : 1f);
            });
        }

        /** The name and the dot (shown only while the input is connected; hidden, the text is centred alone). */
        void bind(String name, boolean connected) {
            label.setText(name);
            dot.setVisibility(connected ? View.VISIBLE : View.GONE);
        }
    }

    /** The bar: {@code root} is the window's content, one tile per number. */
    static final class Bar {
        FrameLayout root;
        Tile[] tiles;
    }

    static Bar bar(Activity a, int[] numbers) {
        Bar b = new Bar();
        b.root = Ui.root(a);
        FrameLayout bar = new FrameLayout(a);
        Ui.glass(bar, 48);
        int pad = Ui.px(a, 26);
        bar.setPadding(pad, pad, pad, pad);
        Ui.noClip(bar);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(list);
        b.tiles = new Tile[numbers.length];
        for (int i = 0; i < numbers.length; i++) {
            b.tiles[i] = new Tile(a, numbers[i]);
            list.addView(b.tiles[i].view);
        }
        bar.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int g = Ui.px(a, Ui.EDGE_GAP);
        bp.setMargins(g, g, g, g);
        b.root.addView(bar, bp);
        return b;
    }

    /** The tile's box: brighter glass with the white ring while selected (= focused), else white 6 %. */
    private static Drawable boxBg(Context c) {
        float r = Ui.fx(c, 33);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_selected}, Ui.shape(0x33FFFFFF, r, Ui.ringWidth(c), Ui.RING));
        s.addState(new int[] {}, Ui.shape(0x0FFFFFFF, r, 0, 0));
        return s;
    }

    private static Drawable dotShape() {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(DOT);
        return d;
    }

    /** The three icons on a 120 x 120 grid, centred on (60, 60): HDMI plug, AV rings, USB plug. */
    private static final class Icon extends View {
        private final int number;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Path cut = new Path();

        Icon(Context c, int number) {
            super(c);
            this.number = number;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = getWidth() / 120f;
            boolean on = isSelected();
            paint.setPathEffect(null);
            paint.setColor(INK);
            paint.setStyle(on ? Paint.Style.FILL : Paint.Style.STROKE);
            paint.setStrokeWidth(5 * s);
            if (number == InputIds.AV) drawAv(cv, s, on);
            else if (number == InputIds.USB) drawUsb(cv, s, on);
            else drawHdmi(cv, s, on);
        }

        /** 112 x 36: a 112 x 26 body whose bottom steps in 9 on each side and goes down 10 more; one bar inside. */
        private void drawHdmi(Canvas cv, float s, boolean on) {
            float d = on ? 0 : 1;           // the 2 px stroke is centred on the path: inset 1 px so the outline is 112 x 36
            path.reset();
            path.moveTo((4 + d) * s, (42 + d) * s);
            path.lineTo((116 - d) * s, (42 + d) * s);
            path.lineTo((116 - d) * s, 68 * s);
            path.lineTo((107 - d) * s, 68 * s);
            path.lineTo((107 - d) * s, (78 - d) * s);
            path.lineTo((13 + d) * s, (78 - d) * s);
            path.lineTo((13 + d) * s, 68 * s);
            path.lineTo((4 + d) * s, 68 * s);
            path.close();
            paint.setPathEffect(new CornerPathEffect(5 * s));
            if (on) {
                cut.reset();
                cut.addRect(14 * s, 53 * s, 106 * s, 57 * s, Path.Direction.CW);        // 92 x 4, cut out of the fill
                path.op(cut, Path.Op.DIFFERENCE);
                cv.drawPath(path, paint);
            } else {
                cv.drawPath(path, paint);
                paint.setPathEffect(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(BAR_INK);
                cv.drawRect(12 * s, 54 * s, 108 * s, 56 * s, paint);                     // 96 x 2, 13 below the top
            }
        }

        /** Two concentric circles: outer 64 across, inner about 22; focused, a disc with the inner circle cut out. */
        private void drawAv(Canvas cv, float s, boolean on) {
            if (on) {
                path.reset();
                path.setFillType(Path.FillType.EVEN_ODD);
                path.addCircle(60 * s, 60 * s, 32 * s, Path.Direction.CW);
                path.addCircle(60 * s, 60 * s, 11 * s, Path.Direction.CW);
                cv.drawPath(path, paint);
                path.setFillType(Path.FillType.WINDING);
            } else {
                cv.drawCircle(60 * s, 60 * s, 31 * s, paint);
                cv.drawCircle(60 * s, 60 * s, 10 * s, paint);
            }
        }

        /** A plug turned 45 degrees (pointing up-right): connector with two slots, a 36 body, two legs; 74 high. */
        private void drawUsb(Canvas cv, float s, boolean on) {
            cv.save();
            cv.rotate(45, 60 * s, 60 * s);
            RectF body = new RectF(42 * s, 43 * s, 78 * s, 79 * s);
            RectF conn = new RectF(50 * s, 23 * s, 70 * s, 43 * s);
            if (on) {
                path.reset();
                path.addRoundRect(body, 6 * s, 6 * s, Path.Direction.CW);
                path.addRect(conn, Path.Direction.CW);
                cut.reset();
                cut.addRect(54 * s, 28 * s, 57 * s, 38 * s, Path.Direction.CW);
                cut.addRect(63 * s, 28 * s, 66 * s, 38 * s, Path.Direction.CW);
                path.op(cut, Path.Op.DIFFERENCE);
                cv.drawPath(path, paint);
            } else {
                cv.drawRoundRect(body, 6 * s, 6 * s, paint);
                cv.drawRect(conn, paint);
                paint.setStyle(Paint.Style.STROKE);
                cv.drawLine(55.5f * s, 29 * s, 55.5f * s, 37 * s, paint);
                cv.drawLine(64.5f * s, 29 * s, 64.5f * s, 37 * s, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            cv.drawLine(52 * s, 79 * s, 52 * s, 97 * s, paint);
            cv.drawLine(68 * s, 79 * s, 68 * s, 97 * s, paint);
            cv.restore();
        }
    }
}
