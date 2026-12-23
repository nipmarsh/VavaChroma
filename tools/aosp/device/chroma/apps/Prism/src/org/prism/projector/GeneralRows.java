package org.prism.projector;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The other row kinds of VAVA's right_child_item that the General menu uses, built on {@link Ui#row} (the same row
 * shell, glass focus look, scale and label), drawn by our own code in Prism's dark glass look:
 * <ul>
 * <li>forward row with a value (28 px secondary ink, primary while focused, 12 px left of the chevron);</li>
 * <li>switch row (Prism's iOS-style switch 78 x 46 at the row's end; the chevron is hidden);</li>
 * <li>check row (the blue check 40 x 40 at the row's end, shown on the value in use), optionally with VAVA's second
 *     line under the label (tv_timezone: 24 px secondary ink at 80 %);</li>
 * <li>a row without arrow that cannot be chosen (dim ink, not focusable).</li>
 * </ul>
 * Children of {@link Ui#row}: 0 = label, 1 = spacer, 2 = forward chevron.
 */
final class GeneralRows {
    private GeneralRows() {}

    /** A built row and the parts the screen updates. */
    static final class Row {
        LinearLayout view;
        TextView label;
        TextView display;       // forward rows with a value
        Switch toggle;          // switch rows
        TextView second;        // check rows with a second line
        View check;             // check rows
    }

    private static Row base(Context c, CharSequence label, boolean enabled) {
        Row r = new Row();
        r.view = Ui.row(c, label, enabled);
        r.label = (TextView) r.view.getChildAt(0);
        return r;
    }

    /** VAVA forward row (submenu ›); {@code display} (may be null) is the value shown left of the arrow. */
    static Row forward(Context c, CharSequence label, CharSequence display) {
        Row r = base(c, label, true);
        TextView d = new TextView(c);
        Ui.text(d, 28);
        d.setTextColor(Ui.valueInk());                  // secondary, primary while the row is focused
        d.setDuplicateParentStateEnabled(true);
        d.setSingleLine(true);
        d.setGravity(Gravity.CENTER_VERTICAL);
        d.setText(display == null ? "" : display);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMarginStart(Ui.px(c, 12));
        r.view.addView(d, 2, lp);
        r.display = d;
        return r;
    }

    /** VAVA switch row: label and the switch; no arrow. */
    static Row toggle(Context c, CharSequence label, boolean on) {
        Row r = base(c, label, true);
        r.view.removeViewAt(2);
        r.toggle = new Switch(c, on);
        r.toggle.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(c, 78), Ui.px(c, 46));
        lp.setMarginStart(Ui.px(c, 12));
        r.view.addView(r.toggle, lp);
        return r;
    }

    /** VAVA check row: label (and the second line under it when {@code second} is not null), the check mark. */
    static Row check(Context c, CharSequence label, CharSequence second) {
        Row r = base(c, label, true);
        r.view.removeViewAt(2);
        if (second != null) {
            r.view.removeViewAt(0);
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_VERTICAL);
            col.setDuplicateParentStateEnabled(true);
            col.addView(r.label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView s = new TextView(c);
            Ui.text(s, 24);
            s.setTextColor(Ui.INK);
            s.setAlpha(0.8f);
            s.setText(second);
            r.second = s;
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.px(c, 4);
            col.addView(s, sp);
            r.view.addView(col, 0, new LinearLayout.LayoutParams(Ui.px(c, 400), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        r.check = new Check(c);
        r.check.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(c, 40), Ui.px(c, 40));
        lp.setMarginStart(Ui.px(c, 12));
        r.view.addView(r.check, lp);
        return r;
    }

    /** A row VAVA shows without arrow, value or switch, here one that cannot be chosen (#6D6D6D, not focusable). */
    static Row disabled(Context c, CharSequence label) {
        Row r = base(c, label, false);
        r.view.getChildAt(2).setVisibility(View.INVISIBLE);     // VAVA: iv_forward INVISIBLE (keeps its place)
        return r;
    }

    /**
     * The switch ({@link Ui#drawSwitch}: green pill open, white 16 % closed, white knob). A toggle animates it over
     * 200 ms, then calls back (VAVA writes in onOpened / onClosed at the animation end).
     */
    static final class Switch extends View {
        private static final long MS = 200;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private boolean on;
        private float pos = -1;         // 0 = off, 1 = on (animated)
        private ValueAnimator anim;

        Switch(Context c, boolean on) {
            super(c);
            this.on = on;
            pos = on ? 1 : 0;
        }

        boolean isOn() {
            return on;
        }

        boolean animating() {
            return anim != null && anim.isRunning();
        }

        /** Sets the state without animation (a refresh). */
        void set(boolean value) {
            if (anim != null) anim.cancel();
            on = value;
            pos = on ? 1 : 0;
            invalidate();
        }

        /** VAVA setCheckState: flips the state with the 200 ms animation, then {@code done} (on the main thread). */
        void toggle(Runnable done) {
            if (animating()) return;
            on = !on;
            final float from = pos, to = on ? 1 : 0;
            anim = ValueAnimator.ofFloat(from, to).setDuration(MS);
            anim.addUpdateListener(a -> {
                pos = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(Animator a) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator a) {
                    pos = to;
                    invalidate();
                    if (!cancelled && done != null) done.run();
                }
            });
            anim.start();
        }

        private boolean focused() {
            for (int s : getDrawableState()) if (s == android.R.attr.state_focused) return true;
            return false;
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Ui.drawSwitch(cv, paint, track, getWidth(), getHeight(), pos);
        }
    }

    /** The check mark ({@link Ui#drawCheck}: blue disc, white tick). */
    private static final class Check extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        Check(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas cv) {
            Ui.drawCheck(cv, paint, tick, getWidth(), getHeight());
        }
    }
}
