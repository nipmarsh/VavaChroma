package org.chroma.compat;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * LiveTV's source search screens drawn in Prism's look (user choice 2026-12-20, mockup A: a full dark screen like the
 * eye protection warning). Two screens of LiveTV ({@code com.mediatek.wwtv.tvcenter}), hooked by
 * compat/hook-source-search.py:
 * <ul>
 * <li>{@link #searching}: the "Searching for source" screen ({@code TurnkeyUiMainActivity.load}, id {@code loading}),
 * shown while LiveTV waits for the input's picture. Called right after LiveTV keeps the view.</li>
 * <li>{@link #timeout}: the screen after the search gave up ({@code TwinkleView}, layout {@code twinke_view}). Called
 * from {@code TwinkleView.init} after it looked its views up.</li>
 * </ul>
 * Everything LiveTV does stays LiveTV's: when the screens show and hide, the input name it writes, and the rotate
 * animation it starts. The views its code uses keep their ids and objects: {@code source_name} (the TextView LiveTV
 * writes the input name into) is moved into the new screen and restyled, {@code search_signal} (the ImageView LiveTV
 * rotates) is moved too and gets the Prism arc as its picture; the RETRY panel {@code windows_right} of the timeout
 * screen is not touched. The texts are Prism's (strings_source.xml, 10 languages), read from the Prism app; English if
 * Prism cannot be read.
 *
 * <p>Sizes are 1080p pixels scaled to the screen, as in Prism (px = v * long side / 1920).
 */
public final class SourceLook {
    private SourceLook() {}

    private static final String TAG = "ChromaSourceLook";
    private static final String PRISM = "org.prism.projector";

    static final int TRACK_SEARCH = 0x1AFFFFFF;
    static final int TRACK_TIMEOUT = 0x24FFFFFF;
    static final int DIAL = 260, ICON = 96;

    /** The "Searching for source" screen: {@code load} is LiveTV's RelativeLayout with id {@code loading}. */
    public static void searching(ViewGroup load) {
        apply(load, true);
    }

    /** The search timeout screen: {@code twinkle} is LiveTV's TwinkleView, with its layout inflated. */
    public static void timeout(ViewGroup twinkle) {
        apply(twinkle, false);
    }

    private static void apply(ViewGroup host, boolean searching) {
        try {
            build(host, searching);
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "Prism look not applied, LiveTV's screen kept", e);
        }
    }

    private static void build(ViewGroup host, boolean searching) {
        if (host == null) return;
        Context c = host.getContext();
        Resources lr = c.getResources();
        String pkg = c.getPackageName();
        int idLoading = lr.getIdentifier("loading", "id", pkg);
        int idName = lr.getIdentifier("source_name", "id", pkg);
        int idSpin = lr.getIdentifier("search_signal", "id", pkg);
        ViewGroup box = searching ? host : (idLoading == 0 ? null : (ViewGroup) host.findViewById(idLoading));
        TextView name = (box == null || idName == 0) ? null : (TextView) box.findViewById(idName);
        ImageView spin = (!searching || box == null || idSpin == 0) ? null : (ImageView) box.findViewById(idSpin);
        if (box == null || name == null || (searching && spin == null)) {
            Log.w(TAG, "LiveTV's views not found, LiveTV's screen kept");
            return;
        }
        Resources pr = null;
        try {
            pr = c.createPackageContext(PRISM, 0).getResources();
        } catch (Exception e) {
            Log.w(TAG, "Prism texts not readable, English used: " + e);
        }

        // LiveTV's views that its code keeps using: out of the old layout, into the new one
        detach(name);
        if (spin != null) {
            spin.clearAnimation();
            detach(spin);
        }
        box.removeAllViews();
        box.setBackgroundColor(EyeLook.BG);

        FrameLayout root = new FrameLayout(c);
        root.addView(new EyeLook.Wordmark(c, font(pr, 700)), at(c, 96, 56, -2, 64));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout dial = new FrameLayout(c);
        View track = new Track(c, searching ? TRACK_SEARCH : TRACK_TIMEOUT);
        dial.addView(track, new FrameLayout.LayoutParams(-1, -1));
        if (spin != null) {
            spin.setBackground(null);
            spin.setImageDrawable(new Arc(px(c, 3)));
            spin.setScaleType(ImageView.ScaleType.FIT_XY);
            spin.setVisibility(View.VISIBLE);
            dial.addView(spin, new FrameLayout.LayoutParams(-1, -1));
        }
        InputIcon icon = new InputIcon(c, name, !searching);
        dial.addView(icon, new FrameLayout.LayoutParams(px(c, ICON), px(c, ICON), Gravity.CENTER));
        row.addView(dial, new LinearLayout.LayoutParams(px(c, DIAL), px(c, DIAL)));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(px(c, 900), -2);
        colLp.setMarginStart(px(c, 96));
        row.addView(col, colLp);

        style(c, name, 72, EyeLook.INK_ON, font(pr, 700));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        name.setVisibility(View.VISIBLE);
        col.addView(name, new LinearLayout.LayoutParams(-1, -2));
        TextView status = new TextView(c);
        style(c, status, 34, EyeLook.INK, font(pr, 400));
        status.setText(searching ? text(pr, "source_searching", "Searching for source…")
                : text(pr, "source_no_signal", "No signal found"));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = px(c, 28);
        col.addView(status, stLp);

        root.addView(row, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        box.addView(root, new ViewGroup.LayoutParams(-1, -1));
    }

    // ------------------------------------------------------------------------------------------------- helpers

    static int px(Context c, int v) {
        return EyeLook.px(c, v);
    }

    private static void detach(View v) {
        if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    private static FrameLayout.LayoutParams at(Context c, int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? w : px(c, w), h < 0 ? h : px(c, h),
                Gravity.TOP | Gravity.START);
        lp.setMarginStart(px(c, x));
        lp.topMargin = px(c, y);
        return lp;
    }

    private static void style(Context c, TextView t, int size, int color, Typeface f) {
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(c, size));
        t.setTypeface(f);
        t.setIncludeFontPadding(false);
        t.setBackground(null);
        t.setPadding(0, 0, 0, 0);
    }

    /** Prism's text {@code name} in the current language, {@code english} when Prism cannot be read. */
    private static String text(Resources pr, String name, String english) {
        if (pr != null) {
            int id = pr.getIdentifier(name, "string", PRISM);
            if (id != 0) {
                try {
                    return pr.getString(id);
                } catch (Resources.NotFoundException e) {
                    // falls through
                }
            }
        }
        return english;
    }

    /** Prism's Inter at {@code weight}, the system sans-serif when Prism's font cannot be read. */
    private static Typeface font(Resources pr, int weight) {
        if (pr != null) {
            int id = pr.getIdentifier("inter", "font", PRISM);
            if (id != 0) {
                try {
                    Font f = new Font.Builder(pr, id).setFontVariationSettings("'wght' " + weight).setWeight(weight)
                            .build();
                    return new Typeface.CustomFallbackBuilder(new FontFamily.Builder(f).build())
                            .setSystemFallback("sans-serif")
                            .setStyle(new FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
                            .build();
                } catch (Exception | LinkageError e) {
                    Log.w(TAG, "Inter not loaded: " + e);
                }
            }
        }
        return Typeface.create(Typeface.SANS_SERIF, weight, false);
    }

    /** The dial's full circle, under the arc. */
    static final class Track extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Track(Context c, int color) {
            super(c);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(px(c, 3));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), half = paint.getStrokeWidth() / 2f;
            cv.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - half, paint);
        }
    }

    /**
     * The coloured arc LiveTV's rotate animation spins (counter-clockwise): about a quarter of the circle, fading in
     * Prism's colours from its leading end (blue) to its tail (orange).
     */
    static final class Arc extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float stroke;
        private final RectF oval = new RectF();
        static final float SWEEP = 100;

        Arc(float stroke) {
            this.stroke = stroke;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(stroke);
        }

        @Override
        public void draw(Canvas cv) {
            android.graphics.Rect b = getBounds();
            float half = stroke / 2f;
            oval.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            float cx = oval.centerX(), cy = oval.centerY();
            // the arc runs from -90 (top) to -90 + SWEEP; the rotation turns it counter-clockwise, so -90 leads
            float f = SWEEP / 360f;
            SweepGradient g = new SweepGradient(cx, cy,
                    new int[] {EyeLook.LINE[0], EyeLook.LINE[1], EyeLook.LINE[2], EyeLook.LINE[3], EyeLook.LINE[3]},
                    new float[] {0, f * 0.35f, f * 0.7f, f, 1});
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setRotate(-90, cx, cy);
            g.setLocalMatrix(m);
            paint.setShader(g);
            cv.drawArc(oval, -90, SWEEP, false, paint);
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
    }

    /**
     * The input's icon in the dial, Prism's outline icons (InputsUi): the HDMI plug, or the AV rings when LiveTV's
     * input name is "AV" (it writes "AV" for the composite input). Crossed out on the timeout screen.
     */
    static final class InputIcon extends View implements TextWatcher {
        private final TextView name;
        private final boolean crossed;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        InputIcon(Context c, TextView name, boolean crossed) {
            super(c);
            this.name = name;
            this.crossed = crossed;
            name.addTextChangedListener(this);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        static boolean isAv(CharSequence s) {
            return s != null && s.toString().trim().toUpperCase(java.util.Locale.ROOT).startsWith("AV");
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = getWidth() / 120f;
            paint.setColor(crossed ? EyeLook.INK_DIM : EyeLook.INK_ON);
            paint.setStrokeWidth(5 * s);
            if (isAv(name.getText())) {
                paint.setPathEffect(null);
                cv.drawCircle(60 * s, 60 * s, 31 * s, paint);
                cv.drawCircle(60 * s, 60 * s, 10 * s, paint);
            } else {
                path.reset();
                path.moveTo(5 * s, 43 * s);
                path.lineTo(115 * s, 43 * s);
                path.lineTo(115 * s, 68 * s);
                path.lineTo(106 * s, 68 * s);
                path.lineTo(106 * s, 77 * s);
                path.lineTo(14 * s, 77 * s);
                path.lineTo(14 * s, 68 * s);
                path.lineTo(5 * s, 68 * s);
                path.close();
                paint.setPathEffect(new CornerPathEffect(5 * s));
                cv.drawPath(path, paint);
                paint.setPathEffect(null);
                cv.drawLine(24 * s, 55 * s, 96 * s, 55 * s, paint);
            }
            if (crossed) {
                paint.setPathEffect(null);
                cv.drawLine(14 * s, 14 * s, 106 * s, 106 * s, paint);
            }
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}

        @Override
        public void afterTextChanged(Editable s) {
            invalidate();
        }
    }
}
