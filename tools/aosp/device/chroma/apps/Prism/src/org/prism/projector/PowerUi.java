package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The power menu in Prism's dark glass look, drawn by us over the live picture: a floating glass card at the bottom
 * centre holding three focusable tiles (label, then the graphic: a round icon chip, or the timer dial in the middle)
 * and the Cancel Timing button under the dial. Sizes are real dp (the projector is 320 dpi). Focus look: the tile is
 * brighter glass with the white ring and scaled 1.06; a tile that lost the focus rests at alpha 0.85 (a tile that
 * never had focus stays at 1.0). No image file is copied: the icons are vector drawings.
 */
final class PowerUi {
    private PowerUi() {}

    static final int WHITE = Ui.INK_ON, DIM_TEXT = Ui.INK, ACCENT = Ui.ORANGE, TOAST_TEXT = Ui.INK_ON;
    static final float FOCUS_SCALE = 1.06f, LOST_ALPHA = 0.85f;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** The focus look of a tile: lit (activated) and scaled; its child 1 (chip or dial) is "selected" with focus. */
    static void tileFocus(View tile, boolean has) {
        tile.setActivated(has);
        Grow.set(tile, has ? FOCUS_SCALE : 1f);
        tile.setAlpha(has ? 1f : LOST_ALPHA);
        ((android.view.ViewGroup) tile).getChildAt(1).setSelected(has);
    }

    /** The Timed Shutdown tile stays lit while Cancel Timing has focus; the button is the white pill then. */
    static void cancelFocus(TextView cancel, View timerTile, boolean has) {
        cancel.setTextColor(has ? Ui.INK_DARK : Ui.INK_ON);
        timerTile.setActivated(has);
        Grow.set(timerTile, has ? FOCUS_SCALE : 1f);
        timerTile.setAlpha(has ? 1f : LOST_ALPHA);
    }

    /** The root: a RelativeLayout, match_parent, transparent (the picture stays visible). */
    static RelativeLayout root(Context c) {
        RelativeLayout r = new RelativeLayout(c);
        r.setBackgroundColor(Color.TRANSPARENT);
        if (c instanceof android.app.Activity) {
            android.view.Window w = ((android.app.Activity) c).getWindow();
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        }
        return r;
    }

    /**
     * The glass card behind the tiles and the button (added first, so it is drawn under them): from the left tile's
     * left to the right tile's right, from the middle tile's top to the button's bottom, 24 dp around.
     */
    static void card(RelativeLayout root, View left, View right, View top, View bottom) {
        Context c = root.getContext();
        if (bottom.getId() == View.NO_ID) bottom.setId(View.generateViewId());
        View card = new View(c);
        Ui.glass(card, 72);
        int m = -dp(c, 24);
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(0, 0);
        lp.addRule(RelativeLayout.ALIGN_LEFT, left.getId());
        lp.addRule(RelativeLayout.ALIGN_RIGHT, right.getId());
        lp.addRule(RelativeLayout.ALIGN_TOP, top.getId());
        lp.addRule(RelativeLayout.ALIGN_BOTTOM, bottom.getId());
        lp.setMargins(m, m, m, m);
        root.addView(card, 0, lp);
    }

