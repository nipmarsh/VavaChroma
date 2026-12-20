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
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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

/**
 * VAVA's look, drawn by our own code: the same sizes, colours, fonts and focus effects as VAVA's GFSettings screens
 * (values read from its layouts, drawables and adapters; images redrawn here as Canvas drawings, no VAVA file is
 * used). The window is translucent and not dimmed, so the live picture stays visible and keeps playing. Menus are a
 * right side panel (VAVA right_base / right_child_item), option pickers a bottom bar (bottom_base /
 * bottom_child_item), the focus screen is VAVA's fragment_electric_focus.
 *
 * <p>Sizes are written in VAVA's 1080p pixels (VAVA's dp x 2: the projector is xhdpi) and scaled to the real screen:
 * {@code px = v * max(width, height) / 1920} (the long side, so a portrait report during start-up cannot shrink the
 * layout; the screens are landscape-only).
 */
final class Ui {
    private Ui() {}

    // VAVA's colours (file: value)
    /** right_base side_layout, right_child_item unfocused, bottom_base layout_1: #ff333333 */
    static final int PANEL = 0xFF333333;
    /** right_base setting_recycler background (shows as the 2 px line between rows): #ff000000 */
    static final int LIST = 0xFF000000;
    /** title text, focused row text (RightAdapter #F0F0F0), focus screen text */
    static final int INK_ON = 0xFFF0F0F0;
    /** row text (right_child_item / RightAdapter #CCCCCC), bottom_child_item text */
    static final int INK = 0xFFCCCCCC;
    /** row text when the row cannot be chosen (RightAdapter #6D6D6D) */
    static final int INK_OFF = 0xFF6D6D6D;
    /** main_menu_item_bg_selector / image_schema_item_bg_selector focused gradient */
    static final int FOCUS_START = 0xFF00877E, FOCUS_END = 0xFF00BFB2;
    /** des_bg, des_side */
    static final int DES_BG = 0xFF353638, DES_SIDE = 0xFF4C4D4F;
    /** fragment_electric_focus background and its four frame-gap views */
    static final int FOCUS_SCREEN = 0xFF121212;
    /** electric_focus_center_bg stroke */
    static final int FRAME = 0x60FFFFFF;
    /** ic_electric_*_focused (pixel colour) */
    static final int ARROW_ON = 0xFF00BDB0;
    /** Our own (the status page has no VAVA original): a warning value. */
    static final int WARN = 0xFFFFB74D;

    /** Reference width of VAVA's measurements. */
    private static final float REF_WIDTH = 1920f;

    /** A length in VAVA's 1080p pixels, scaled to this screen. */
    static int px(Context c, int v) {
        return Math.round(fx(c, v));
    }

    private static float fx(Context c, float v) {
        android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
        float w = Math.max(m.widthPixels, m.heightPixels);
        return v * w / REF_WIDTH;
    }

