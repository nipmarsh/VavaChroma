package org.prism.projector;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The frame of Prism's first setup (mockups build/prism-setup): #0A0A0D with two glows, the PRISM wordmark top left,
 * seven progress dots top right, and the page of the current step below. All lengths are 1080p design pixels.
 */
final class SetupUi {
    private SetupUi() {
    }

    static final int DOTS = 7;
    static final int SLIDE_MS = 220;

    /** Absolute placement in a FrameLayout, in design pixels (w/h of -1 = wrap). */
    static void place(Context c, FrameLayout parent, View v, int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                w < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : Ui.px(c, w),
                h < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : Ui.px(c, h), Gravity.TOP | Gravity.START);
        lp.leftMargin = Ui.px(c, x);
        lp.topMargin = Ui.px(c, y);
        parent.addView(v, lp);
    }

    /** The page title: left 96, top 176, 56 bold. */
    static TextView title(Context c, CharSequence s) {
        TextView t = HomeUi.label(c, s, 56, 700, Ui.INK_ON);
        t.setLetterSpacing(-0.5f / 56f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** The line below the title: top 256, 28 medium, dim. */
    static TextView sub(Context c, CharSequence s) {
        TextView t = HomeUi.label(c, s, 28, 500, Ui.INK_DIM);
        t.setIncludeFontPadding(false);
        return t;
    }

    private static Drawable fill(Context c, float r) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, r, 0, 0));
        s.addState(new int[] {}, Ui.shape(Ui.FILL, r, 0, 0));
        return s;
    }

    private static Drawable edge(Context c, float r) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(Color.TRANSPARENT, r, Ui.px(c, 3), HomeUi.RING_FOCUS));
        s.addState(new int[] {}, Ui.shape(Color.TRANSPARENT, r, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE));
        return s;
    }

    /** A pill button: 76 high, at least 200 wide, 48 padding, 28 semibold; glass, white ring and 1.06 scale when focused. */
    static FrameLayout pill(Context c, CharSequence text) {
        FrameLayout p = new FrameLayout(c);
        p.setFocusable(true);
        p.setClickable(true);
        p.setDefaultFocusHighlightEnabled(false);
        final float r = Ui.fx(c, 38);
        p.setBackground(fill(c, r));
        p.setForeground(edge(c, r));
        p.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        p.setClipToOutline(true);
        p.setStateListAnimator(Ui.focusScale(p, HomeUi.FOCUS_SCALE));
        TextView t = HomeUi.label(c, text, 28, 600, Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        p.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));
        p.setMinimumWidth(Ui.px(c, 200));
        p.setPadding(Ui.px(c, 48), 0, Ui.px(c, 48), 0);
        p.setTag(t);
        return p;
    }

    /** The row of pills at the bottom right (right 96, bottom 72, gap 24). */
    static LinearLayout pills(Context c, FrameLayout parent) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        Ui.noClip(row);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 76),
                Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = Ui.px(c, 96);
        lp.bottomMargin = Ui.px(c, 72);
        parent.addView(row, lp);
        return row;
    }

    static void addPill(Context c, LinearLayout row, View pill) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 76));
        if (row.getChildCount() > 0) lp.leftMargin = Ui.px(c, 24);
        row.addView(pill, lp);
    }

    /** The seven progress dots: 14 round, gap 16, the current one white with a glow. */
    static final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int on;

        Dots(Context c) {
            super(c);
        }

        void set(int index) {
            on = index;
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Ui.px(getContext(), DOTS * 14 + (DOTS - 1) * 16), Ui.px(getContext(), 14));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = Ui.fx(getContext(), 14), gap = Ui.fx(getContext(), 16);
            for (int i = 0; i < DOTS; i++) {
                float cx = i * (d + gap) + d / 2, cy = d / 2;
                if (i == on || on >= DOTS) {
                    if (on >= DOTS) {                    // Done: all white dots with the mockup's small soft glow
                        p.setColor(0x33F5F5F7);
                        cv.drawCircle(cx, cy, d / 2 + Ui.fx(getContext(), 2), p);
                    } else {
                        p.setColor(0x80F5F5F7);
                        cv.drawCircle(cx, cy, d / 2 + Ui.fx(getContext(), 3), p);
                    }
                    p.setColor(Ui.INK_ON);
                } else {
                    p.setColor(0x33FFFFFF);
                }
                cv.drawCircle(cx, cy, d / 2, p);
            }
        }
    }

    /** The screen: glow background, wordmark, dots, and the content area the steps slide in. */
    static final class Frame extends FrameLayout {
        private final FrameLayout content;
        private final Dots dots;
        private View current;

        Frame(Context c) {
            super(c);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            Ui.noClip(this);
            addView(new HomeUi.Glow(c), new LayoutParams(-1, -1));
            content = new FrameLayout(c);
            Ui.noClip(content);
            addView(content, new LayoutParams(-1, -1));
            place(c, this, new HomeUi.Wordmark(c), 96, 56, -1, 64);
            dots = new Dots(c);
            LayoutParams dp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            dp.rightMargin = Ui.px(c, 96);
            dp.topMargin = Ui.px(c, 56 + 25);
            addView(dots, dp);
        }

        /** Shows {@code page}; slides from the right (forward) or the left, no slide when {@code slide} is false. */
        void show(View page, int dot, boolean forward, boolean slide) {
            dots.set(dot);          // DOTS or more: all on (Done)
            final View old = current;
            current = page;
            content.addView(page, new LayoutParams(-1, -1));
            if (!slide || old == null) {
                if (old != null) content.removeView(old);
                return;
            }
            final float dx = Ui.fx(getContext(), 120) * (forward ? 1 : -1);
            page.setAlpha(0f);
            page.setTranslationX(dx);
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(SLIDE_MS);
            a.addUpdateListener(v -> {
                float f = (float) v.getAnimatedValue();
                page.setAlpha(f);
                page.setTranslationX(dx * (1 - f));
                old.setAlpha(1 - f);
                old.setTranslationX(-dx * f);
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator an) {
                    content.removeView(old);
                    page.setAlpha(1f);
                    page.setTranslationX(0f);
                }
            });
            a.start();
        }
    }
}
