package org.chroma.compat;

import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * VAVA's eye protection warning (ProjectorSettings IrDetectBroadcastActivity) drawn in Prism's look (user choice
 * 2026-12-20, mockup A: a full dark screen like Prism's first setup). Called from its onCreate right after its own
 * setContentView (compat/hook-eye-protection.py); everything VAVA does stays VAVA's: the light it sets, closing on
 * any key, and after three warnings in 30 s the button that turns eye protection off.
 *
 * <p>The new screen keeps the three views VAVA's code looks up, with VAVA's ids: {@code message} (a TextView VAVA
 * writes its own text into: kept, hidden), {@code button} (the LinearLayout VAVA shows after three warnings and
 * focuses) and {@code close_eyeprotection} (the button inside it, whose click goes to VAVA's onClick). The texts are
 * Prism's (strings_eye.xml, 10 languages), read from the Prism app; English if Prism cannot be read.
 *
 * <p>Sizes are 1080p pixels scaled to the screen, as in Prism (px = v * long side / 1920).
 */
public final class EyeLook {
    private EyeLook() {}

    private static final String TAG = "ChromaEyeLook";
    private static final String PRISM = "org.prism.projector";
    private static final String VAVA = "com.smc.android.projectorsettings";

    static final int BG = 0xFF0A0A0D;
    static final int INK_ON = 0xFFF5F5F7;
    static final int INK = 0xFFC7C7CC;
    static final int INK_DIM = 0xFFA1A1AA;
    static final int INK_DARK = 0xFF0A0A0D;
    static final int ORANGE = 0xFFFFB340;
    static final int[] LINE = {0xFF3D8BFF, 0xFFA66CFF, 0xFFFF5A5F, 0xFFFFB340};

    /** Replaces the content of VAVA's warning with the Prism screen. Never throws: VAVA's own layout stays then. */
    public static void apply(Activity a) {
        try {
            build(a);
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "Prism look not applied, VAVA's screen kept", e);
        }
    }

    private static void build(final Activity a) {
        Resources vr = a.getResources();
        int idMessage = vr.getIdentifier("message", "id", VAVA);
        int idButton = vr.getIdentifier("button", "id", VAVA);
        int idClose = vr.getIdentifier("close_eyeprotection", "id", VAVA);
        if (idMessage == 0 || idButton == 0 || idClose == 0) {
            Log.w(TAG, "VAVA's view ids not found, VAVA's screen kept");
            return;
        }
        Resources pr = null;
        try {
            pr = a.createPackageContext(PRISM, 0).getResources();
        } catch (Exception e) {
            Log.w(TAG, "Prism texts not readable, English used: " + e);
        }
        final Context c = a;
        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(BG);

        View mark = new Wordmark(c, font(pr, 700));
        root.addView(mark, at(c, 96, 56, -2, 64));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(new EyeOff(c), new LinearLayout.LayoutParams(px(c, 220), px(c, 220)));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(px(c, 900), -2);
        colLp.setMarginStart(px(c, 96));
        row.addView(col, colLp);
        col.addView(text(c, text(pr, "eye_title", "Eye protection"), 72, INK_ON, font(pr, 700)));
        TextView body = text(c, text(pr, "eye_body",
                "Someone is close to the lens. The light is turned down to its lowest. "
                        + "Step back, or remove what is in front of it."), 34, INK, font(pr, 400));
        body.setLineSpacing(0, 1.3f);
        col.addView(body, top(c, 28));
        col.addView(text(c, text(pr, "eye_hint", "Press any key to go back"), 28, INK_DIM, font(pr, 400)), top(c, 36));
        FrameLayout.LayoutParams rowLp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        root.addView(row, rowLp);

        // VAVA writes its own text into this one (updateUi): kept for it, never shown
        TextView message = new TextView(c);
        message.setId(idMessage);
        message.setVisibility(View.GONE);
        root.addView(message, new FrameLayout.LayoutParams(0, 0));

        // shown and focused by VAVA after three warnings (updateUi); its button goes to VAVA's onClick
        LinearLayout buttonRow = new LinearLayout(c);
        buttonRow.setId(idButton);
        buttonRow.setVisibility(View.GONE);
        final TextView close = text(c, text(pr, "eye_turn_off", "Turn off eye protection"), 30, INK_DARK, font(pr, 600));
        close.setId(idClose);
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setClickable(true);
        close.setPadding(px(c, 48), 0, px(c, 48), 0);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(INK_ON);
        pill.setCornerRadius(px(c, 42));
        close.setBackground(pill);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    a.getClass().getMethod("onClick", View.class).invoke(a, v);
                } catch (Exception e) {
                    Log.w(TAG, "VAVA's onClick not reached", e);
                }
            }
        });
        buttonRow.addView(close, new LinearLayout.LayoutParams(-2, px(c, 84)));
        FrameLayout.LayoutParams brLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        brLp.setMarginEnd(px(c, 96));
        brLp.bottomMargin = px(c, 96);
        root.addView(buttonRow, brLp);

        a.setContentView(root);
    }

    // ------------------------------------------------------------------------------------------------- helpers

    static int px(Context c, int v) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        return Math.round(v * Math.max(m.widthPixels, m.heightPixels) / 1920f);
    }

    private static FrameLayout.LayoutParams at(Context c, int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? w : px(c, w), h < 0 ? h : px(c, h),
                Gravity.TOP | Gravity.START);
        lp.setMarginStart(px(c, x));
        lp.topMargin = px(c, y);
        return lp;
    }

    private static LinearLayout.LayoutParams top(Context c, int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(c, margin);
        return lp;
    }

    private static TextView text(Context c, CharSequence s, int size, int color, Typeface f) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(c, size));
        t.setTypeface(f);
        t.setIncludeFontPadding(false);
        return t;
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

    /** "PRISM" with the colour line under it, as on Prism's Home and first setup. */
    static final class Wordmark extends View {
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);

        Wordmark(Context c, Typeface f) {
            super(c);
            text.setColor(INK_ON);
            text.setTypeface(f);
            text.setTextSize(px(c, 34));
            text.setLetterSpacing(10f / 34f);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(Math.round(text.measureText("PRISM")), px(getContext(), 64));
        }

        @Override
        protected void onDraw(Canvas cv) {
            Paint.FontMetrics fm = text.getFontMetrics();
            float top = (getHeight() - (fm.descent - fm.ascent)) / 2f;
            cv.drawText("PRISM", 0, top - fm.ascent, text);
            float bottom = top + (fm.descent - fm.ascent) + px(getContext(), 10);
            float lw = getWidth() - px(getContext(), 10);
            line.setShader(new LinearGradient(0, 0, lw, 0, LINE, null, Shader.TileMode.CLAMP));
            line.setAlpha(217);
            float t = Math.max(1, px(getContext(), 3));
            cv.drawRoundRect(new RectF(0, bottom - t, lw, bottom), t / 1.5f, t / 1.5f, line);
        }
    }

    /** An orange disc with a crossed-out eye. */
    static final class EyeOff extends View {
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        EyeOff(Context c) {
            super(c);
            disc.setColor(ORANGE);
            ink.setColor(INK_DARK);
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f, cx = w / 2f, cy = h / 2f;
            cv.drawCircle(cx, cy, r, disc);
            float s = r / 12f;                      // a 24 grid in the disc's middle 2/3
            ink.setStrokeWidth(1.8f * s);
            path.reset();
            path.moveTo(cx - 8 * s, cy);
            path.quadTo(cx, cy - 9 * s, cx + 8 * s, cy);
            path.quadTo(cx, cy + 9 * s, cx - 8 * s, cy);
            path.close();
            cv.drawPath(path, ink);
            cv.drawCircle(cx, cy, 2.6f * s, ink);
            cv.drawLine(cx - 7 * s, cy - 7 * s, cx + 7 * s, cy + 7 * s, ink);
        }
    }
}