    /** Text size in VAVA pixels; VAVA's default font (no fontFamily, normal weight). */
    static void text(TextView t, int vavaPx) {
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(t.getContext(), vavaPx));
        t.setTypeface(Typeface.DEFAULT);
        t.setIncludeFontPadding(true);
    }

    /** #CCCCCC, #F0F0F0 while the parent row is focused (RightAdapter's focus listener). */
    private static ColorStateList rowInk() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {INK_ON, INK});
    }

    /** VAVA's focused gradient (left to right), {@code radii} as GradientDrawable corner radii; else solid #333333. */
    private static Drawable focusBg(float[] radii) {
        GradientDrawable on = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {FOCUS_START, FOCUS_END});
        on.setCornerRadii(radii);
        GradientDrawable off = new GradientDrawable();
        off.setColor(PANEL);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, off);
        return s;
    }

    /** Scale (and lift) while focused, none otherwise, without delay (VAVA sets them in the focus listener). */
    private static StateListAnimator focusScale(View v, float sx, float sy, float z) {
        StateListAnimator a = new StateListAnimator();
        a.addState(new int[] {android.R.attr.state_focused}, ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat("scaleX", sx), PropertyValuesHolder.ofFloat("scaleY", sy),
                PropertyValuesHolder.ofFloat("translationZ", z)).setDuration(0));
        a.addState(new int[] {}, ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat("scaleX", 1f), PropertyValuesHolder.ofFloat("scaleY", 1f),
                PropertyValuesHolder.ofFloat("translationZ", 0f)).setDuration(0));
        return a;
    }

    static void noClip(ViewGroup g) {
        g.setClipChildren(false);
        g.setClipToPadding(false);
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

    // ---------------------------------------------------------------------------------------------------------
    // Right side panel (VAVA right_base: side_layout 340dp wide, #333333, full height; title 77dp high, 18sp
    // #F0F0F0, padding 30dp; list #000000 with 1dp top padding; rows right_child_item 76dp high + 1dp gap)
    // ---------------------------------------------------------------------------------------------------------

    /** The panel's pieces: {@code root} (the description box goes here), {@code list} (rows go here). */
    static final class Panel {
        FrameLayout root;
        LinearLayout list;
        ScrollView scroll;
        Description description;
    }

    static Panel sidePanel(Activity a, int title) {
        Panel p = new Panel();
        p.root = root(a);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL);
        noClip(panel);
        if (title != 0) {       // title 0: no title line (VAVA's top menu hides it: MainFragment.initView)
            TextView t = new TextView(a);
            t.setText(title);
            t.setTextColor(INK_ON);
            text(t, 36);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPaddingRelative(px(a, 60), 0, px(a, 60), 0);
            panel.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(a, 154)));
        }
        p.scroll = new ScrollView(a);
        p.scroll.setFillViewport(false);
        p.scroll.setVerticalScrollBarEnabled(false);
        p.scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        noClip(p.scroll);
        p.list = new LinearLayout(a);
        p.list.setOrientation(LinearLayout.VERTICAL);
        p.list.setBackgroundColor(LIST);
        p.list.setPadding(0, px(a, 2), 0, 0);
        noClip(p.list);
        p.scroll.addView(p.list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(p.scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.root.addView(panel, new FrameLayout.LayoutParams(px(a, 680), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
        return p;
    }

    /**
     * A menu row as VAVA's right_child_item in the image menu: no icon, the label in a 130dp column starting 30dp
     * in (wraps to two lines when longer, as "Light Source Settings" does), the forward chevron 8x14dp at 60dp from
     * the right. Focused: VAVA's gradient with rounded left corners, scaled 1.1 x 1.2 and lifted by 20, label white
     * (#F0F0F0) and the bold chevron. {@code enabled} false: VAVA's non-selectable row (#6D6D6D, chevron at half
     * alpha, not focusable).
     */
    static LinearLayout row(Context c, CharSequence label, boolean enabled) {
        return row(c, label, enabled, 0);
    }

    /**
     * VAVA's top menu row (MainFragment: setShowTitleImage, no forward chevron): the same row with a 25dp icon 30dp
     * in, 15dp before the label; {@code icon} is a state-list drawable (focused = VAVA's selected icon).
     */
    static LinearLayout iconRow(Context c, CharSequence label, int icon) {
        return row(c, label, true, icon);
    }

    private static LinearLayout row(Context c, CharSequence label, boolean enabled, int icon) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(enabled);
        r.setClickable(enabled);
        float rad = fx(c, 8);
        r.setBackground(focusBg(new float[] {rad, rad, 0, 0, 0, 0, rad, rad}));
        r.setStateListAnimator(focusScale(r, 1.1f, 1.2f, 20f));
        r.setPaddingRelative(px(c, 60), 0, 0, 0);
        if (icon != 0) {
            ImageView iv = new ImageView(c);
            iv.setImageResource(icon);
            iv.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(px(c, 50), px(c, 50));
            ip.setMarginEnd(px(c, 30));
            r.addView(iv, ip);
        }
        TextView l = new TextView(c);
        l.setText(label);
        text(l, 28);
        if (enabled) l.setTextColor(rowInk()); else l.setTextColor(INK_OFF);
        l.setDuplicateParentStateEnabled(true);
        r.addView(l, new LinearLayout.LayoutParams(px(c, 260), ViewGroup.LayoutParams.WRAP_CONTENT));
        if (icon == 0) {
            r.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            Chevron ch = new Chevron(c);
            ch.setDuplicateParentStateEnabled(true);
            if (!enabled) ch.setAlpha(0.5f);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(px(c, 16), px(c, 28));
            cp.setMarginEnd(px(c, 120));
            r.addView(ch, cp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(c, 152));
        lp.bottomMargin = px(c, 2);
        r.setLayoutParams(lp);
        return r;
    }

    /**
     * A read-only line of the status page in VAVA's row shell (#333333, 76dp high at least, 1dp gap, text 14sp
     * #CCCCCC starting 30dp in): the label in VAVA's 130dp label column, the value right-aligned where VAVA shows a
     * row's value. Not focusable. Returns the value view.
     */
    static TextView infoRow(LinearLayout list, int label) {
        Context c = list.getContext();
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackgroundColor(PANEL);
        r.setMinimumHeight(px(c, 152));
        r.setPaddingRelative(px(c, 60), px(c, 20), px(c, 60), px(c, 20));
        TextView l = new TextView(c);
        l.setText(label);
        l.setTextColor(INK);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px(c, 2);
        list.addView(r, lp);
        return v;
    }

    /**
     * VAVA's description box (description_text + RightBaseFragment.showPopWindow): left of the panel with a 40dp gap,
     * 250dp wide, #353638 with 5dp corners, text 13sp #CCCCCC with 15dp / 18dp margins, the #4C4D4F side tab
     * (7x33dp, rounded left corners) at its right end. Its top is the focused row's top on screen (the row is scaled
     * by then); it hides when the focus moves and shows again 200 ms later.
     */
    static final class Description {
        private static final long SHOW_DELAY_MS = 200;      // RightBaseFragment.whetherShowDescription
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
                if (root.getHeight() > 0 && top + h > root.getHeight()) top = root.getHeight() - h;
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
                lp.topMargin = Math.max(0, top);
                box.setLayoutParams(lp);
                box.setVisibility(View.VISIBLE);
            }
        };

        Description(FrameLayout root) {
            this.root = root;
            Context c = root.getContext();
            box = new FrameLayout(c);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(DES_BG);
            bg.setCornerRadius(fx(c, 10));
            box.setBackground(bg);
            text = new TextView(c);
            text.setTextColor(INK);
            text(text, 26);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.START);
            tp.setMargins(px(c, 30), px(c, 36), px(c, 30), px(c, 36));
            box.addView(text, tp);
            View side = new View(c);
            GradientDrawable sb = new GradientDrawable();
            sb.setColor(DES_SIDE);
            float r = fx(c, 20);
            sb.setCornerRadii(new float[] {r, r, 0, 0, 0, 0, r, r});
            side.setBackground(sb);
            box.addView(side, new FrameLayout.LayoutParams(px(c, 14), px(c, 66), Gravity.CENTER_VERTICAL | Gravity.END));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(c, 500), ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            lp.rightMargin = px(c, 680 + 80);
            box.setVisibility(View.INVISIBLE);
            root.addView(box, lp);
        }

        /** The row {@code row} got the focus: hide, set {@code res}, show after VAVA's 200 ms if still focused. */
        void focus(View row, int res) {
            box.setVisibility(View.INVISIBLE);
            box.removeCallbacks(show);
            text.setText(res);
            pending = row;
            box.postDelayed(show, SHOW_DELAY_MS);
        }

        /** The focus left the rows (VAVA: the box goes invisible). */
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

    /** VAVA's forward chevron (ic_setting_forward 8x14dp, #CDCDCD at 80%; focused ic_setting_forward_selected, #F0F0F0 and bolder). */
    private static final class Chevron extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Chevron(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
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
            float w = getWidth(), h = getHeight();
            float sw = fx(getContext(), on ? 3.5f : 2f), m = sw / 2;
            paint.setStrokeWidth(sw);
            paint.setColor(on ? INK_ON : 0xCCCDCDCD);
            path.reset();
            path.moveTo(m, m);
            path.lineTo(w - m, h / 2);
            path.lineTo(m, h - m);
            cv.drawPath(path, paint);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Bottom bar (VAVA bottom_base: 90dp at the bottom with 10dp transparent on top, then a #333333 list 80dp high;
    // bottom_child_item tiles: equal width = widest label + 2 x 60dp (labels over 10 characters, else 2 x 100dp),
    // the label 14sp #CCCCCC centred, the check mark 13dp left of it with 5dp gap; focused: VAVA's gradient with
    // rounded top corners and scaleY 1.16). The bar scrolls when the tiles are wider than the screen, like VAVA's.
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
            view = new FrameLayout(c);
            view.setFocusable(true);
            view.setClickable(true);
            float r = fx(c, 8);
            view.setBackground(focusBg(new float[] {r, r, r, r, 0, 0, 0, 0}));
            view.setStateListAnimator(focusScale(view, 1f, 1.16f, 0f));
            label = new TextView(c);
            label.setText(text);
            label.setTextColor(INK);
            text(label, 28);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.CENTER_VERTICAL);
            lp.leftMargin = labelStart;
            view.addView(label, lp);
            check = new Check(c);
            check.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(px(c, 26), px(c, 26), Gravity.START | Gravity.CENTER_VERTICAL);
            cp.leftMargin = labelStart - px(c, 10) - px(c, 26);
            view.addView(check, cp);
            view.setLayoutParams(new LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    /** The bar with one tile per label, left to right (BottomOptionAdapter's widths). */
    static Bar bottomBar(Activity a, CharSequence[] labels, Tile[] out) {
        Bar b = new Bar();
        FrameLayout root = root(a);
        FrameLayout bar = new FrameLayout(a);              // y 900-1080: 20 transparent, then the 160 high list
        noClip(bar);
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        scroll.setBackgroundColor(PANEL);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        noClip(scroll);
        b.tiles = new LinearLayout(a);
        b.tiles.setOrientation(LinearLayout.HORIZONTAL);
        noClip(b.tiles);
        scroll.addView(b.tiles, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bar.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(a, 160), Gravity.BOTTOM));
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(a, 180), Gravity.BOTTOM));

        TextView probe = new TextView(a);
        text(probe, 28);
        int[] widths = new int[labels.length];
        int max = 0, longest = 0;
        for (int i = 0; i < labels.length; i++) {
            widths[i] = (int) Math.ceil(probe.getPaint().measureText(labels[i].toString()));
            max = Math.max(max, widths[i]);
            longest = Math.max(longest, labels[i].length());
        }
        int pad = px(a, longest > 10 ? 120 : 200);
        for (int i = 0; i < labels.length; i++) {
            out[i] = new Tile(a, labels[i], max + 2 * pad, pad + (max - widths[i]) / 2);
            b.tiles.addView(out[i].view);
        }
        return b;
    }

    /** VAVA's check mark (ic_signal_white 13dp): a #F0F0F0 disc with the tick cut out. */
    static final class Check extends View {
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        Check(Context c) {
            super(c);
            disc.setColor(INK_ON);
            cut.setStyle(Paint.Style.STROKE);
            cut.setStrokeJoin(Paint.Join.ROUND);
            cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = getWidth() / 60f;           // drawn on a 60 x 60 grid
            int layer = cv.saveLayer(0, 0, getWidth(), getHeight(), null);
            cv.drawCircle(30 * s, 30 * s, 30 * s, disc);
            cut.setStrokeWidth(6.5f * s);
            tick.reset();
            tick.moveTo(7.5f * s, 30.5f * s);
            tick.lineTo(23.5f * s, 45f * s);
            tick.lineTo(56f * s, 15f * s);
            cv.drawPath(tick, cut);
            cv.restoreToCount(layer);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Focus screen (VAVA fragment_electric_focus, 1920x1080): #121212, four corner patterns 169x93dp 30dp from the
    // edges, the centre frame 300x175dp 150dp from the top (1dp #60FFFFFF stroke, 15dp corners, the middle of each
    // side hidden by #121212 bars 150dp / 60dp long), the centre mark 53dp, arrows 13x19dp (left 54dp, right 40dp
    // from the frame), and the line 18sp #F0F0F0, 500dp wide, 50dp under the frame.
    // ---------------------------------------------------------------------------------------------------------

    static final class FocusScreen {
        View left, right;
    }

    static FocusScreen focusScreen(Activity a, CharSequence line) {
        FocusScreen f = new FocusScreen();
        FrameLayout root = root(a);
        root.setBackgroundColor(FOCUS_SCREEN);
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
        text(t, 36);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(a, 1000), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.leftMargin = px(a, 460);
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

    /** A corner pattern (VAVA im_adjust's look): 9 x 5 white squares of 34 px with 4 px gaps, 338 x 186. */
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

    /** The centre frame and mark: corner brackets left by the #121212 bars, a faint ring with a fine cross. */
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
            gap.setColor(FOCUS_SCREEN);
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
            cv.drawRect(fx(c, 150), 0, fx(c, 450), sw, gap);              // VAVA [810,300][1110,302]
            cv.drawRect(fx(c, 150), h - sw, fx(c, 450), h, gap);          // VAVA [810,648][1110,650]
            cv.drawRect(0, fx(c, 115), sw, fx(c, 235), gap);              // VAVA [660,415][662,535]
            cv.drawRect(w - sw, fx(c, 115), w, fx(c, 235), gap);          // VAVA [1258,415][1260,535]
            float cx = w / 2, cy = h / 2, rw = fx(c, 4);                    // mark: 106 x 106 at [907,422]
            ring.setStrokeWidth(rw);
            cv.drawCircle(cx, cy, fx(c, 53) - rw / 2, ring);
            float half = fx(c, 15), lw = Math.max(1f, fx(c, 1.5f)) / 2;
            cv.drawRect(cx - half, cy - lw, cx + half, cy + lw, cross);
            cv.drawRect(cx - lw, cy - half, cx + lw, cy + half, cross);
        }
    }

    /** A left or right arrow (VAVA ic_electric_*): a filled triangle with rounded corners, white, #00BDB0 while
     *  its key is held (View.setSelected, as VAVA's selector). */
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
