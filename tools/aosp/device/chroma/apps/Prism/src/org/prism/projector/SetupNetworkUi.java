package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The widgets of the setup's Network pages (mockups 04-08), in 1080p design pixels. */
final class SetupNetworkUi {
    private SetupNetworkUi() {
    }

    /** A rounded glass panel (white 5 %, 1.5 px white 8 % edge, radius 28, padding 10), vertical. */
    static LinearLayout panel(Context c) {
        LinearLayout p = new LinearLayout(c);
        p.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.px(c, 10);
        p.setPadding(pad, pad, pad, pad);
        p.setBackground(Ui.shape(0x0DFFFFFF, Ui.fx(c, 28), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x14FFFFFF));
        Ui.noClip(p);
        return p;
    }

    /** Focus look of a row: clear at rest; white 22 % with the 3 px white ring while focused (no scale). */
    static Drawable rowBg(Context c, float radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, radius, Ui.px(c, 3), HomeUi.RING_FOCUS));
        s.addState(new int[] {}, Ui.shape(Color.TRANSPARENT, radius, 0, 0));
        return s;
    }

    /** The 1 px separator between rows (white 7 %, 26 in from the sides). */
    static View sep(Context c) {
        View v = new View(c);
        v.setBackgroundColor(0x12FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.px(c, 1)));
        lp.leftMargin = Ui.px(c, 26);
        lp.rightMargin = Ui.px(c, 26);
        v.setLayoutParams(lp);
        return v;
    }

    /** A row: 68 high, radius 20, 26 padding, 20 gap; [glyph] name ... value, then optional right-hand views. */
    static final class Row extends LinearLayout {
        final TextView name;
        final TextView value;
        final LinearLayout right;

        Row(Context c, View icon, CharSequence label) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);
            int pad = Ui.px(c, 26);
            setPadding(pad, 0, pad, 0);
            setBackground(rowBg(c, Ui.fx(c, 20)));
            Ui.noClip(this);
            if (icon != null) {
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 34), Ui.px(c, 34));
                ip.rightMargin = Ui.px(c, 20);
                addView(icon, ip);
            }
            name = HomeUi.label(c, label, 28, 500, Ui.INK_ON);
            addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            right = new LinearLayout(c);
            right.setOrientation(HORIZONTAL);
            right.setGravity(Gravity.CENTER_VERTICAL);
            addView(right, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            value = HomeUi.label(c, "", 24, 400, Ui.INK_DIM);
            right.addView(value);
            setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 68)));
        }

        /** Adds a view to the right of the value, 12 after it. */
        void add(View v, int w, int h) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(getContext(), w), Ui.px(getContext(), h));
            lp.leftMargin = Ui.px(getContext(), 12);
            right.addView(v, lp);
        }

        /** A 12 dot in front of the value (12 gap after it). */
        void dotFirst(View dot) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(getContext(), 12), Ui.px(getContext(), 12));
            lp.rightMargin = Ui.px(getContext(), 12);
            right.addView(dot, 0, lp);
        }

        void setValue(CharSequence s, int color) {
            value.setText(s);
            value.setTextColor(color);
        }

        /** The green "dot + text" value of a connected network. */
        void connected(CharSequence text) {
            setValue(text, Ui.GREEN);
        }
    }

    /** The padlock (24 grid: rect 5,11 14x10 r2.5, shackle 8,11 V8 a4 4 0 0 1 8 0 v3), stroke white. */
    static final class Lock extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Lock(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(Ui.INK_ON);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            p.setStrokeWidth(1.8f * s);
            cv.drawRoundRect(new RectF(5 * s, 11 * s, 19 * s, 21 * s), 2.5f * s, 2.5f * s, p);
            Path path = new Path();
            path.moveTo(8 * s, 11 * s);
            path.lineTo(8 * s, 8 * s);
            path.arcTo(new RectF(8 * s, 4 * s, 16 * s, 12 * s), 180, 180, false);
            path.lineTo(16 * s, 11 * s);
            cv.drawPath(path, p);
        }
    }

    /** The chevron (M9 5l7 7-7 7), 2.2 stroke, dim. */
    static final class Chevron extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Chevron(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(Ui.INK_DIM);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            p.setStrokeWidth(2.2f * s);
            Path path = new Path();
            path.moveTo(9 * s, 5 * s);
            path.lineTo(16 * s, 12 * s);
            path.lineTo(9 * s, 19 * s);
            cv.drawPath(path, p);
        }
    }

    /** The 64 x 36 switch: knob 28; on = green. */
    static final class Switch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean on;

        Switch(Context c) {
            super(c);
        }

        void set(boolean v) {
            on = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), u = w / 64f;
            p.setColor(on ? Ui.GREEN : 0x2EFFFFFF);
            cv.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, p);
            p.setColor(Ui.INK_ON);
            float kx = on ? 32 * u : 4 * u;
            cv.drawCircle(kx + 14 * u, h / 2, 14 * u, p);
        }
    }

    /** A pill-shaped dark text field backdrop and the like use {@link SetupUi}; this is the green status dot. */
    static View dot(Context c, int color, int size) {
        View d = new View(c);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(color);
        d.setBackground(g);
        d.setLayoutParams(new FrameLayout.LayoutParams(Ui.px(c, size), Ui.px(c, size)));
        return d;
    }
}
