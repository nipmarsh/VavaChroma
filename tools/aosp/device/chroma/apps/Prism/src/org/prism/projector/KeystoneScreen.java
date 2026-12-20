package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * The keystone screen, with VAVA's geometry (GFSettings fragment_correction + TCLineView, measured on the device,
 * 1920x1080; sizes in those pixels, scaled by {@link Ui#px}). Unlike Prism's other screens it is not dark glass: the
 * whole screen is opaque white (user request 2026-12-17), so the projected picture's edges show on the wall and one
 * sees where the image goes past the screen; VAVA's was light too (light grey, vava-ui/6-keystone-screen.png). The
 * window is white as well (theme {@code Keystone}), so no dark band or flash shows. Our own drawings, dark on white:
 * <ul>
 * <li>opaque white full screen (the corners need the whole picture);</li>
 * <li>the frame (TCLineView, 1104x648 at 408,134): 2 px lines, near-black 70 %; the half edges next to the point in
 *     direction mode dashed blue (15 on, 15 off), as TCLineView.onDraw;</li>
 * <li>8 points (26x26, centred on the frame's corners and middles): dark grey ovals, blue when focused; the point in
 *     direction mode is drawn as the 130x130 direction mark (dark arrows, blue dot, the pressed arrow blue);</li>
 * <li>the centre mark 194x194 at 863,361 (faint dark ring, dark cross); the Reset button 410x110 at 755,880 (a pill:
 *     near-black 10 % with near-black text, the near-black pill with white text while focused; alpha 0.4 and not
 *     focusable while there is nothing to reset, as VAVA's onStateChange).</li>
 * </ul>
 * No other text, no hint.
 */
final class KeystoneScreen {
    /** White screen; dark ink on it: {@link Ui#INK_DARK} (#0A0A0D) at 70 % for the frame, #3A3A3C for the points. */
    static final int BG = 0xFFFFFFFF, LINE = 0xB30A0A0D, POINT = 0xFF3A3A3C, POINT_FOCUSED = Ui.BLUE;
    /** The Reset pill on white: near-black 10 % at rest, near-black while focused; its text near-black / white. */
    static final int BUTTON = 0x1A0A0A0D, BUTTON_FOCUSED = Ui.INK_DARK, BUTTON_INK = Ui.INK_DARK, BUTTON_INK_FOCUSED = 0xFFFFFFFF;
    static final int FRAME_X = 408, FRAME_Y = 134, FRAME_W = 1104, FRAME_H = 648;
    static final int POINT_SIZE = 26, DIR_SIZE = 130;

    /** Point centres in VAVA's pixels, KeystoneSession's order (left_1, center_1, right_1, left_2, right_2, left_3, center_2, right_3). */
    static final int[][] CENTRES = {
        {409, 135}, {960, 135}, {1511, 135},
        {409, 458}, {1511, 458},
        {409, 781}, {960, 781}, {1511, 781},
    };
    /** TCLineView's focusedPoint for each of our points (1..8 in VAVA's numbering, 0 = none). */
    private static final int[] LINE_POINT = {1, 2, 3, 4, 5, 6, 7, 8};

    final FrameLayout root;
    final Point[] points = new Point[8];
    final ImageView direction;
    final TextView reset;
    private final Lines lines;

    KeystoneScreen(Activity a) {
        root = new FrameLayout(a);
        root.setBackgroundColor(BG);
        root.setClipChildren(false);
        a.setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        lines = new Lines(a);
        root.addView(lines, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ImageView centre = new ImageView(a);
        centre.setImageResource(R.drawable.kc_center);
        centre.setScaleType(ImageView.ScaleType.FIT_XY);
        place(centre, 863, 361, 194, 194);
        for (int i = 0; i < points.length; i++) {
            points[i] = new Point(a);
            place(points[i], CENTRES[i][0] - POINT_SIZE / 2, CENTRES[i][1] - POINT_SIZE / 2, POINT_SIZE, POINT_SIZE);
        }
        direction = new ImageView(a);
        direction.setScaleType(ImageView.ScaleType.FIT_XY);
        direction.setFocusable(false);
        direction.setVisibility(View.INVISIBLE);
        place(direction, 0, 0, DIR_SIZE, DIR_SIZE);
        reset = new TextView(a);
        reset.setText(R.string.keystone_reset);
        reset.setTextColor(new android.content.res.ColorStateList(new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {BUTTON_INK_FOCUSED, BUTTON_INK}));
        Ui.text(reset, 32, 600);
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(buttonBg(a));
        reset.setFocusable(true);
        reset.setClickable(true);
        place(reset, 755, 880, 410, 110);
    }

    private void place(View v, int x, int y, int w, int h) {
        Context c = root.getContext();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, w), Ui.px(c, h), Gravity.TOP | Gravity.START);
        lp.leftMargin = Ui.px(c, x);
        lp.topMargin = Ui.px(c, y);
        root.addView(v, lp);
    }

    /** Ui.buttonBg's pill, dark for the white screen. */
    private static android.graphics.drawable.Drawable buttonBg(Context c) {
        float r = Ui.fx(c, 55);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(BUTTON_FOCUSED, r, 0, 0));
        s.addState(new int[] {}, Ui.shape(BUTTON, r, 0, 0));
        return s;
    }

    /**
     * Shows the state: {@code dirPoint} = the point in direction mode (0..7) or -1; {@code key} = the arrow key held
     * (KeystoneSession key code) or 0; {@code resetEnabled} as VAVA's onStateChange.
     */
    void show(int dirPoint, int key, boolean resetEnabled) {
        for (int i = 0; i < points.length; i++) points[i].setDirection(i == dirPoint);
        if (dirPoint >= 0) {
            Context c = root.getContext();
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) direction.getLayoutParams();
            lp.leftMargin = Ui.px(c, CENTRES[dirPoint][0] - DIR_SIZE / 2);
            lp.topMargin = Ui.px(c, CENTRES[dirPoint][1] - DIR_SIZE / 2);
            direction.setLayoutParams(lp);
            direction.setImageResource(directionImage(key));
            direction.setVisibility(View.VISIBLE);
            lines.setPoint(LINE_POINT[dirPoint]);
        } else {
            direction.setVisibility(View.INVISIBLE);
            lines.setPoint(0);
        }
        reset.setAlpha(resetEnabled ? 1f : 0.4f);
        reset.setFocusable(resetEnabled);
    }

    private static int directionImage(int key) {
        switch (key) {
            case org.prism.projector.core.KeystoneSession.KEYCODE_DPAD_UP: return R.drawable.kc_dir_up;
            case org.prism.projector.core.KeystoneSession.KEYCODE_DPAD_DOWN: return R.drawable.kc_dir_down;
            case org.prism.projector.core.KeystoneSession.KEYCODE_DPAD_LEFT: return R.drawable.kc_dir_left;
            case org.prism.projector.core.KeystoneSession.KEYCODE_DPAD_RIGHT: return R.drawable.kc_dir_right;
            default: return R.drawable.kc_dir_default;
        }
    }

    /** Index of a point view, -1 for another view. */
    int indexOf(View v) {
        for (int i = 0; i < points.length; i++) {
            if (points[i] == v) return i;
        }
        return -1;
    }

    /** One of the 8 points: focusable; a dark grey oval, blue when focused, nothing while it is in direction mode. */
    static final class Point extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean direction;

        Point(Context c) {
            super(c);
            setFocusable(true);
        }

        void setDirection(boolean d) {
            if (direction != d) {
                direction = d;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            if (direction) return;              // the direction mark is drawn over it
            paint.setColor(isFocused() ? POINT_FOCUSED : POINT);
            cv.drawOval(0, 0, getWidth(), getHeight(), paint);
        }

        @Override
        protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previous) {
            super.onFocusChanged(gainFocus, direction, previous);
            invalidate();
        }
    }

    /**
     * The frame, drawn as TCLineView.onDraw does (the same paths in the same order, so the dashes start at the same
     * places): point 0 = the rectangle, near-black 70 %; point 1..8 = a blue dashed path along the edges next to the
     * point, then the rest as one near-black 70 % path. Lines 2 px wide, centred on the frame's edges (1104x648 at 408,134).
     */
    static final class Lines extends View {
        private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dashed = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private int point;

        /** Per point 1..8: {dashed path, solid path}; each path a list of {0 = move, 1 = line, x, y} in units of W/2, H/2. */
        private static final int[][][][] PATHS = {
            null,
            {{{1, 1, 0}, {0, 0, 0}, {1, 0, 1}}, {{0, 1, 0}, {1, 2, 0}, {1, 2, 2}, {1, 0, 2}, {1, 0, 1}}},
            {{{1, 2, 0}}, {{0, 0, 0}, {1, 0, 2}, {1, 2, 2}, {1, 2, 0}}},
            {{{0, 1, 0}, {1, 2, 0}, {1, 2, 1}}, {{0, 0, 0}, {1, 0, 2}, {1, 2, 2}, {1, 2, 1}, {0, 0, 0}, {1, 1, 0}}},
            {{{1, 0, 2}}, {{1, 2, 0}, {1, 2, 2}, {1, 0, 2}}},
            {{{0, 2, 0}, {1, 2, 2}}, {{1, 2, 0}, {0, 2, 2}, {1, 0, 2}, {1, 0, 0}}},
            {{{0, 0, 1}, {1, 0, 2}, {1, 1, 2}}, {{0, 0, 1}, {1, 0, 0}, {1, 2, 0}, {1, 2, 2}, {1, 1, 2}}},
            {{{0, 0, 2}, {1, 2, 2}}, {{0, 0, 2}, {1, 0, 0}, {1, 2, 0}, {1, 2, 2}}},
            {{{0, 2, 1}, {1, 2, 2}, {1, 1, 2}}, {{0, 1, 2}, {1, 0, 2}, {1, 0, 0}, {1, 2, 0}, {1, 2, 1}}},
        };

        Lines(Context c) {
            super(c);
            float w = Math.max(1, Ui.px(c, 2));
            solid.setStyle(Paint.Style.STROKE);
            solid.setStrokeWidth(w);
            solid.setColor(LINE);
            dashed.setStyle(Paint.Style.STROKE);
            dashed.setStrokeWidth(w);
            dashed.setColor(Ui.BLUE);
            float d = Ui.px(c, 15);
            dashed.setPathEffect(new DashPathEffect(new float[] {d, d}, 0));
        }

        void setPoint(int p) {
            if (point != p) {
                point = p;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            Context c = getContext();
            float hw = Ui.px(c, FRAME_W / 2), hh = Ui.px(c, FRAME_H / 2);
            cv.save();
            cv.translate(Ui.px(c, FRAME_X), Ui.px(c, FRAME_Y));
            if (point < 1 || point > 8) {
                cv.drawRect(0, 0, 2 * hw, 2 * hh, solid);
            } else {
                for (int k = 0; k < 2; k++) {
                    path.reset();                      // a path starts at (0, 0), as TCLineView's after reset()
                    for (int[] op : PATHS[point][k]) {
                        if (op[0] == 0) path.moveTo(op[1] * hw, op[2] * hh); else path.lineTo(op[1] * hw, op[2] * hh);
                    }
                    cv.drawPath(path, k == 0 ? dashed : solid);
                }
            }
            cv.restore();
        }
    }
}
