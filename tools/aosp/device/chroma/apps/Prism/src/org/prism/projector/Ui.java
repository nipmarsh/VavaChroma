package org.prism.projector;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.prism.projector.core.BarFit;

/**
 * Prism's "dark glass" look, shared by every screen: near-black frosted panels over the live picture, Inter text,
 * focus shown as brighter glass with a thin white ring and a slight scale-up, coloured icon chips, iOS-style
 * switches, sliders and segmented pickers. All drawn by our own code (no VAVA file is used).
 *
 * <p>Every screen is an overlay: the window is translucent and not dimmed, so the live picture stays visible and
 * keeps playing. Menus are a floating right side panel, option pickers a floating bottom bar, small questions a
 * centre card. Panels are frosted (real blur behind them) when the system offers cross-window blur, else a darker
 * translucent glass that reads well alone.
 *
 * <p>Sizes are written in 1080p pixels and scaled to the real screen: {@code px = v * max(width, height) / 1920}
 * (the long side, so a portrait report during start-up cannot shrink the layout; the screens are landscape-only).
 * The design's 1280x720 values are x 1.5.
 */
final class Ui {
    private Ui() {}

    // ---------------------------------------------------------------------------------------------------------
    // Palette
    // ---------------------------------------------------------------------------------------------------------

    /** Primary text: titles, focused rows, values on a focused row. */
    static final int INK_ON = 0xFFF5F5F7;
    /** Row text, secondary text. */
    static final int INK = 0xFFC7C7CC;
    /** Values and captions. */
    static final int INK_DIM = 0xFFA1A1AA;
    /** Text of a row that cannot be chosen. */
    static final int INK_OFF = 0xFF6E6E76;
    /** Text on a white (selected / focused button) pill. */
    static final int INK_DARK = 0xFF0A0A0D;

    /** Panel glass with blur behind it: rgba(18,18,22,.72). */
    static final int GLASS = 0xB8121216;
    /**
     * Panel glass without blur (this projector's GPU has none): 95 % opaque, so text stays readable over any picture.
     * At 90 % (0xE6) Home's clock and tiles showed through the Settings panel as readable ghost text; 95 % chosen by the user over 98 % (2026-12-18).
     */
    static final int GLASS_SOLID = 0xF2121216;
    /** Solid panel colour for the places that need one colour (fills behind cut-outs, page backgrounds). */
    static final int PANEL = GLASS_SOLID;
    /** 1 px panel edge: white 10 %. */
    static final int EDGE = 0x1AFFFFFF;
    /** Resting fill of tiles, groups and buttons: white 7 %. */
    static final int FILL = 0x12FFFFFF;
    /** Focused glass: white 18 %. */
    static final int FILL_ON = 0x2EFFFFFF;
    /** Focus ring: white 50 %. */
    static final int RING = 0x80FFFFFF;
    /** Hair lines between rows: white 7 %. */
    static final int LINE = 0x12FFFFFF;
    /** Slider / progress track: white 12 %. */
    static final int TRACK = 0x1FFFFFFF;
    /** Full-screen pages (focus pattern, keystone, password typing): near-black. */
    static final int SCREEN = 0xFF0A0A0D;
    static final int FOCUS_SCREEN = SCREEN;
    /** Small box fill (description, inputs on full-screen pages): white 12 %. */
    static final int DES_BG = 0x1FFFFFFF;

    /** Icon chip colours. */
    static final int BLUE = 0xFF3D8BFF, PURPLE = 0xFFA66CFF, GREEN = 0xFF4CD97B, ORANGE = 0xFFFFB340,
            RED = 0xFFFF5A5F, GREY = 0xFF3A3A44;
    /** Accent for "active" marks (pressed arrows, cursors, progress that is not a slider). */
    static final int ACCENT = BLUE;
    static final int ARROW_ON = BLUE;
    /** A warning value (status page). */
    static final int WARN = ORANGE;
    /** Thin frame lines on the focus pattern. */
    static final int FRAME = 0x60FFFFFF;

    // Geometry (1080p px)
    /** Side panel: width, distance from the screen edges, corner radius, inner padding. */
    static final int PANEL_W = 680, EDGE_GAP = 48, PANEL_RADIUS = 42, PANEL_PAD = 20;
    /** Menu rows: height, gap, corner radius. */
    static final int ROW_H = 96, ROW_GAP = 6, ROW_RADIUS = 24;
    /** Focus scale of rows and of tiles. */
    static final float ROW_SCALE = 1.03f, TILE_SCALE = 1.05f;

    /** Reference width of the measurements. */
    private static final float REF_WIDTH = 1920f;

    /** A length in 1080p pixels, scaled to this screen. */
    static int px(Context c, int v) {
        return Math.round(fx(c, v));
    }

    static float fx(Context c, float v) {
        android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
        float w = Math.max(m.widthPixels, m.heightPixels);
        return v * w / REF_WIDTH;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Type: Inter (SIL OFL 1.1, res/font/inter.ttf, licence res/raw/inter_ofl.txt), system sans-serif as fallback
    // for the scripts Inter does not cover (Chinese, Japanese, Arabic)
    // ---------------------------------------------------------------------------------------------------------

    private static final SparseArray<Typeface> FONTS = new SparseArray<>();

    /** Inter at {@code weight} (100..900, the variable font's wght axis). */
    static synchronized Typeface font(Context c, int weight) {
        Typeface t = FONTS.get(weight);
        if (t != null) return t;
        try {
            android.graphics.fonts.Font f = new android.graphics.fonts.Font.Builder(c.getResources(), R.font.inter)
                    .setFontVariationSettings("'wght' " + weight)
                    .setWeight(weight)
                    .build();
            t = new Typeface.CustomFallbackBuilder(new android.graphics.fonts.FontFamily.Builder(f).build())
                    .setSystemFallback("sans-serif")
                    .setStyle(new android.graphics.fonts.FontStyle(weight, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                    .build();
        } catch (Exception | LinkageError e) {
            Log.w(HardwareGuard.TAG, "Inter not loaded, system font used: " + e);
            t = Typeface.create(Typeface.SANS_SERIF, weight, false);
        }
        FONTS.put(weight, t);
        return t;
    }

    /** Text size in 1080p pixels, Inter regular. */
    static void text(TextView t, int size) {
        text(t, size, 400);
    }

    /** Text size in 1080p pixels, Inter at {@code weight}. */
    static void text(TextView t, int size, int weight) {
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(t.getContext(), size));
        t.setTypeface(font(t.getContext(), weight));
        t.setIncludeFontPadding(true);
    }

    /** {@link #INK}, {@link #INK_ON} while the parent row is focused. */
    static ColorStateList rowInk() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {INK_ON, INK});
    }

