package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Prism Home's pieces (mockup v3, sizes in 1080p px scaled like {@link Ui}): the glow background, the PRISM wordmark,
 * the status glyphs, and the three tile kinds (input 264 x 170, app 320 x 180 plus the 180 x 180 "All apps" tile,
 * tool 250 x 112 with a 60 px chip). Tiles are glass white 7 % with a 1.5 px white 10 % edge, radius 28; focused,
 * white 22 % with a 3 px white ring, scaled 1.06. Every glyph is drawn here on a 24 x 24 grid (the mockup's SVGs);
 * nothing is copied from another APK.
 */
final class HomeUi {
    private HomeUi() {}

    static final int TILE_RADIUS = 28;
    static final float FOCUS_SCALE = 1.06f;
    /** Focused glass: white 22 %. */
    static final int FILL_FOCUS = 0x38FFFFFF;
    /** The focus ring: white, 3 px (the mockup's 3 px white 90 % shadow ring). */
    static final int RING_FOCUS = 0xE6FFFFFF;
    static final int GLOW_BLUE = 0x143D8BFF;       // rgba(61,139,255,.08)
    static final int GLOW_PURPLE = 0x1AA66CFF;     // rgba(166,108,255,.10)

    /** Glyph kinds. */
    static final int G_HDMI = 1, G_AV = 2, G_USB = 3, G_WIFI = 4, G_ETHERNET = 5, G_BT = 6, G_ALL = 7, G_FOLDER = 8,
            G_BAG = 9, G_GEAR = 10, G_HELP = 11;

    // -----------------------------------------------------------------------------------------------------------
    // Background and top bar
    // -----------------------------------------------------------------------------------------------------------

    /** #0A0A0D with a purple glow upper right (900 x 520 at 88 %, -8 %) and a blue one lower left (800 x 480 at 8 %, 108 %). */
    static final class Glow extends View {
        private final Paint paint = new Paint();

        Glow(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            cv.drawColor(Ui.SCREEN);
            glow(cv, w, h, 0.88f * w, -0.08f * h, Ui.fx(getContext(), 900), Ui.fx(getContext(), 520), GLOW_PURPLE);
            glow(cv, w, h, 0.08f * w, 1.08f * h, Ui.fx(getContext(), 800), Ui.fx(getContext(), 480), GLOW_BLUE);
        }

        private void glow(Canvas cv, int w, int h, float cx, float cy, float rx, float ry, int color) {
            RadialGradient g = new RadialGradient(cx, cy, rx, new int[] {color, color & 0x00FFFFFF},
                    new float[] {0f, 0.7f}, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setScale(1f, ry / rx, cx, cy);
            g.setLocalMatrix(m);
            paint.setShader(g);
            cv.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
        }
    }

    /** "PRISM": #F5F5F7, 34 bold, letter spacing 10, a 3 px gradient line 10 below (85 %), drawn in a 64 high box. */
    static final class Wordmark extends View {
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private static final String WORD = "PRISM";

        Wordmark(Context c) {
            super(c);
            text.setColor(Ui.INK_ON);
            text.setTypeface(Ui.font(c, 700));
            text.setTextSize(Ui.fx(c, 34));
            text.setLetterSpacing(10f / 34f);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(Math.round(text.measureText(WORD)), Ui.px(getContext(), 64));
        }

        @Override
        protected void onDraw(Canvas cv) {
            Paint.FontMetrics fm = text.getFontMetrics();
            float h = getHeight();
            float top = (h - (fm.descent - fm.ascent)) / 2f;
            cv.drawText(WORD, 0, top - fm.ascent, text);
            float bottom = top + (fm.descent - fm.ascent) + Ui.fx(getContext(), 10);
            float lw = getWidth() - Ui.fx(getContext(), 10);
            line.setShader(new LinearGradient(0, 0, lw, 0, new int[] {Ui.BLUE, Ui.PURPLE, Ui.RED, Ui.ORANGE}, null,
                    Shader.TileMode.CLAMP));
            line.setAlpha(217);
            float t = Ui.fx(getContext(), 3);
            cv.drawRoundRect(new RectF(0, bottom - t, lw, bottom), t / 1.5f, t / 1.5f, line);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Glyphs (the mockup's 24 x 24 SVG paths)
    // -----------------------------------------------------------------------------------------------------------

    /** A stroked glyph on a 24 grid; {@code level} for Wi-Fi (0..3 lit arcs), {@code dim} draws it at 35 %. */
    static final class Glyph extends View {
        private int kind;
        private int level = 3;
        private boolean dim;
        private final int color;
        private final float stroke;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Glyph(Context c, int kind, int color, float stroke) {
            super(c);
            this.kind = kind;
            this.color = color;
            this.stroke = stroke;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(int kind, int level, boolean dim) {
            if (this.kind == kind && this.level == level && this.dim == dim) return;
            this.kind = kind;
            this.level = level;
            this.dim = dim;
            invalidate();
        }

        private void ink(int alphaPct) {
            p.setColor(color);
            p.setAlpha(Color.alpha(color) * alphaPct / 100);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            cv.save();
            cv.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            cv.scale(s, s);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setPathEffect(null);
            ink(dim ? 35 : 100);
            path.reset();
            switch (kind) {
                case G_HDMI:
                    path.moveTo(3, 8); path.lineTo(21, 8); path.lineTo(21, 14); path.lineTo(18, 17);
                    path.lineTo(6, 17); path.lineTo(3, 14); path.close();
                    path.moveTo(7, 11); path.lineTo(17, 11);
                    cv.drawPath(path, p);
                    break;
                case G_AV:
                    cv.drawCircle(12, 12, 8, p);
                    cv.drawCircle(12, 12, 3, p);
                    break;
                case G_USB:
                    path.moveTo(12, 2); path.lineTo(12, 16);
                    path.moveTo(8, 6); path.lineTo(12, 2); path.lineTo(16, 6);
                    path.moveTo(7, 12); path.lineTo(7, 15);
                    path.arcTo(new RectF(7, 10, 17, 20), 180, -180, false);
                    path.lineTo(17, 12);
                    cv.drawPath(path, p);
                    cv.drawCircle(12, 20, 2, p);
                    break;
                case G_WIFI: {
                    float[][] arcs = {{9, 16, 5}, {5.5f, 12.5f, 10}, {2, 9, 15}};   // start x, y, radius, inner first
                    for (int i = 0; i < 3; i++) {
                        float x = arcs[i][0], y = arcs[i][1], r = arcs[i][2];
                        float half = 12 - x;
                        float cy = y + (float) Math.sqrt(r * r - half * half);
                        float a0 = (float) Math.toDegrees(Math.atan2(y - cy, x - 12));
                        float sweep = -2 * a0 - 180;
                        path.reset();
                        path.arcTo(new RectF(12 - r, cy - r, 12 + r, cy + r), a0, sweep, true);
                        ink(dim || i >= level ? 35 : 100);
                        cv.drawPath(path, p);
                    }
                    ink(dim || level <= 0 ? 35 : 100);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(12, 19.5f, 1.2f, p);
                    break;
                }
                case G_ETHERNET:
                    path.moveTo(4, 6); path.lineTo(20, 6); path.lineTo(20, 16); path.lineTo(16, 16);
                    path.lineTo(16, 19); path.lineTo(8, 19); path.lineTo(8, 16); path.lineTo(4, 16); path.close();
                    path.moveTo(9, 9); path.lineTo(9, 11.5f);
                    path.moveTo(12, 9); path.lineTo(12, 11.5f);
                    path.moveTo(15, 9); path.lineTo(15, 11.5f);
                    cv.drawPath(path, p);
                    break;
                case G_BT:
                    path.moveTo(7, 7); path.lineTo(17, 17); path.lineTo(12, 22); path.lineTo(12, 2);
                    path.lineTo(17, 7); path.lineTo(7, 17);
                    cv.drawPath(path, p);
                    break;
                case G_ALL:
                    p.setStyle(Paint.Style.FILL);
                    cv.drawRoundRect(new RectF(3, 3, 10, 10), 2, 2, p);
                    cv.drawRoundRect(new RectF(14, 3, 21, 10), 2, 2, p);
                    cv.drawRoundRect(new RectF(3, 14, 10, 21), 2, 2, p);
                    cv.drawRoundRect(new RectF(14, 14, 21, 21), 2, 2, p);
                    break;
                case G_FOLDER:
                    p.setPathEffect(new CornerPathEffect(2));
                    path.moveTo(3, 5); path.lineTo(9, 5); path.lineTo(11, 7); path.lineTo(21, 7);
                    path.lineTo(21, 19); path.lineTo(3, 19); path.close();
                    cv.drawPath(path, p);
                    break;
                case G_BAG:
                    path.moveTo(5, 8); path.lineTo(19, 8); path.lineTo(18, 20); path.lineTo(6, 20); path.close();
                    path.moveTo(9, 8); path.lineTo(9, 6);
                    path.arcTo(new RectF(9, 3, 15, 9), 180, 180, false);
                    path.lineTo(15, 8);
                    cv.drawPath(path, p);
                    break;
                case G_GEAR:
                    cv.drawCircle(12, 12, 3, p);
                    path.moveTo(12, 2); path.lineTo(12, 5);
                    path.moveTo(12, 19); path.lineTo(12, 22);
                    path.moveTo(2, 12); path.lineTo(5, 12);
                    path.moveTo(19, 12); path.lineTo(22, 12);
                    path.moveTo(4.9f, 4.9f); path.lineTo(7, 7);
                    path.moveTo(17, 17); path.lineTo(19.1f, 19.1f);
                    path.moveTo(4.9f, 19.1f); path.lineTo(7, 17);
                    path.moveTo(17, 7); path.lineTo(19.1f, 4.9f);
                    cv.drawPath(path, p);
                    break;
                case G_HELP:
                    cv.drawCircle(12, 12, 9, p);
                    path.arcTo(new RectF(9.5f, 6.5f, 14.5f, 11.5f), 180, 236, true);
                    path.cubicTo(12.9f, 11.6f, 12.5f, 12.2f, 12.5f, 13);
                    cv.drawPath(path, p);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(12.2f, 16.8f, 1.1f, p);
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Tiles
    // -----------------------------------------------------------------------------------------------------------

    /** Glass fill by state (white 22 % focused, else 7 %). */
    private static Drawable fill(Context c) {
        float r = Ui.fx(c, TILE_RADIUS);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(FILL_FOCUS, r, 0, 0));
        s.addState(new int[] {}, Ui.shape(Ui.FILL, r, 0, 0));
        return s;
    }

    /** Over the content: the 3 px white ring focused, else the 1.5 px white 10 % edge. */
    private static Drawable edge(Context c) {
        float r = Ui.fx(c, TILE_RADIUS);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(Color.TRANSPARENT, r, Ui.px(c, 3), RING_FOCUS));
        s.addState(new int[] {}, Ui.shape(Color.TRANSPARENT, r, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE));
        return s;
    }

    /** A focusable glass tile of {@code w x h}, rounded and clipped, scaling to 1.06 while focused. */
    static FrameLayout tile(Context c, int w, int h) {
        FrameLayout t = new FrameLayout(c);
        t.setFocusable(true);
        t.setDefaultFocusHighlightEnabled(false);
        t.setBackground(fill(c));
        t.setForeground(edge(c));
        final float r = Ui.fx(c, TILE_RADIUS);
        t.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        t.setClipToOutline(true);
        t.setStateListAnimator(Ui.focusScale(t, FOCUS_SCALE));
        t.setLayoutParams(new LinearLayout.LayoutParams(Ui.px(c, w), Ui.px(c, h)));
        return t;
    }

    static TextView label(Context c, CharSequence s, int size, int weight, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        Ui.text(t, size, weight);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** An input tile: glyph top left (52), name (30 semibold) and sub-line (22, dim) at the bottom, playing dot top right. */
    static final class InputTile {
        final int number;
        final FrameLayout view;
        final TextView name;
        final TextView sub;
        final View dot;
        private boolean off;

        InputTile(Context c, int number, int glyph) {
            this.number = number;
            view = tile(c, 264, 170);
            int pad = Ui.px(c, 26);
            Glyph g = new Glyph(c, glyph, Ui.INK_ON, 1.8f);
            FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(Ui.px(c, 52), Ui.px(c, 52), Gravity.TOP | Gravity.START);
            gp.leftMargin = pad;
            gp.topMargin = pad;
            view.addView(g, gp);
            LinearLayout text = new LinearLayout(c);
            text.setOrientation(LinearLayout.VERTICAL);
            name = label(c, "", 30, 600, Ui.INK_ON);
            sub = label(c, "", 22, 400, Ui.INK_DIM);
            text.addView(name);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.topMargin = Ui.px(c, 4);
            text.addView(sub, sp);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
            tp.leftMargin = pad;
            tp.rightMargin = pad;
            tp.bottomMargin = Ui.px(c, 20);
            view.addView(text, tp);
            dot = new View(c);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Ui.GREEN);
            dot.setBackground(d);
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 14), Gravity.TOP | Gravity.END);
            dp.rightMargin = Ui.px(c, 24);
            dp.topMargin = pad;
            view.addView(dot, dp);
        }

        /** Name, sub-line (null = none), playing dot, and "off" (no signal: the tile at 45 %, full while focused). */
        void bind(String n, String subLine, boolean playing, boolean noSignal) {
            name.setText(n);
            sub.setText(subLine == null ? "" : subLine);
            sub.setVisibility(subLine == null ? View.GONE : View.VISIBLE);
            dot.setVisibility(playing ? View.VISIBLE : View.GONE);
            off = noSignal;
            focusChanged(view.hasFocus());
        }

        void focusChanged(boolean focused) {
            view.setAlpha(off && !focused ? 0.45f : 1f);
        }
    }

    /**
     * The now-playing card (top bar, right end): a glass pill 400 x 64 with the art thumb (48, rounded), title (22
     * semibold) over artist (18, dim) and the green playing dot. No hint text.
     */
    static final class NowCard {
        final FrameLayout view;
        final ImageView art;
        final TextView title, artist;
        final View dot;

        NowCard(Context c) {
            view = tile(c, 400, 64);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) view.getLayoutParams();
            lp.setMarginStart(Ui.px(c, 36));
            int pad = Ui.px(c, 8), th = Ui.px(c, 48);
            art = new ImageView(c);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackground(Ui.shape(Ui.FILL, Ui.fx(c, 12), 0, 0));
            final float r = Ui.fx(c, 12);
            art.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
                }
            });
            art.setClipToOutline(true);
            FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(th, th, Gravity.CENTER_VERTICAL | Gravity.START);
            ap.leftMargin = pad;
            view.addView(art, ap);
            LinearLayout text = new LinearLayout(c);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setGravity(Gravity.CENTER_VERTICAL);
            title = label(c, "", 22, 600, Ui.INK_ON);
            artist = label(c, "", 18, 400, Ui.INK_DIM);
            text.addView(title);
            text.addView(artist);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_VERTICAL | Gravity.START);
            tp.leftMargin = pad + th + Ui.px(c, 14);
            tp.rightMargin = Ui.px(c, 50);
            view.addView(text, tp);
            dot = new View(c);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Ui.GREEN);
            dot.setBackground(d);
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 14),
                    Gravity.CENTER_VERTICAL | Gravity.END);
            dp.rightMargin = Ui.px(c, 24);
            view.addView(dot, dp);
            view.setVisibility(View.GONE);
        }

        void bind(CharSequence t, CharSequence a, android.graphics.Bitmap bm, boolean playing) {
            title.setText(t == null ? "" : t);
            artist.setText(a == null ? "" : a);
            artist.setVisibility(a == null || a.length() == 0 ? View.GONE : View.VISIBLE);
            art.setImageBitmap(bm);
            dot.setVisibility(playing ? View.VISIBLE : View.INVISIBLE);
        }
    }

    /** An app tile: its banner filling 320 x 180, else its icon centred on glass with its label. */
    static FrameLayout appTile(Context c, Drawable banner, Drawable icon, CharSequence label) {
        FrameLayout t = tile(c, 320, 180);
        if (banner != null) {
            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(banner);
            t.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            t.setContentDescription(label);
            return t;
        }
        if (icon != null) {
            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(icon);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(Ui.px(c, 76), Ui.px(c, 76),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            ip.topMargin = Ui.px(c, 28);
            t.addView(iv, ip);
        }
        TextView l = label(c, label, 24, 600, Ui.INK_ON);
        l.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = lp.rightMargin = Ui.px(c, 18);
        lp.bottomMargin = Ui.px(c, 24);
        t.addView(l, lp);
        return t;
    }

    /** "All apps": 180 x 180, the four-square glyph (52) over the label (24 medium, {@link Ui#INK}), 14 apart. */
    static FrameLayout allAppsTile(Context c, CharSequence label) {
        FrameLayout t = tile(c, 180, 180);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(new Glyph(c, G_ALL, Ui.INK, 2f), new LinearLayout.LayoutParams(Ui.px(c, 52), Ui.px(c, 52)));
        TextView l = label(c, label, 24, 500, Ui.INK);
        // Two lines when needed: fr "Toutes les applications" was cut to "Toutes les ap…" (2026-12-18)
        l.setSingleLine(false);
        l.setMaxLines(2);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(c, 180 - 2 * 14),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(c, 14);
        col.addView(l, lp);
        t.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return t;
    }

    /**
     * A tool tile: 250 x 112 or wider for a long label (fr "Paramètres" was cut to "Param…", 2026-12-18), a 60 px chip
     * (radius 18) with its white glyph (34), then the label (28 medium), 20 apart.
     */
    static FrameLayout toolTile(Context c, int chipColor, int glyph, CharSequence label) {
        TextView l = label(c, label, 28, 500, Ui.INK_ON);
        int need = 26 + 60 + 20 + (int) Math.ceil(l.getPaint().measureText(label.toString()) / Ui.fx(c, 1)) + 4 + 26;
        FrameLayout t = tile(c, Math.min(Math.max(250, need), 400), 112);
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout chip = new FrameLayout(c);
        chip.setBackground(Ui.chip(c, chipColor, 18));
        chip.addView(new Glyph(c, glyph, 0xFFFFFFFF, 2f),
                new FrameLayout.LayoutParams(Ui.px(c, 34), Ui.px(c, 34), Gravity.CENTER));
        row.addView(chip, new LinearLayout.LayoutParams(Ui.px(c, 60), Ui.px(c, 60)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(Ui.px(c, 20));
        row.addView(l, lp);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        rp.leftMargin = rp.rightMargin = Ui.px(c, 26);
        t.addView(row, rp);
        return t;
    }

    /** A row title: 30 semibold, {@link Ui#INK_DIM}. */
    static TextView rowTitle(Context c, int text) {
        TextView t = label(c, c.getText(text), 30, 600, Ui.INK_DIM);
        t.setIncludeFontPadding(false);
        return t;
    }
}
