package org.prism.projector;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Image menu's own pieces in Prism's dark glass look, drawn by our code (sizes in 1080p pixels, scaled by
 * {@link Ui#px}): the value text of a row, the switch, the slider bar at the bottom (a floating glass bar with the
 * parameter icon on its chip, the name, the slider and the value), the parameter icons (our own drawings) and the
 * reset confirmation (a small centre card). The shared pieces (side panel, rows, description box, bottom bar) come
 * from {@link Ui}.
 */
final class ImageUi {
    private ImageUi() {}

    private static ColorStateList rowInk() {
        return Ui.valueInk();
    }

    /** A full-screen transparent root (as Ui's, for the screens Ui has no builder for). */
    static FrameLayout root(Activity a) {
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        FrameLayout r = new FrameLayout(a);
        r.setBackgroundColor(Color.TRANSPARENT);
        r.setClipChildren(false);
        a.setContentView(r, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return r;
    }

    /** A row's value (secondary ink, primary while the row is focused), just before the chevron. */
    static TextView addValue(LinearLayout row, CharSequence value) {
        Context c = row.getContext();
        TextView v = new TextView(c);
        v.setText(value);
        Ui.text(v, 28);
        v.setTextColor(rowInk());
        v.setSingleLine(true);
        v.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Ui.px(c, 4));
        row.addView(v, row.getChildCount() - 1, lp);
        return v;
    }

    /** A row without the chevron (Reset): the chevron keeps its place, unseen. */
    static void hideChevron(LinearLayout row) {
        row.getChildAt(row.getChildCount() - 1).setVisibility(View.INVISIBLE);
    }

    /** Replaces the chevron by the switch (78 x 46 at the row's right end). */
    static SwitchView addSwitch(LinearLayout row, boolean open) {
        Context c = row.getContext();
        row.removeViewAt(row.getChildCount() - 1);
        SwitchView s = new SwitchView(c, open);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(c, 78), Ui.px(c, 46));
        lp.setMarginStart(Ui.px(c, 12));
        row.addView(s, lp);
        return s;
    }

    /** The switch (iOS style, {@link Ui#drawSwitch}); 200 ms slide. */
    static final class SwitchView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean open;
        private float pos;              // 0 closed .. 1 open
        private ValueAnimator anim;

        SwitchView(Context c, boolean open) {
            super(c);
            this.open = open;
            pos = open ? 1 : 0;
        }

        boolean isOpen() {
            return open;
        }

        boolean animating() {
            return anim != null && anim.isRunning();
        }

        /** Slides to {@code to} in 200 ms, then runs {@code end} (VAVA calls its listener when the slide ends). */
        void slide(boolean to, Runnable end) {
            open = to;
            anim = ValueAnimator.ofFloat(pos, to ? 1 : 0).setDuration(200);
            anim.addUpdateListener(a -> {
                pos = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (end != null) end.run();
                }
            });
            anim.start();
        }

        void set(boolean to) {
            if (anim != null) anim.cancel();
            open = to;
            pos = to ? 1 : 0;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Ui.drawSwitch(cv, p, rect, getWidth(), getHeight(), pos);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Slider bar: a floating glass bar at the bottom (48 from the edges, rounded 36, 150 high): the parameter icon
    // on a blue chip, a hair line, then centred: the name, the slider (1250 wide) and the value
    // ---------------------------------------------------------------------------------------------------------

    static final class Slider {
        Icon icon;
        TextView name;
        Track track;
        TextView value;
    }

    static Slider slider(Activity a) {
        Slider s = new Slider();
        FrameLayout root = root(a);
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Ui.glass(bar, 36);
        s.icon = new Icon(a);
        s.icon.setBackground(Ui.chip(a, Ui.BLUE, 18));
        int ipad = Ui.px(a, 12);
        s.icon.setPadding(ipad, ipad, ipad, ipad);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(a, 66), Ui.px(a, 66));
        ip.setMarginStart(Ui.px(a, 36));
        ip.setMarginEnd(Ui.px(a, 32));
        bar.addView(s.icon, ip);
        View line = new View(a);
        line.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(1, Ui.px(a, 2)), Ui.px(a, 70));
        lp.setMarginEnd(Ui.px(a, 32));
        bar.addView(line, lp);
        LinearLayout centre = new LinearLayout(a);
        centre.setOrientation(LinearLayout.HORIZONTAL);
        centre.setGravity(Gravity.CENTER);
        s.name = new TextView(a);
        s.name.setTextColor(Ui.INK_ON);
        Ui.text(s.name, 30, 500);
        centre.addView(s.name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        s.track = new Track(a);
        s.track.setFocusable(true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Ui.px(a, 1180), Ui.px(a, 60));
        tp.setMarginStart(Ui.px(a, 30));
        tp.setMarginEnd(Ui.px(a, 30));
        centre.addView(s.track, tp);
        s.value = new TextView(a);
        s.value.setTextColor(Ui.INK_DIM);
        Ui.text(s.value, 30, 500);
        s.value.setSingleLine(true);
        s.value.setGravity(Gravity.END);
        centre.addView(s.value, new LinearLayout.LayoutParams(Ui.px(a, 74), ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.addView(centre, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(a, 150), Gravity.BOTTOM);
        int g = Ui.px(a, Ui.EDGE_GAP);
        bp.setMargins(g, g, g, g);
        root.addView(bar, bp);
        return s;
    }

    /** The slider ({@link Ui#drawSlider}): 40 padding each side, a 10 high pill track, the white fill and knob. */
    static final class Track extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int max = 100, progress;

        Track(Context c) {
            super(c);
        }

        void set(int max, int progress) {
            this.max = Math.max(1, max);
            this.progress = progress;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Context c = getContext();
            float pad = Ui.px(c, 40), w = getWidth(), cy = getHeight() / 2f;
            Ui.drawSlider(cv, p, rect, pad, w - pad, cy, progress / (float) max, Ui.fx(c, 10), Ui.fx(c, 22), true);
        }
    }

    /** The parameter icons, drawn on a 100 x 100 grid in white inside the padding (the page shown is the selected one). */
    static final class Icon extends View {
        static final int BRIGHTNESS = 0, CONTRAST = 1, CHROMA = 2, HUE = 3, DEFINITION = 4, RED = 5, GREEN = 6, BLUE = 7;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private int kind;

        Icon(Context c) {
            super(c);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(int kind) {
            this.kind = kind;
            if (getBackground() != null) setBackground(Ui.chip(getContext(), kind >= RED ? Ui.GREY : Ui.BLUE, 18));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth() - getPaddingLeft() - getPaddingRight(),
                    getHeight() - getPaddingTop() - getPaddingBottom()) / 100f;
            cv.save();
            cv.translate(getPaddingLeft(), getPaddingTop());
            cv.scale(s, s);
            p.setColor(Ui.INK_ON);
            p.setStrokeWidth(6);
            switch (kind) {
                case BRIGHTNESS:
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(50, 50, 24, p);
                    p.setStyle(Paint.Style.STROKE);
                    for (int i = 0; i < 8; i++) {
                        double t = Math.PI * i / 4;
                        cv.drawLine(50 + 34 * (float) Math.cos(t), 50 + 34 * (float) Math.sin(t),
                                50 + 44 * (float) Math.cos(t), 50 + 44 * (float) Math.sin(t), p);
                    }
                    break;
                case CONTRAST:
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(50, 50, 42, p);
                    cv.drawLine(50, 8, 50, 92, p);
                    path.reset();
                    path.addCircle(50, 50, 42, Path.Direction.CW);
                    cv.save();
                    cv.clipPath(path);
                    for (int y = 30; y <= 100; y += 18) cv.drawLine(8, y, 50, y - 26, p);
                    cv.restore();
                    break;
                case CHROMA:
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(50, 50, 44, p);
                    cv.drawCircle(50, 50, 34, p);
                    cv.drawCircle(50, 50, 14, p);
                    for (int deg : new int[] {90, 210, 330}) {
                        double t = Math.toRadians(deg);
                        cv.drawLine(50 + 14 * (float) Math.cos(t), 50 + 14 * (float) Math.sin(t),
                                50 + 34 * (float) Math.cos(t), 50 + 34 * (float) Math.sin(t), p);
                    }
                    break;
                case HUE:
                    path.reset();
                    path.moveTo(50, 6);
                    path.cubicTo(66, 26, 84, 44, 84, 62);
                    path.cubicTo(84, 82, 68, 96, 50, 96);
                    path.cubicTo(32, 96, 16, 82, 16, 62);
                    path.cubicTo(16, 44, 34, 26, 50, 6);
                    path.close();
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawPath(path, p);
                    cv.save();
                    cv.clipPath(path);
                    p.setStyle(Paint.Style.FILL);
                    Path wave = new Path();
                    wave.moveTo(10, 62);
                    wave.cubicTo(30, 52, 50, 70, 90, 56);
                    wave.lineTo(90, 100);
                    wave.lineTo(10, 100);
                    wave.close();
                    cv.drawPath(wave, p);
                    cv.restore();
                    break;
                case DEFINITION:
                    p.setStyle(Paint.Style.STROKE);
                    path.reset();
                    path.moveTo(50, 8);
                    path.lineTo(92, 90);
                    path.lineTo(8, 90);
                    path.close();
                    cv.drawPath(path, p);
                    cv.drawLine(50, 8, 50, 90, p);
                    break;
                default:            // red / green / blue gain: a plain disc in its colour, white edge
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(kind == RED ? 0xFFFF3B30 : kind == GREEN ? 0xFF34C759 : 0xFF0A84FF);
                    cv.drawCircle(50, 50, 46, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(0xFFFFFFFF);
                    cv.drawCircle(50, 50, 46, p);
                    break;
            }
            cv.restore();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Reset confirmation: a small glass card in the centre (720 wide, rounded 48): the question, then the two
    // buttons one under the other (Reset first). A button is a pill: white 10 % at rest, the white pill with dark
    // text while focused.
    // ---------------------------------------------------------------------------------------------------------

    static final class Confirm {
        FrameLayout view;
        FrameLayout ok, cancel;
    }

    static Confirm confirm(FrameLayout root, CharSequence tip, CharSequence okText, CharSequence cancelText) {
        Context c = root.getContext();
        Confirm f = new Confirm();
        f.view = new FrameLayout(c);
        f.view.setClickable(true);
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(card, 48);
        card.setElevation(Ui.px(c, 20));
        int pad = Ui.px(c, 56);
        card.setPadding(pad, pad, pad, Ui.px(c, 44));
        Ui.noClip(card);        // the focused button grows 5 %, past the padding: it must not be cut there
        TextView t = new TextView(c);
        t.setText(tip);
        t.setTextColor(Ui.INK_ON);
        Ui.text(t, 30, 500);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(Ui.px(c, 6), 1f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.bottomMargin = Ui.px(c, 40);
        card.addView(t, tp);
        f.ok = item(card, okText);
        f.cancel = item(card, cancelText);
        f.view.addView(card, new FrameLayout.LayoutParams(Ui.px(c, 720), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(f.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return f;
    }

    private static FrameLayout item(LinearLayout parent, CharSequence text) {
        Context c = parent.getContext();
        FrameLayout box = new FrameLayout(c);
        box.setFocusable(true);
        box.setClickable(true);
        box.setBackground(Ui.buttonBg(c, Ui.fx(c, 42)));
        box.setStateListAnimator(Ui.focusScale(box, Ui.TILE_SCALE));
        TextView l = new TextView(c);
        l.setText(text);
        l.setTextColor(Ui.buttonInk());
        l.setDuplicateParentStateEnabled(true);
        Ui.text(l, 30, 600);
        box.addView(l, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84));
        p.bottomMargin = Ui.px(c, 14);
        parent.addView(box, p);
        return box;
    }
}
