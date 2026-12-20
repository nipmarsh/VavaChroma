package org.prism.projector;

import android.animation.AnimatorSet;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The pieces VAVA's Personalization screens have that the shared {@link Ui} rows do not: a row with a value, a
 * switch or a check mark (VAVA's right_child_item), with the click ripple of RightChildView, the switch (VAVA's
 * SwitchView timing, drawn as Prism's iOS-style switch), the toast, the menu-key picture and the default screensaver
 * picture. All drawn here by our own code (no VAVA image file), in Prism's dark glass look ({@link Ui}). Sizes are
 * 1080p pixels through {@link Ui#px}.
 */
final class PersonalizationUi {
    private PersonalizationUi() {}

    /** The click ripple (white, soft edge). */
    private static final int RIPPLE = 0x40FFFFFF;

    // -----------------------------------------------------------------------------------------------------------
    // Shared helpers (the private ones of Ui, written again)
    // -----------------------------------------------------------------------------------------------------------

    private static ColorStateList rowInk() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {Ui.INK_ON, Ui.INK});
    }


    static void noClip(ViewGroup g) {
        g.setClipChildren(false);
        g.setClipToPadding(false);
    }

    // -----------------------------------------------------------------------------------------------------------
    // The menu row (right_child_item)
    // -----------------------------------------------------------------------------------------------------------

    /**
     * One row of the right-hand menu, as {@link Ui#row}: label 28 from the left, then (as RightAdapter shows them) a
     * value text, a switch, a check mark, all ending 28 from the right, and the forward chevron 18 x 30 at 28 from the
     * right. A chevron-less row keeps its place (INVISIBLE, as VAVA does) so values stay aligned. The row draws the
     * click ripple of RightChildView and hands the click on only after it ends.
     */
    static final class Row extends FrameLayout {
        final TextView label;
        final TextView value;
        final Chevron chevron;
        final SwitchView sw;
        final Check sign;
        private final boolean forward;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int radius;
        private Runnable done;

        private final Runnable step = new Runnable() {
            @Override
            public void run() {
                int w = getWidth(), h = getHeight();
                int max = (w > h ? w : h) / 2;
                int inc = (int) (((w < h ? w : h) / 4) / 1.5);
                if (radius < max) {
                    invalidate();
                    radius += inc;
                    handler.postDelayed(this, 1);
                } else {
                    radius = 0;
                    invalidate();
                    handler.removeCallbacks(this);
                    Runnable d = done;
                    done = null;
                    if (d != null) d.run();
                }
            }
        };

        /**
         * @param withValue the value text is shown (its text empty until {@link #setValue})
         * @param withSwitch VAVA's switch at the right end
         * @param withSign the check mark at the right end
         * @param withChevron the forward chevron (VAVA's isShowForward)
         */
        Row(Context c, CharSequence text, boolean withValue, boolean withSwitch, boolean withSign, boolean withChevron) {
            super(c);
            forward = withChevron;
            setFocusable(true);
            setClickable(true);
            setWillNotDraw(false);
            noClip(this);
            setBackground(Ui.focusBg(c, Ui.fx(c, Ui.ROW_RADIUS), 0));
            setStateListAnimator(Ui.focusScale(this, Ui.ROW_SCALE));     // grows like the other menus' rows (UI walk N5)
            ripple.setStyle(Paint.Style.FILL);
            ripple.setColor(RIPPLE);
            ripple.setMaskFilter(new BlurMaskFilter(Ui.px(c, 50), BlurMaskFilter.Blur.NORMAL));

            label = new TextView(c);
            label.setText(text);
            Ui.text(label, 30);
            label.setTextColor(rowInk());
            label.setDuplicateParentStateEnabled(true);
            label.setMaxLines(2);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, 340), ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.START | Gravity.CENTER_VERTICAL);
            lp.setMarginStart(Ui.px(c, 28));
            addView(label, lp);

            value = new TextView(c);
            Ui.text(value, 28);
            value.setTextColor(Ui.valueInk());
            value.setDuplicateParentStateEnabled(true);
            value.setVisibility(withValue ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
            // left of the chevron slot (tv_num_main_menu_item), or of the check mark (it covered "12 MB", 2026-12-18)
            vp.setMarginEnd(Ui.px(c, withSign ? 28 + 40 + 16 : 28 + 18 + 12));
            addView(value, vp);

            chevron = new Chevron(c);
            chevron.setDuplicateParentStateEnabled(true);
            chevron.setVisibility(withChevron ? View.VISIBLE : View.INVISIBLE);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.px(c, 18), Ui.px(c, 30),
                    Gravity.END | Gravity.CENTER_VERTICAL);
            cp.setMarginEnd(Ui.px(c, 28));
            addView(chevron, cp);

            if (withSwitch) {
                sw = new SwitchView(c);
                FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(Ui.px(c, 78), Ui.px(c, 46),
                        Gravity.END | Gravity.CENTER_VERTICAL);
                sp.setMarginEnd(Ui.px(c, 28));
                addView(sw, sp);
            } else {
                sw = null;
            }
            if (withSign) {
                sign = new Check(c);
                sign.setVisibility(View.INVISIBLE);
                FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(Ui.px(c, 40), Ui.px(c, 40),
                        Gravity.END | Gravity.CENTER_VERTICAL);
                gp.setMarginEnd(Ui.px(c, 28));
                addView(sign, gp);
            } else {
                sign = null;
            }

            android.widget.LinearLayout.LayoutParams rp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, Ui.ROW_H));      // as Ui.row
            rp.bottomMargin = Ui.px(c, Ui.ROW_GAP);
            setLayoutParams(rp);
        }

        /** True when this row shows VAVA's forward chevron (a Right key press opens it). */
        boolean hasForward() {
            return forward;
        }

        void setValue(CharSequence t) {
            value.setText(t);
        }

        void setChecked(boolean on) {
            if (sign != null) sign.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }


        /** RightChildView.startAnim: the ripple grows from the middle, then {@code after} runs. A new call starts over. */
        void startAnim(Runnable after) {
            done = after;
            radius = 0;
            handler.removeCallbacks(step);
            handler.post(step);
        }

        @Override
        protected void onDetachedFromWindow() {
            handler.removeCallbacks(step);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            if (radius > 0) cv.drawCircle(getWidth() / 2f, getHeight() / 2f, radius, ripple);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The forward chevron (Ui.drawChevron), primary ink while focused
    // -----------------------------------------------------------------------------------------------------------

    static final class Chevron extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Chevron(Context c) {
            super(c);
        }

        private boolean on() {
            for (int s : getDrawableState()) if (s == android.R.attr.state_focused) return true;
            return false;
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            boolean on = on();
            Ui.drawChevron(cv, paint, path, getWidth(), getHeight(), on ? Ui.INK_ON : Ui.INK_DIM,
                    Ui.fx(getContext(), on ? 3.5f : 3f));
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The check mark: Ui.drawCheck (blue disc, white tick)
    // -----------------------------------------------------------------------------------------------------------

    static final class Check extends View {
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

    // -----------------------------------------------------------------------------------------------------------
    // The switch: VAVA's SwitchView states and 200 ms animation, drawn with Ui.drawSwitch
    // -----------------------------------------------------------------------------------------------------------

    static final class SwitchView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private boolean checked;
        private int cx = -1;
        private AnimatorSet running;

        SwitchView(Context c) {
            super(c);
        }

        boolean isChecked() {
            return checked;
        }

        /** The state without animation (VAVA's setChecked + onMeasure: a closed switch starts with a 1 px ring). */
        void setChecked(boolean on) {
            if (running != null) running.cancel();
            checked = on;
            place();
            invalidate();
        }

        private void place() {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            cx = checked ? w - h / 2 : h / 2;
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            place();
        }

        /** VAVA's setCheckState: animates to the other state for 200 ms; {@code end} runs when it is over. */
        void toggle(final Runnable end) {
            final int w = getWidth(), h = getHeight();
            final boolean open = !checked;
            if (running != null) running.cancel();
            ValueAnimator translate = ValueAnimator.ofInt(open ? h / 2 : w - h / 2, open ? w - h / 2 : h / 2);
            translate.addUpdateListener(a -> {
                cx = (Integer) a.getAnimatedValue();
                invalidate();
            });
            AnimatorSet set = new AnimatorSet();
            set.play(translate);
            set.setDuration(200);
            set.addListener(new android.animation.AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(android.animation.Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    if (running == animation) running = null;
                    if (cancelled) return;
                    checked = open;
                    if (end != null) end.run();
                }
            });
            running = set;
            set.start();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            if (cx < 0) place();
            float pos = w > h ? (cx - h / 2f) / (w - h) : (checked ? 1f : 0f);
            Ui.drawSwitch(cv, paint, track, w, h, pos);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The toast (GFToast's place and time: top right at 120 / 110, short): a dark glass pill
    // -----------------------------------------------------------------------------------------------------------

    static void toast(Context c, CharSequence text) {
        FrameLayout box = new FrameLayout(c);
        box.setBackground(Ui.shape(Ui.GLASS_SOLID, Ui.fx(c, 24), Math.max(1, Ui.px(c, 1)), Ui.EDGE));
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(Ui.INK_ON);
        Ui.text(t, 30, 500);
        t.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.px(c, 36), Ui.px(c, 20), Ui.px(c, 36), Ui.px(c, 20));
        box.addView(t, lp);
        Toast toast = new Toast(c);
        toast.setView(box);
        toast.setGravity(Gravity.END | Gravity.TOP, Ui.px(c, 120), Ui.px(c, 110));
        toast.setDuration(Toast.LENGTH_SHORT);
        toast.show();
    }

    // -----------------------------------------------------------------------------------------------------------
    // The menu-key picture of the screensaver screen (menu_icon_n: two corner brackets and three list lines)
    // -----------------------------------------------------------------------------------------------------------

    static final class MenuKeyIcon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        MenuKeyIcon(Context c) {
            super(c);
            p.setColor(Ui.INK_ON);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.SQUARE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float sx = getWidth() / 104f, sy = getHeight() / 40f;
            p.setStrokeWidth(2f * sy);
            cv.drawLine(18 * sx, 8 * sy, 18 * sx, 24 * sy, p);          // left bracket
            cv.drawLine(18 * sx, 8 * sy, 26 * sx, 8 * sy, p);
            cv.drawLine(84 * sx, 16 * sy, 84 * sx, 32 * sy, p);         // right bracket
            cv.drawLine(76 * sx, 32 * sy, 84 * sx, 32 * sy, p);
            p.setStrokeWidth(3f * sy);
            for (int i = 0; i < 3; i++) {                                // three list lines, each with a bullet
                float y = (7 + i * 12) * sy;
                cv.drawLine(36 * sx, y, 37 * sx, y, p);
                cv.drawLine(42 * sx, y, 68 * sx, y, p);
            }
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // The default screensaver picture (VAVA's im_screen_saver_default, redrawn): a blue to green diagonal that
    // turns red at the top right and olive at the bottom left
    // -----------------------------------------------------------------------------------------------------------

    private static final int[] TL = {0, 170, 255}, TR = {251, 0, 70}, BL = {144, 146, 0}, BR = {0, 128, 0};
    private static Bitmap defaultBitmap;

    /** The picture as a bitmap (computed once). */
    static synchronized Bitmap defaultImage() {
        if (defaultBitmap == null) {
            final int n = 96;
            int[] px = new int[n * n];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    float x = i / (n - 1f), y = j / (n - 1f);
                    float t = (x + y) / 2, d = x - y, a = Math.abs(d);
                    int[] side = d >= 0 ? TR : BL;
                    int rgb = 0xFF000000;
                    for (int k = 0; k < 3; k++) {
                        float main = TL[k] + (BR[k] - TL[k]) * t;
                        int v = Math.round(main * (1 - a) + side[k] * a);
                        rgb |= Math.max(0, Math.min(255, v)) << (16 - 8 * k);
                    }
                    px[j * n + i] = rgb;
                }
            }
            defaultBitmap = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
        }
        return defaultBitmap;
    }

    /** A bitmap stretched over the view's bounds (as a background), with rounded corners of {@code radius} px. */
    static Drawable stretched(final Bitmap b, final float radius) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            private final RectF rect = new RectF();

            {
                paint.setShader(new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }

            @Override
            public void draw(Canvas canvas) {
                Rect r = getBounds();
                if (r.isEmpty()) return;
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(r.width() / (float) b.getWidth(), r.height() / (float) b.getHeight());
                m.postTranslate(r.left, r.top);
                paint.getShader().setLocalMatrix(m);
                rect.set(r);
                canvas.drawRoundRect(rect, radius, radius, paint);
            }

            @Override
            public void setAlpha(int alpha) {
                paint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(ColorFilter cf) {
                paint.setColorFilter(cf);
            }

            @Override
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }
}