    /** {@link #INK_DIM}, {@link #INK_ON} while the parent row is focused (values). */
    static ColorStateList valueInk() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {INK_ON, INK_DIM});
    }

    /** Button text: dark on the focused white pill, else primary. */
    static ColorStateList buttonInk() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {INK_DARK, INK_ON});
    }

    static int blend(int from, int to, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(a, r, g, b);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Glass and focus drawables
    // ---------------------------------------------------------------------------------------------------------

    /** The ring width (1.5 design px). */
    static int ringWidth(Context c) {
        return Math.max(1, px(c, 2));
    }

    /** A rounded fill, optionally with a stroke. */
    static GradientDrawable shape(int fill, float radius, int strokeWidth, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (strokeWidth > 0) g.setStroke(strokeWidth, strokeColor);
        return g;
    }

    /**
     * Focus look as a background: focused = brighter glass with the white ring; {@code activated} (optional, 0 =
     * none) = the chosen value of a picker, a white pill; else {@code off} (0 = nothing).
     */
    static Drawable focusBg(Context c, float radius, int off, boolean activatedPill) {
        StateListDrawable s = new StateListDrawable();
        if (activatedPill) {
            s.addState(new int[] {android.R.attr.state_activated, android.R.attr.state_focused},
                    shape(INK_ON, radius, ringWidth(c), 0xFFFFFFFF));
            s.addState(new int[] {android.R.attr.state_activated}, shape(0xE6F5F5F7, radius, 0, 0));
        }
        s.addState(new int[] {android.R.attr.state_focused}, shape(FILL_ON, radius, ringWidth(c), RING));
        s.addState(new int[] {}, off == 0 ? new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                : shape(off, radius, 0, 0));
        return s;
    }

    static Drawable focusBg(Context c, float radius, int off) {
        return focusBg(c, radius, off, false);
    }

    /** A button: white 10 % at rest, the white pill (dark text, {@link #buttonInk}) while focused. */
    static Drawable buttonBg(Context c, float radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, shape(INK_ON, radius, 0, 0));
        s.addState(new int[] {}, shape(0x1AFFFFFF, radius, 0, 0));
        return s;
    }

    /** Scale (and lift) while focused, none otherwise; a short ease (120 ms). */
    static StateListAnimator focusScale(View v, float sx, float sy, float z) {
        Grow.whole(v);
        StateListAnimator a = new StateListAnimator();
        a.addState(new int[] {android.R.attr.state_focused}, ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat("scaleX", sx), PropertyValuesHolder.ofFloat("scaleY", sy),
                PropertyValuesHolder.ofFloat("translationZ", z)).setDuration(120));
        a.addState(new int[] {}, ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat("scaleX", 1f), PropertyValuesHolder.ofFloat("scaleY", 1f),
                PropertyValuesHolder.ofFloat("translationZ", 0f)).setDuration(120));
        return a;
    }

    static StateListAnimator focusScale(View v, float s) {
        return focusScale(v, s, s, 0f);
    }

    static void noClip(ViewGroup g) {
        g.setClipChildren(false);
        g.setClipToPadding(false);
    }

    /** True when the system blurs what is behind a window region (Android 12+, GPU and setting allow it). */
    static boolean blurAvailable(Context c) {
        try {
            WindowManager wm = c.getSystemService(WindowManager.class);
            return wm != null && wm.isCrossWindowBlurEnabled();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * Makes {@code v} a glass panel ({@code radius} in 1080p px): a 1 px white 10 % edge over the glass. With
     * cross-window blur the picture behind the panel (only the panel's area) is blurred (the platform's
     * BackgroundBlurDrawable, the per-region form of the window blur) and the glass is {@link #GLASS}; without it,
     * the darker {@link #GLASS_SOLID}.
     */
    static void glass(final View v, int radius) {
        glass(v, radius, GLASS);
    }

    /** {@link #glass(View, int)} with another tint over the blurred picture (the media screens' darker one). */
    static void glass(final View v, int radius, final int blurTint) {
        final Context c = v.getContext();
        final float r = fx(c, radius);
        final int edge = Math.max(1, Math.round(fx(c, 1.5f)));
        v.setBackground(shape(GLASS_SOLID, r, edge, EDGE));
        if (!blurAvailable(c)) return;
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                Drawable blur = blurDrawable(view, r, px(c, 60), blurTint);
                if (blur == null) return;
                GradientDrawable line = new GradientDrawable();
                line.setColor(Color.TRANSPARENT);
                line.setCornerRadius(r);
                line.setStroke(edge, EDGE);
                view.setBackground(new LayerDrawable(new Drawable[] {blur, line}));
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                view.setBackground(shape(GLASS_SOLID, r, edge, EDGE));
            }
        });
    }

    /** The platform's region blur (ViewRootImpl.createBackgroundBlurDrawable, Android 12+), or null. */
    private static Drawable blurDrawable(View v, float radius, int blurRadius, int tint) {
        try {
            Object root = View.class.getMethod("getViewRootImpl").invoke(v);
            if (root == null) return null;
            Drawable d = (Drawable) root.getClass().getMethod("createBackgroundBlurDrawable").invoke(root);
            d.getClass().getMethod("setColor", int.class).invoke(d, tint);
            d.getClass().getMethod("setCornerRadius", float.class).invoke(d, radius);
            d.getClass().getMethod("setBlurRadius", int.class).invoke(d, blurRadius);
            return d;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(HardwareGuard.TAG, "glass blur not available, solid glass used: " + e);
            return null;
        }
    }

    /** A coloured icon chip (rounded square) background. */
    static Drawable chip(Context c, int color, int radius) {
        return shape(color, fx(c, radius), 0, 0);
    }

    /** The colour of the top menu's icon chips. */
    static int chipColor(int icon) {
        if (icon == R.drawable.top_ic_image) return BLUE;
        if (icon == R.drawable.top_ic_audio) return PURPLE;
        if (icon == R.drawable.top_ic_network) return GREEN;
        if (icon == R.drawable.top_ic_bluetooth) return BLUE;
        if (icon == R.drawable.top_ic_personalization) return ORANGE;
        if (icon == R.drawable.top_ic_general) return GREY;
        if (icon == R.drawable.top_ic_toolbox) return GREY;
        return GREY;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Shared drawings: chevron, switch, check, slider
    // ---------------------------------------------------------------------------------------------------------

    /** The forward chevron in a w x h box (stroke about 2 design px, round). */
    static void drawChevron(Canvas cv, Paint p, Path path, float w, float h, int color, float stroke) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(stroke);
        p.setColor(color);
        float m = stroke / 2 + 1, cw = Math.min(w, h * 0.55f), x0 = (w - cw) / 2;
        path.reset();
        path.moveTo(x0 + m, m);
        path.lineTo(x0 + cw - m, h / 2);
        path.lineTo(x0 + m, h - m);
        cv.drawPath(path, p);
    }

    /** The iOS-style switch in a w x h box: a pill track (green when open, white 16 % closed), white knob. */
    static void drawSwitch(Canvas cv, Paint p, RectF r, float w, float h, float pos) {
        p.setStyle(Paint.Style.FILL);
        float th = Math.min(h, w * 0.62f), top = (h - th) / 2;
        r.set(0, top, w, top + th);
        p.setColor(blend(0x29FFFFFF, GREEN, pos));
        cv.drawRoundRect(r, th / 2, th / 2, p);
        float inset = th * 0.094f, kr = th / 2 - inset;
        float cx = th / 2 + (w - th) * Math.max(0f, Math.min(1f, pos));
        p.setColor(0x33000000);
        cv.drawCircle(cx, h / 2 + inset * 0.4f, kr, p);
        p.setColor(0xFFFFFFFF);
        cv.drawCircle(cx, h / 2, kr, p);
    }

    /** The selection mark: a blue disc with a white tick (size min(w, h)). */
    static void drawCheck(Canvas cv, Paint p, Path path, float w, float h) {
        float s = Math.min(w, h), ox = (w - s) / 2, oy = (h - s) / 2;
        p.setStyle(Paint.Style.FILL);
        p.setColor(BLUE);
        cv.drawCircle(ox + s / 2, oy + s / 2, s / 2, p);
        drawTick(cv, p, path, ox + s * 0.2f, oy + s * 0.2f, s * 0.6f, 0xFFFFFFFF, s * 0.1f);
    }

    /** A plain tick in an s x s box at (x, y). */
    static void drawTick(Canvas cv, Paint p, Path path, float x, float y, float s, int color, float stroke) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(stroke);
        p.setColor(color);
        path.reset();
        path.moveTo(x + s * 0.08f, y + s * 0.52f);
        path.lineTo(x + s * 0.38f, y + s * 0.8f);
        path.lineTo(x + s * 0.92f, y + s * 0.22f);
        cv.drawPath(path, p);
    }

    /** A slider track: white 12 % pill, the filled part in white, a white knob (bigger while {@code focused}). */
    static void drawSlider(Canvas cv, Paint p, RectF r, float x0, float x1, float cy, float frac, float th,
            float knob, boolean focused) {
        frac = Math.max(0f, Math.min(1f, frac));
        p.setStyle(Paint.Style.FILL);
        p.setColor(TRACK);
        r.set(x0, cy - th / 2, x1, cy + th / 2);
        cv.drawRoundRect(r, th / 2, th / 2, p);
        float x = x0 + (x1 - x0) * frac;
        p.setColor(INK_ON);
        r.set(x0, cy - th / 2, Math.max(x0 + th, x), cy + th / 2);
        cv.drawRoundRect(r, th / 2, th / 2, p);
        float k = focused ? knob : knob * 0.8f;
        p.setColor(0x40000000);
        cv.drawCircle(x, cy + k * 0.08f, k, p);
        p.setColor(0xFFFFFFFF);
        cv.drawCircle(x, cy, k, p);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Window
    // ---------------------------------------------------------------------------------------------------------

    /** The transparent full-screen root every overlay screen is built in; sets the window not to dim or paint. */
    static FrameLayout root(Activity a) {
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        FrameLayout r = new FrameLayout(a);
        r.setBackgroundColor(Color.TRANSPARENT);
        noClip(r);
        a.setContentView(r, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return r;
    }

    /** Layout params of a floating right side panel ({@link #PANEL_W} wide, {@link #EDGE_GAP} from the edges). */
    static FrameLayout.LayoutParams panelParams(Context c) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(c, PANEL_W), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END);
        int g = px(c, EDGE_GAP);
        lp.setMargins(g, g, g, g);
        return lp;
    }

    /** A panel title: 40 px semibold, primary ink. */
    static TextView title(Context c, CharSequence text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(INK_ON);
        text(t, 40, 600);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Right side panel: a floating glass panel at the right, 48 from the edges, rounded 42; the title line (none on
    // the top menu), then the rows in a scroll list
    // ---------------------------------------------------------------------------------------------------------

    /** The panel's pieces: {@code root} (the description box goes here), {@code list} (rows go here). */
    static final class Panel {
        FrameLayout root;
        /** The glass panel itself (title and list) inside {@link #root}. */
        LinearLayout box;
        LinearLayout list;
        ScrollView scroll;
        Description description;
    }

    /**
     * The scroll list of a glass panel. Rows past the visible part must not draw outside the panel (the panel and
     * the rows keep clipChildren off so a focused row's scale and ring are not cut), so the list clips to its own
     * outline: its height exactly, widened by {@code side} at the left and right (the panel's inner padding) so the
     * slightly larger focused row stays whole. A focused row scrolls in with {@link #FOCUS_MARGIN} of room above and
     * below, so its scaled edge and ring are never cut either.
     */
    static class PanelScroll extends ScrollView {
        /** Room kept above and below a row scrolled into view (1080p px). */
        static final int FOCUS_MARGIN = 8;
        private final android.graphics.Rect tmp = new android.graphics.Rect();
        private final int margin;

        PanelScroll(Context c, final int side) {
            super(c);
            margin = px(c, FOCUS_MARGIN);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            noClip(this);       // the outline below does the clipping, wider than the bounds at the sides
            setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setRect(-side, 0, v.getWidth() + side, v.getHeight());
                }
            });
            setClipToOutline(true);
        }

        @Override
        protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
            tmp.set(rect.left, Math.max(0, rect.top - margin), rect.right, rect.bottom + margin);
            return super.computeScrollDeltaToGetChildRectOnScreen(tmp);
        }
    }

    /**
     * Shows {@code v} again (hidden while a child screen or a confirm card covered it) with the focus back on
     * {@code focus}, the row focused when it was hidden, and the list where it was. Setting a view VISIBLE while
     * nothing has the focus makes the system focus its first focusable at once (ViewRootImpl.focusableViewAvailable):
     * the list jumped to the top and a screen that remembers its focused row saw row 0 instead. That auto-focus is
     * blocked while {@code v} turns visible. With no {@code focus} (or one that cannot take it any more) the first
     * row gets the focus, as before.
     */
    static void reveal(View v, View focus) {
        boolean canRefocus = focus != null && focus.isAttachedToWindow();
        if (v.getVisibility() == View.VISIBLE) {        // not hidden: nothing to undo, the focus is left alone
            if (canRefocus && !focus.hasFocus()) focus.requestFocus();
            return;
        }
        if (canRefocus && v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int was = g.getDescendantFocusability();
            g.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            v.setVisibility(View.VISIBLE);
            g.setDescendantFocusability(was);
        } else {
            v.setVisibility(View.VISIBLE);
        }
        if (canRefocus && focus.requestFocus()) return;
        if (v.getRootView().findFocus() == null) v.requestFocus();
    }

    /**
     * One panel on screen at a time: a screen that opens a child screen (every Prism screen is a translucent overlay)
     * hides its own panel while the child shows, and shows it again with the same row focused ({@link #reveal}) when
     * the child is gone.
     *
     * <p>Keyed on the window focus, not only on onPause/onResume: when the parent and the child are in two tasks
     * (the menu opened from Prism Home's Settings tile sat in Home's task, its singleTask screens in their own), the
     * parent could be resumed again while the child was still on top, and onResume showed the panel under the child.
     * The window focus only comes back once the child has really gone. Call {@link #opening} just before starting the
     * child (or from startActivityForResult), {@link #paused} from onPause and {@link #windowFocus} from
     * onWindowFocusChanged.
     */
    static final class ChildCover {
        private final Activity a;
        private final View panel;
        private final Runnable refocus;
        private boolean open;
        private View focus;

        ChildCover(Activity a, View panel) {
            this(a, panel, null);
        }

        /** {@code refocus}: run on return when the row focused before is gone (a list rebuilt meanwhile, by key). */
        ChildCover(Activity a, View panel, Runnable refocus) {
            this.a = a;
            this.panel = panel;
            this.refocus = refocus;
            // A child that finished inside its own onCreate never took the window focus, so no focus change comes
            // back: on resume with the focus already here, the panel is shown again (audit N9).
            a.registerActivityLifecycleCallbacks(new android.app.Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityPostResumed(Activity x) {
                    if (open && a.hasWindowFocus()) windowFocus(true);
                }
                @Override public void onActivityCreated(Activity x, android.os.Bundle b) { }
                @Override public void onActivityStarted(Activity x) { }
                @Override public void onActivityResumed(Activity x) { }
                @Override public void onActivityPaused(Activity x) { }
                @Override public void onActivityStopped(Activity x) { }
                @Override public void onActivitySaveInstanceState(Activity x, android.os.Bundle b) { }
                @Override public void onActivityDestroyed(Activity x) { }
            });
        }

        /** A child screen is being started from this one. */
        void opening() {
            open = true;
        }

        /** The child could not start: nothing to hide. */
        void cancel() {
            open = false;
        }

        /** True while a child started from here covers this screen. */
        boolean isOpen() {
            return open;
        }

        /** onPause: the child is coming up. */
        void paused() {
            hide();
        }

        /** onWindowFocusChanged: lost while the child is up (hide, also when no onPause came); back when it is gone. */
        void windowFocus(boolean has) {
            if (!open) return;
            if (!has) {
                hide();
            } else {
                open = false;
                View f = focus;
                focus = null;
                boolean gone = f == null || !f.isAttachedToWindow();
                reveal(panel, gone && refocus != null ? null : f);
                if (gone && refocus != null) refocus.run();
            }
        }

        private void hide() {
            if (!open || panel.getVisibility() != View.VISIBLE) return;
            focus = a.getCurrentFocus();        // before hiding: an invisible row loses its focus
            panel.setVisibility(View.INVISIBLE);
        }
    }

    /**
     * One panel on screen at a time, inside a screen too (user rule 2026-12-19): while a card, a dialog or a page of
     * the screen shows over its panel, the panel is hidden ({@link View#INVISIBLE}, its place kept), not only blocked
     * for the focus. {@link #show} brings it back with the row that had the focus when it was hidden, the list where
     * it was (the auto-focus of {@link #reveal} is blocked while it turns visible). A card replaced by another card
     * keeps the panel hidden and the row remembered first. Restore the panel's focusability before {@link #show}.
     */
    static final class Cover {
        private final java.util.ArrayList<View> hidden = new java.util.ArrayList<>();
        private View focus;

        /** True while views are hidden by this cover. */
        boolean isHiding() {
            return !hidden.isEmpty();
        }

        /** Hides each visible view (nulls and views hidden already are left alone); the focused row is remembered. */
        void hide(View... views) {
            hidden.removeIf(v -> !v.isAttachedToWindow());      // a screen rebuilt under an earlier card
            if (hidden.isEmpty()) focus = null;
            for (View v : views) {
                if (v == null || hidden.contains(v) || v.getVisibility() != View.VISIBLE) continue;
                if (focus == null) focus = v.findFocus();       // before hiding: an invisible row loses its focus
                hidden.add(v);
                v.setVisibility(View.INVISIBLE);
            }
        }

        /** Hides every view now in {@code g} (call it before the card is added to {@code g}). */
        void hideChildren(ViewGroup g) {
            View[] vs = new View[g.getChildCount()];
            for (int i = 0; i < vs.length; i++) vs[i] = g.getChildAt(i);
            hide(vs);
        }

        /** The hidden views shown again, the focus back on the remembered row (else the first row, as reveal). */
        void show() {
            if (hidden.isEmpty()) return;
            View f = focus;
            focus = null;
            java.util.ArrayList<View> vs = new java.util.ArrayList<>(hidden);
            hidden.clear();
            for (View v : vs) {
                if (v instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) v;
                    int was = g.getDescendantFocusability();
                    g.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    v.setVisibility(View.VISIBLE);
                    g.setDescendantFocusability(was);
                } else {
                    v.setVisibility(View.VISIBLE);
                }
            }
            if (f != null && f.isAttachedToWindow() && f.requestFocus()) return;
            for (View v : vs) {
                if (!v.isAttachedToWindow()) continue;
                if (v.getRootView().findFocus() == null) v.requestFocus();
                break;
            }
        }
    }

    /**
     * Before a list's rows are removed to be rebuilt: when a row inside {@code holder} has the focus, the focus is
     * parked on {@code holder} itself (made focusable for that time, no highlight). Removing the focused row otherwise
     * makes Android give the focus to the first focusable of the window (ViewGroup.removeAllViews -> rootViewRequestFocus):
     * a side list, a tab or a button lit up for the frames the rebuild took, and its focus listeners ran. A holder
     * inside a ScrollView taller than the view port does not scroll it. Undone by {@link #focusAfterLayout} or
     * {@link #unpark}.
     */
    static void parkFocus(ViewGroup holder) {
        if (!holder.hasFocus() || holder.isFocused()) return;
        holder.setDefaultFocusHighlightEnabled(false);
        holder.setFocusable(true);
        if (holder.getDescendantFocusability() == ViewGroup.FOCUS_AFTER_DESCENDANTS) {
            holder.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        }
        holder.requestFocus();
    }

    /** {@link #parkFocus} undone: the holder no longer takes the focus (a parked focus left there moves on). */
    static void unpark(ViewGroup holder) {
        if (holder.isFocusable()) holder.setFocusable(false);
    }

    /**
     * Focuses {@code target} once the pending layout is done, with {@code scroll} first put back at {@code scrollY}
     * (where the list was): the ScrollView then moves only if the target is not fully in view, instead of starting
     * at the top of a rebuilt list and bringing the row up from the bottom edge. Before the layout the ScrollView
     * clamps a scroll to the old content's height, so both wait for it. {@code scrollY} below 0 keeps the scroll as
     * it is. {@code parked}, if not null, is {@link #unpark}ed afterwards.
     */
    static void focusAfterLayout(final ScrollView scroll, final int scrollY, final View target, final ViewGroup parked) {
        final android.view.ViewTreeObserver.OnGlobalLayoutListener[] l = new android.view.ViewTreeObserver.OnGlobalLayoutListener[1];
        l[0] = () -> {
            scroll.getViewTreeObserver().removeOnGlobalLayoutListener(l[0]);
            if (scrollY >= 0) scroll.scrollTo(scroll.getScrollX(), scrollY);
            if (target.isAttachedToWindow()) target.requestFocus();
            if (parked != null) unpark(parked);
        };
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(l[0]);
        scroll.requestLayout();
    }

    /**
     * Which item of a screen had the focus, by a stable key (a package, a path, an SSID), kept in this process while
     * the screen is away, so a screen that Android relaunches (a configuration change while another app was in front:
     * a BT keyboard or mouse, another orientation) comes back on the same item rather than the first. A screen that
     * closes itself (Back) forgets it, so a new opening still starts on the first item.
     */
    static final class FocusMemory {
        private static final java.util.HashMap<String, String> KEYS = new java.util.HashMap<>();

        private FocusMemory() { }

        /** In onStop: keeps {@code key} unless the screen is finishing (then forgets it). */
        static void stopped(Activity a, String key) {
            String name = a.getClass().getName();
            if (a.isFinishing() || key == null) KEYS.remove(name);
            else KEYS.put(name, key);
        }

        /** The key kept for this screen, or null; read once (it is forgotten). */
        static String take(Activity a) {
            return KEYS.remove(a.getClass().getName());
        }
    }

    static Panel sidePanel(Activity a, int title) {
        Panel p = new Panel();
        p.root = root(a);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        glass(panel, PANEL_RADIUS);
        panel.setPadding(px(a, PANEL_PAD), px(a, title != 0 ? 12 : PANEL_PAD), px(a, PANEL_PAD), px(a, PANEL_PAD));
        noClip(panel);
        if (title != 0) {       // title 0: no title line (the top menu has none)
            TextView t = title(a, a.getText(title));
            t.setPaddingRelative(px(a, 24), 0, px(a, 24), 0);
            panel.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(a, 120)));
        }
        p.scroll = new PanelScroll(a, px(a, PANEL_PAD));
        p.scroll.setFillViewport(false);
        p.list = new LinearLayout(a);
        p.list.setOrientation(LinearLayout.VERTICAL);
        p.list.setPadding(0, px(a, 4), 0, px(a, 4));
        noClip(p.list);
        p.scroll.addView(p.list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(p.scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = panelParams(a);
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.gravity = Gravity.END | Gravity.TOP;     // grows downwards as rows come and go, never jumps
        p.root.addView(panel, lp);
        p.box = panel;
        return p;
    }

    /**
     * A menu row: the label (wraps to two lines when long), then the forward chevron at the right. Focused: brighter
     * glass with the white ring, slightly larger, label in primary ink. {@code enabled} false: a row that cannot be
     * chosen (dim text and chevron, not focusable). Children: label, spacer, chevron (in this order).
     */
    static LinearLayout row(Context c, CharSequence label, boolean enabled) {
        return row(c, label, enabled, 0);
    }

    /** A top menu row: the icon on its coloured chip before the label, no chevron. */
    static LinearLayout iconRow(Context c, CharSequence label, int icon) {
        return row(c, label, true, icon);
    }

    private static LinearLayout row(Context c, CharSequence label, boolean enabled, int icon) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(enabled);
        r.setClickable(enabled);
        r.setBackground(focusBg(c, fx(c, ROW_RADIUS), 0));
        r.setStateListAnimator(focusScale(r, ROW_SCALE));
        r.setPaddingRelative(px(c, icon != 0 ? 20 : 28), 0, px(c, 28), 0);
        if (icon != 0) {
            FrameLayout chip = new FrameLayout(c);
            chip.setBackground(chip(c, chipColor(icon), 16));
            ImageView iv = new ImageView(c);
            iv.setImageResource(icon);
            iv.setDuplicateParentStateEnabled(true);
            chip.setDuplicateParentStateEnabled(true);
            chip.addView(iv, new FrameLayout.LayoutParams(px(c, 34), px(c, 34), Gravity.CENTER));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(px(c, 58), px(c, 58));
            ip.setMarginEnd(px(c, 24));
            r.addView(chip, ip);
        }
        TextView l = new TextView(c);
        l.setText(label);
        text(l, 30, icon != 0 ? 500 : 400);
        l.setMaxLines(2);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);   // long translations end with "…", not a cut word
        if (enabled) l.setTextColor(rowInk()); else l.setTextColor(INK_OFF);
        l.setDuplicateParentStateEnabled(true);
        l.setMaxWidth(px(c, 400));
        r.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (icon == 0) {
            r.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            Chevron ch = new Chevron(c);
            ch.setDuplicateParentStateEnabled(true);
            if (!enabled) ch.setAlpha(0.5f);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(px(c, 18), px(c, 30));
            cp.setMarginStart(px(c, 12));
            r.addView(ch, cp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(c, ROW_H));
        lp.bottomMargin = px(c, ROW_GAP);
        r.setLayoutParams(lp);
        return r;
    }

    /**
     * A read-only line of the status page: the label at the left, the value right-aligned, a hair line under it. Not
     * focusable. Returns the value view.
     */
    static TextView infoRow(LinearLayout list, int label) {
        Context c = list.getContext();
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(px(c, ROW_H));
        r.setPaddingRelative(px(c, 28), px(c, 16), px(c, 28), px(c, 16));
        TextView l = new TextView(c);
        l.setText(label);
        l.setTextColor(INK_ON);
        text(l, 28);
        r.addView(l, new LinearLayout.LayoutParams(px(c, 260), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = new TextView(c);
        v.setText(R.string.none);
        v.setTextColor(INK);
        text(v, 28);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vp.setMarginStart(px(c, 20));
        r.addView(v, vp);
        list.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(LINE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(c, 2)));
        hp.setMarginStart(px(c, 28));
        hp.setMarginEnd(px(c, 28));
        list.addView(line, hp);
        return v;
    }

    /**
     * The description box: a small glass card left of the panel (24 gap), 500 wide, text 26 px secondary ink. Its
     * top is the focused row's top on screen; it hides when the focus moves and shows again 200 ms later.
     */
    static final class Description {
        private static final long SHOW_DELAY_MS = 200;
        private final FrameLayout root;
        private final FrameLayout box;
        private final TextView text;
        private View pending;
        private final Runnable show = new Runnable() {
            @Override
            public void run() {
                View row = pending;
                if (row == null || !row.isFocused()) return;
                int[] at = new int[2], r0 = new int[2];
                row.getLocationOnScreen(at);
                root.getLocationOnScreen(r0);
                int top = at[1] - r0[1];
                box.measure(View.MeasureSpec.makeMeasureSpec(px(root.getContext(), 500), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int h = box.getMeasuredHeight();
                int edge = px(root.getContext(), EDGE_GAP);
                if (root.getHeight() > 0 && top + h > root.getHeight() - edge) top = root.getHeight() - edge - h;
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
                lp.topMargin = Math.max(edge, top);
                box.setLayoutParams(lp);
                box.setVisibility(View.VISIBLE);
            }
        };

        Description(FrameLayout root) {
            this.root = root;
            Context c = root.getContext();
            box = new FrameLayout(c);
            glass(box, 28);
            text = new TextView(c);
            text.setTextColor(INK);
            text(text, 26);
            text.setLineSpacing(px(c, 6), 1f);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.START);
            tp.setMargins(px(c, 32), px(c, 28), px(c, 32), px(c, 28));
            box.addView(text, tp);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(c, 500), ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            lp.rightMargin = px(c, PANEL_W + EDGE_GAP + 24);
            box.setVisibility(View.INVISIBLE);
            root.addView(box, lp);
        }

        /** The row {@code row} got the focus: hide, set {@code res}, show after 200 ms if still focused. */
        void focus(View row, int res) {
            box.setVisibility(View.INVISIBLE);
            box.removeCallbacks(show);
            text.setText(res);
            pending = row;
            box.postDelayed(show, SHOW_DELAY_MS);
        }

        /** The focus left the rows: the box goes invisible. */
        void hide() {
            box.removeCallbacks(show);
            pending = null;
            box.setVisibility(View.INVISIBLE);
        }
    }

    static Description description(Panel p) {
        if (p.description == null) p.description = new Description(p.root);
        return p.description;
    }

    /** The forward chevron: secondary while resting, primary and a little bolder while its row is focused. */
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
            drawChevron(cv, paint, path, getWidth(), getHeight(), on ? INK_ON : INK_DIM, fx(getContext(), on ? 3.5f : 3f));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Bottom bar: a floating glass bar at the bottom centre (48 from the edge, rounded 36) holding equal-width
    // tiles left to right, a segmented picker: the value in use is the white pill (with its tick), the focused tile
    // brighter glass with the ring and slightly larger. It scrolls when the tiles are wider than the screen.
    // ---------------------------------------------------------------------------------------------------------

    static final class Bar {
        LinearLayout tiles;
    }

    /** One bar tile: {@code view} (focusable), {@code check} (VISIBLE on the value in use), {@code label}. */
    static final class Tile {
        final FrameLayout view;
        final View check;
        final TextView label;

        private Tile(Context c, CharSequence text, int width, int labelStart) {
            this(c, text, width, labelStart, 28);
        }

        private Tile(Context c, CharSequence text, int width, int labelStart, int textSize) {
            view = new FrameLayout(c);
            view.setFocusable(true);
            view.setClickable(true);
            view.setBackground(focusBg(c, fx(c, 24), FILL, true));
            view.setStateListAnimator(focusScale(view, TILE_SCALE));
            label = new TextView(c);
            label.setText(text);
            label.setTextColor(new ColorStateList(new int[][] {{android.R.attr.state_activated}, {android.R.attr.state_focused}, {}},
                    new int[] {INK_DARK, INK_ON, INK}));
            label.setDuplicateParentStateEnabled(true);
            text(label, textSize, 500);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.CENTER_VERTICAL);
            lp.leftMargin = labelStart;
            lp.rightMargin = px(c, 16);   // a long label stops with "…" inside the tile
            view.addView(label, lp);
            check = new Check(c, true);
            check.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(px(c, 28), px(c, 28), Gravity.START | Gravity.CENTER_VERTICAL);
            cp.leftMargin = labelStart - px(c, 12) - px(c, 28);
            view.addView(check, cp);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT);
            vp.setMarginStart(px(c, 6));
            vp.setMarginEnd(px(c, 6));
            view.setLayoutParams(vp);
        }
    }

    /** Text widths of the labels in the bar tiles' font at {@code size}. */
    private static int[] measure(Context c, CharSequence[] labels, int size) {
        TextView probe = new TextView(c);
        text(probe, size, 500);
        int[] w = new int[labels.length];
        for (int i = 0; i < labels.length; i++) w[i] = (int) Math.ceil(probe.getPaint().measureText(labels[i].toString()));
        return w;
    }

    /** The bar with one tile per label, left to right (equal widths: the widest label plus the padding). */
    static Bar bottomBar(Activity a, CharSequence[] labels, Tile[] out) {
        Bar b = new Bar();
        FrameLayout root = root(a);
        FrameLayout bar = new FrameLayout(a);
        glass(bar, 36);
        bar.setPadding(px(a, 14), px(a, 14), px(a, 14), px(a, 14));
        noClip(bar);
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        noClip(scroll);
        b.tiles = new LinearLayout(a);
        b.tiles.setOrientation(LinearLayout.HORIZONTAL);
        noClip(b.tiles);
        scroll.addView(b.tiles, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bar.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(a, 104)));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int g = px(a, EDGE_GAP);
        bp.setMargins(g, g, g, g);
        root.addView(bar, bp);

        // The bar must fit the screen (BarFit: less padding, then own widths, then smaller text).
        int avail = a.getResources().getDisplayMetrics().widthPixels - 2 * g - 2 * px(a, 14);
        int[] widths = measure(a, labels, BarFit.TEXT);
        BarFit fit = BarFit.of(avail, widths, px(a, 12), px(a, 64), px(a, 56));
        int pad = fit.pad, size = fit.textSize;
        boolean equal = fit.equal;
        if (size != BarFit.TEXT) widths = measure(a, labels, size);
        int max = 0;
        for (int w : widths) max = Math.max(max, w);
        for (int i = 0; i < labels.length; i++) {
            int w = equal ? max : widths[i];
            out[i] = new Tile(a, labels[i], w + 2 * pad, pad + (w - widths[i]) / 2, size);
            b.tiles.addView(out[i].view);
        }
        return b;
    }

    /**
     * The selection mark: a blue disc with a white tick. In a bar tile ({@code marksTile}) it is a dark tick on the
     * white pill, and its visibility also marks the tile as the value in use (the white pill).
     */
    static final class Check extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final boolean marksTile;

        Check(Context c) {
            this(c, false);
        }

        Check(Context c, boolean marksTile) {
            super(c);
            this.marksTile = marksTile;
        }

        @Override
        public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            if (marksTile && getParent() instanceof View) ((View) getParent()).setActivated(visibility == View.VISIBLE);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (marksTile && getParent() instanceof View) ((View) getParent()).setActivated(getVisibility() == View.VISIBLE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (marksTile) {
                float s = Math.min(w, h);
                drawTick(cv, paint, path, (w - s) / 2, (h - s) / 2, s, INK_DARK, s * 0.13f);
            } else {
                drawCheck(cv, paint, path, w, h);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Focus screen (full screen: the picture must be a fixed pattern to focus on): near-black, four corner
    // patterns of white squares, the centre frame with its mark, the left / right arrows (blue while their key is
    // held) and the line under the frame.
    // ---------------------------------------------------------------------------------------------------------

    static final class FocusScreen {
        View left, right;
    }

    static FocusScreen focusScreen(Activity a, CharSequence line) {
        FocusScreen f = new FocusScreen();
        FrameLayout root = root(a);
        root.setBackgroundColor(SCREEN);
        int[][] corners = {{60, 60}, {1522, 60}, {60, 834}, {1522, 834}};
        for (int[] c : corners) place(root, new Pattern(a), c[0], c[1], 338, 186);
        place(root, new Target(a), 660, 300, 600, 350);
        f.left = new Arrow(a, false);
        f.right = new Arrow(a, true);
        place(root, f.left, 526, 456, 26, 38);
        place(root, f.right, 1340, 456, 26, 38);
        TextView t = new TextView(a);
        t.setText(line);
        t.setTextColor(INK_ON);
        text(t, 34, 500);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        // Even lines: at the full 1000 the line broke before "clearly", left alone on line 2 (2026-12-18), and
        // BREAK_STRATEGY_BALANCED changed nothing here. So the box gets the width that splits the text evenly.
        int max = px(a, 1000), width = max;
        float need = t.getPaint().measureText(line.toString());
        int lines = (int) Math.ceil(need / max);
        if (lines > 1) width = Math.min(max, (int) Math.ceil(need / lines) + px(a, 40));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.leftMargin = px(a, 960) - width / 2;          // centred under the frame, as the 1000-wide box was
        lp.topMargin = px(a, 750);
        root.addView(t, lp);
        return f;
    }

    private static void place(FrameLayout root, View v, int x, int y, int w, int h) {
        Context c = root.getContext();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(c, w), px(c, h), Gravity.TOP | Gravity.START);
        lp.leftMargin = px(c, x);
        lp.topMargin = px(c, y);
        root.addView(v, lp);
    }

    /** A corner pattern: 9 x 5 white squares of 34 px with 4 px gaps, 338 x 186. */
    private static final class Pattern extends View {
        private final Paint white = new Paint();

        Pattern(Context c) {
            super(c);
            white.setColor(Color.WHITE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = getWidth() / 338f, t = getHeight() / 186f;
            for (int i = 0; i < 9; i++) {
                for (int j = 0; j < 5; j++) {
                    cv.drawRect(i * 38 * s, j * 38 * t, (i * 38 + 34) * s, (j * 38 + 34) * t, white);
                }
            }
        }
    }

    /** The centre frame and mark: corner brackets (the middle of each side left open), a faint ring with a fine cross. */
    private static final class Target extends View {
        private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gap = new Paint();
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cross = new Paint();
        private final RectF r = new RectF();

        Target(Context c) {
            super(c);
            frame.setStyle(Paint.Style.STROKE);
            frame.setColor(FRAME);
            gap.setColor(SCREEN);
            ring.setStyle(Paint.Style.STROKE);
            ring.setColor(0x32FFFFFF);
            cross.setColor(Color.WHITE);
        }

        @Override
        protected void onDraw(Canvas cv) {
            Context c = getContext();
            float w = getWidth(), h = getHeight(), sw = fx(c, 2);
            frame.setStrokeWidth(sw);
            r.set(sw / 2, sw / 2, w - sw / 2, h - sw / 2);
            cv.drawRoundRect(r, fx(c, 30), fx(c, 30), frame);
            cv.drawRect(fx(c, 150), 0, fx(c, 450), sw, gap);
            cv.drawRect(fx(c, 150), h - sw, fx(c, 450), h, gap);
            cv.drawRect(0, fx(c, 115), sw, fx(c, 235), gap);
            cv.drawRect(w - sw, fx(c, 115), w, fx(c, 235), gap);
            float cx = w / 2, cy = h / 2, rw = fx(c, 4);
            ring.setStrokeWidth(rw);
            cv.drawCircle(cx, cy, fx(c, 53) - rw / 2, ring);
            float half = fx(c, 15), lw = Math.max(1f, fx(c, 1.5f)) / 2;
            cv.drawRect(cx - half, cy - lw, cx + half, cy + lw, cross);
            cv.drawRect(cx - lw, cy - half, cx + lw, cy + half, cross);
        }
    }

    /** A left or right arrow: a filled triangle with rounded corners, white, blue while its key is held
     *  (View.setSelected). */
    private static final class Arrow extends View {
        private final boolean right;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Arrow(Context c, boolean right) {
            super(c);
            this.right = right;
            paint.setStyle(Paint.Style.FILL);
            paint.setPathEffect(new CornerPathEffect(fx(c, 4)));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            path.reset();
            if (right) {
                path.moveTo(0, 0);
                path.lineTo(w, h / 2);
                path.lineTo(0, h);
            } else {
                path.moveTo(w, 0);
                path.lineTo(0, h / 2);
                path.lineTo(w, h);
            }
            path.close();
            paint.setColor(isSelected() ? ARROW_ON : Color.WHITE);
            cv.drawPath(path, paint);
        }

        @Override
        public void setSelected(boolean selected) {
            super.setSelected(selected);
            invalidate();
        }
    }
}