    /** A tile: padding 14 dp, focusable and clickable, vertical, child 0 = label, child 1 = graphic. */
    static LinearLayout tile(Context c, CharSequence label, int widthDp, View graphic) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        int pad = dp(c, 14);
        t.setPadding(pad, pad, pad, pad);
        t.setFocusable(true);
        t.setClickable(true);
        float r = dp(c, 20);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_activated}, Ui.shape(Ui.FILL_ON, r, Ui.ringWidth(c), Ui.RING));
        bg.addState(new int[] {}, Ui.shape(Ui.FILL, r, 0, 0));
        t.setBackground(bg);
        TextView l = new TextView(c);
        l.setText(label);
        Ui.text(l, 30, 500);
        l.setTextColor(WHITE);
        l.setGravity(Gravity.CENTER);
        t.addView(l, new LinearLayout.LayoutParams(dp(c, widthDp), LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams gp = (LinearLayout.LayoutParams) graphic.getLayoutParams();
        gp.topMargin = dp(c, 17);
        t.addView(graphic, gp);
        return t;
    }

    /**
     * The round icon chip, 96 dp, with a 48 dp icon in it: red for Turn Off, white 12 % for the others; a little
     * brighter while selected (its tile has focus).
     */
    static FrameLayout ring(Context c, int icon) {
        FrameLayout f = new FrameLayout(c);
        int base = icon == R.drawable.power_ic_off ? Ui.RED : 0x1FFFFFFF;
        int lit = icon == R.drawable.power_ic_off ? 0xFFFF6E72 : 0x40FFFFFF;
        GradientDrawable on = new GradientDrawable();
        on.setShape(GradientDrawable.OVAL);
        on.setColor(lit);
        GradientDrawable off = new GradientDrawable();
        off.setShape(GradientDrawable.OVAL);
        off.setColor(base);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_selected}, on);
        s.addState(new int[] {}, off);
        f.setBackground(s);
        ImageView i = new ImageView(c);
        i.setImageResource(icon);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(c, 48), dp(c, 48), Gravity.CENTER);
        f.addView(i, ip);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 96), dp(c, 96));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        f.setLayoutParams(lp);
        return f;
    }

    /** Cancel Timing / Cancel (the caller sets the size): a pill, white 10 % at rest, the white pill while focused. */
    static TextView button(Context c, CharSequence text) {
        TextView b = new TextView(c);
        b.setText(text);
        Ui.text(b, 28, 600);
        b.setTextColor(Ui.INK_ON);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.buttonBg(c, dp(c, 23)));
        b.setFocusable(true);
        b.setClickable(true);
        return b;
    }

    /** The toast: a dark glass pill, 16 sp primary text, near the top. */
    static void toast(Context c, String text) {
        RelativeLayout box = new RelativeLayout(c);
        box.setBackground(Ui.shape(Ui.GLASS_SOLID, dp(c, 24), Math.max(1, dp(c, 1)), Ui.EDGE));
        TextView t = new TextView(c);
        t.setText(text);
        Ui.text(t, 30, 500);
        t.setTextColor(TOAST_TEXT);
        t.setGravity(Gravity.CENTER);
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 12));
        box.addView(t, lp);
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        Toast toast = new Toast(c);
        toast.setDuration(Toast.LENGTH_LONG);
        toast.setView(box);
        toast.setGravity(0x30, dm.widthPixels / 3, dm.heightPixels / 10);
        toast.show();
    }

    /** The Timed Shutdown graphic (VAVA ShutdownTimerView): up arrow, 130 dp dial, down arrow; arrows INVISIBLE or visible. */
    static final class Dial extends LinearLayout {
        final ImageView up, down, clock;
        final TextView text;
        final Ring ring;

        Dial(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            up = new ImageView(c);
            up.setImageResource(R.drawable.power_ic_arrow_up);
            addView(up, new LayoutParams(dp(c, 14), dp(c, 8)));
            RelativeLayout dial = new RelativeLayout(c);
            LayoutParams dp0 = new LayoutParams(dp(c, 130), dp(c, 130));
            dp0.topMargin = dp(c, 14);
            dp0.bottomMargin = dp(c, 14);
            dp0.leftMargin = dp(c, 3);
            dp0.rightMargin = dp(c, 3);
            addView(dial, dp0);
            down = new ImageView(c);
            down.setImageResource(R.drawable.power_ic_arrow_down);
            addView(down, new LayoutParams(dp(c, 14), dp(c, 8)));
            ring = new Ring(c);
            dial.addView(ring, new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT,
                    RelativeLayout.LayoutParams.MATCH_PARENT));
            LinearLayout centre = new LinearLayout(c);
            centre.setOrientation(VERTICAL);
            centre.setGravity(Gravity.CENTER);
            clock = new ImageView(c);
            clock.setImageResource(R.drawable.power_ic_timer);
            centre.addView(clock, new LayoutParams(dp(c, 39), dp(c, 39)));
            text = new TextView(c);
            Ui.text(text, 26, 500);
            text.setTextColor(WHITE);
            text.setGravity(Gravity.CENTER);
            LayoutParams tp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tp.topMargin = dp(c, 14);
            tp.leftMargin = dp(c, 14);
            tp.rightMargin = dp(c, 14);
            centre.addView(text, tp);
            RelativeLayout.LayoutParams cp = new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT,
                    RelativeLayout.LayoutParams.WRAP_CONTENT);
            cp.addRule(RelativeLayout.CENTER_IN_PARENT);
            dial.addView(centre, cp);
            hideArrow();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            setLayoutParams(lp);
        }

        void showArrow() {
            up.setVisibility(VISIBLE);
            down.setVisibility(VISIBLE);
        }

        void hideArrow() {
            up.setVisibility(INVISIBLE);
            down.setVisibility(INVISIBLE);
        }

        boolean arrowsShown() {
            return up.getVisibility() == VISIBLE && down.getVisibility() == VISIBLE;
        }

        /** Selected = the tile has focus: the dial circle gets thicker (VAVA passes it to TimerView). */
        @Override
        public void setSelected(boolean selected) {
            super.setSelected(selected);
            ring.setSelected(selected);
        }
    }

    /** The dial: a white 15 % track (brighter and thicker when selected) and, while a timer runs, an orange arc from 12 o'clock. */
    static final class Ring extends View {
        private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private float sweep;
        private boolean on;

        Ring(Context c) {
            super(c);
            circle.setStyle(Paint.Style.STROKE);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setColor(ACCENT);
        }

        void setSweep(float degrees) {
            sweep = degrees;
            invalidate();
        }

        @Override
        public void setSelected(boolean selected) {
            super.setSelected(selected);
            on = selected;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float s = w / 260f; // drawn on a 260 px dial
            circle.setStrokeWidth((on ? 10 : 8) * s);
            circle.setColor(on ? 0x59FFFFFF : 0x26FFFFFF);
            canvas.drawCircle(w / 2, h / 2, w / 2 - 10 * s, circle);
            if (sweep > 0) {
                arc.setStrokeWidth(10 * s);
                oval.set(10 * s, 10 * s, w - 10 * s, h - 10 * s);
                canvas.drawArc(oval, 270, sweep, false, arc);
            }
        }
    }
}
