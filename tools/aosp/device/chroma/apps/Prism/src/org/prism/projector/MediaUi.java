package org.prism.projector;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The pieces every Prism media screen shares (mockups build/prism-media 06, 09, 10; sizes in 1080p px, scaled by
 * {@link Ui#px}): darker glass over a picture, the top line (title and VAVA's Menu hint), the control bar, playlist
 * strip cards, the resume card, a message card with one button, a short toast and the outlined format chip. Glyphs
 * are drawn here; nothing is copied from another APK.
 */
final class MediaUi {
    private MediaUi() {}

    /**
     * Glass over a playing picture without blur: 85 % near-black, rgba(22,22,28,.85). It was the mockup's .62
     * (0x9E16161C) until 2026-12-16, when the user found the text faint over bright video; same tint, radius and edge.
     */
    static final int OVER_GLASS = 0xD916161C;
    /** The tint over the blurred picture where the system blurs: 80 % (Prism's other panels: {@link Ui#GLASS}, 72 %). */
    static final int OVER_GLASS_BLUR = 0xCC121216;
    /** Edge of glass over a picture: white 12 %. */
    static final int OVER_EDGE = 0x1FFFFFFF;
    /** Chip colours (global look rules). */
    static final int CHIP_FOLDER = 0xFF3D8BFF, CHIP_VIDEO = 0xFFFF5A5F, CHIP_IMAGE = 0xFFFFB340,
            CHIP_AUDIO = 0xFFA66CFF, CHIP_DOCUMENT = 0xFF3A3A44, CHIP_APK = 0xFF4CD97B;
    static final int GREY_CHIP = 0xFF4A4A55;
    /** Side margins and bottom gap of the overlays. */
    static final int SIDE = 80, BOTTOM = 56;
    /** Control bar height; the strip's card size. */
    static final int BAR_H = 150, CARD_W = 340, CARD_H = 236, THUMB_H = 160;
    /** Bar bottom while the strip is open (mockup 09). */
    static final int BAR_ABOVE_STRIP = 330;

    // -----------------------------------------------------------------------------------------------------------
    // Basics
    // -----------------------------------------------------------------------------------------------------------

    /** Darker glass over a picture: Prism's blurred glass with a darker tint where the system blurs, else 85 % black. */
    static void glass(View v, int radius) {
        if (Ui.blurAvailable(v.getContext())) {
            Ui.glass(v, radius, OVER_GLASS_BLUR);
            return;
        }
        Context c = v.getContext();
        v.setBackground(Ui.shape(OVER_GLASS, Ui.fx(c, radius), Math.max(1, Math.round(Ui.fx(c, 1.5f))), OVER_EDGE));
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

    /** Digits that do not jump while they count (Inter's tabular figures). */
    static void tabular(TextView t) {
        t.setFontFeatureSettings("'tnum'");
    }

    /** hh:mm:ss, as VAVA's bar and resume toast. */
    static String hms(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    /** The outlined format chip of the bar (e.g. "AC3 5.1"): 20 semibold, 1.5 px white 35 % edge, radius 10. */
    static TextView chip(Context c, CharSequence text) {
        TextView t = label(c, text, 20, 600, 0xFFE5E5EA);
        t.setPadding(Ui.px(c, 14), Ui.px(c, 6), Ui.px(c, 14), Ui.px(c, 6));
        t.setBackground(Ui.shape(Color.TRANSPARENT, Ui.fx(c, 10), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x59FFFFFF));
        return t;
    }

    /** The VAVA shake at the ends of a list (left/right, 300 ms). */
    static void shake(View v) {
        float d = Ui.fx(v.getContext(), 14);
        ObjectAnimator a = ObjectAnimator.ofFloat(v, "translationX", 0, -d, d, -d * 0.6f, d * 0.6f, 0);
        a.setDuration(300);
        a.start();
    }

    /** Media focus look: brighter glass with the white 3 px ring (global look rules); the scale is {@link #FOCUS_SCALE}. */
    static android.graphics.drawable.Drawable focusBg(Context c, float radius) {
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(Ui.FILL_ON, radius, Ui.px(c, 3), 0xFFFFFFFF));
        s.addState(new int[] {}, new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    static final float FOCUS_SCALE = 1.06f;

    static FrameLayout.LayoutParams at(int w, int h, int gravity) {
        return new FrameLayout.LayoutParams(w, h, gravity);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Glyphs (24 x 24 grid, as the mockups' SVGs)
    // -----------------------------------------------------------------------------------------------------------

    static final int G_PLAY = 1, G_PAUSE = 2, G_MENU = 3, G_CLOCK = 4;

    static final class Glyph extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private int kind;
        private int color;

        Glyph(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            this.color = color;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(int k) {
            if (k == kind) return;
            kind = k;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            cv.save();
            cv.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            cv.scale(s, s);
            p.setColor(color);
            p.setStrokeWidth(1.8f);
            path.reset();
            switch (kind) {
                case G_PLAY:
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    path.moveTo(7.5f, 4.5f);
                    path.lineTo(19.5f, 12f);
                    path.lineTo(7.5f, 19.5f);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case G_PAUSE:
                    p.setStyle(Paint.Style.FILL);
                    r.set(6, 4.5f, 10, 19.5f);
                    cv.drawRoundRect(r, 1.2f, 1.2f, p);
                    r.set(14, 4.5f, 18, 19.5f);
                    cv.drawRoundRect(r, 1.2f, 1.2f, p);
                    break;
                case G_MENU:
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawLine(5, 7, 19, 7, p);
                    cv.drawLine(5, 12, 19, 12, p);
                    cv.drawLine(5, 17, 19, 17, p);
                    break;
                case G_CLOCK:
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(12, 13, 8, p);
                    path.moveTo(12, 9);
                    path.lineTo(12, 13);
                    path.lineTo(14.5f, 15.5f);
                    path.moveTo(10, 2.5f);
                    path.lineTo(14, 2.5f);
                    cv.drawPath(path, p);
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Top line: title (34 semibold, shadowed) at the left, VAVA's Menu hint at the right
    // -----------------------------------------------------------------------------------------------------------

    static final class TopLine {
        final LinearLayout view;
        final TextView title;

        TopLine(LinearLayout v, TextView t) {
            view = v;
            title = t;
        }
    }

    /** {@code hint} null: no hint (screens without a Menu). */
    static TopLine topLine(Context c, CharSequence title, CharSequence hint) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = label(c, title, 34, 600, Ui.INK_ON);
        t.setShadowLayer(Ui.fx(c, 12), 0, Ui.fx(c, 2), 0x80000000);
        l.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (hint != null) {
            FrameLayout key = new FrameLayout(c);
            key.setBackground(Ui.shape(Color.TRANSPARENT, Ui.fx(c, 8), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x73FFFFFF));
            key.addView(new Glyph(c, G_MENU, Ui.INK), at(Ui.px(c, 22), Ui.px(c, 22), Gravity.CENTER));
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(Ui.px(c, 48), Ui.px(c, 30));
            kp.leftMargin = Ui.px(c, 40);
            kp.rightMargin = Ui.px(c, 14);
            l.addView(key, kp);
            TextView h = label(c, hint, 22, 400, Ui.INK);
            h.setShadowLayer(Ui.fx(c, 12), 0, Ui.fx(c, 2), 0x80000000);
            l.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return new TopLine(l, t);
    }

    static FrameLayout.LayoutParams topLineParams(Context c) {
        FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 64), Gravity.TOP);
        lp.setMargins(Ui.px(c, SIDE), Ui.px(c, 56), Ui.px(c, SIDE), 0);
        return lp;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Seek bar: 8 px track white 18 %, white fill, 24 px knob with a 6 px white 25 % halo
    // -----------------------------------------------------------------------------------------------------------

    static final class Seek extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;

        Seek(Context c) {
            super(c);
        }

        void set(float f) {
            f = Math.max(0f, Math.min(1f, f));
            if (f == frac) return;
            frac = f;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            Context c = getContext();
            float knob = Ui.fx(c, 12), halo = Ui.fx(c, 6), th = Ui.fx(c, 8);
            float x0 = knob + halo, x1 = getWidth() - knob - halo, cy = getHeight() / 2f;
            float x = x0 + (x1 - x0) * frac;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x2EFFFFFF);
            r.set(x0, cy - th / 2, x1, cy + th / 2);
            cv.drawRoundRect(r, th / 2, th / 2, p);
            p.setColor(Ui.INK_ON);
            r.set(x0, cy - th / 2, x, cy + th / 2);
            cv.drawRoundRect(r, th / 2, th / 2, p);
            p.setColor(0x40FFFFFF);
            cv.drawCircle(x, cy, knob + halo, p);
            p.setColor(0xFFFFFFFF);
            cv.drawCircle(x, cy, knob, p);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Control bar (mockup 06): play/pause chip, position, seek bar, duration, audio chip
    // -----------------------------------------------------------------------------------------------------------

    static final class ControlBar {
        final LinearLayout view;
        final Glyph play;
        final TextView position;
        final Seek seek;
        final TextView duration;
        final TextView chip;
        /** The A-B repeat chip ("A", "A-B"), hidden while A-B repeat is off. */
        final TextView ab;

        ControlBar(Context c) {
            view = new LinearLayout(c);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(Ui.px(c, 44), 0, Ui.px(c, 44), 0);
            glass(view, 32);
            int gap = Ui.px(c, 36);

            FrameLayout disc = new FrameLayout(c);
            disc.setBackground(Ui.shape(0xF2FFFFFF, Ui.fx(c, 42), 0, 0));
            play = new Glyph(c, G_PAUSE, Ui.INK_DARK);
            disc.addView(play, at(Ui.px(c, 38), Ui.px(c, 38), Gravity.CENTER));
            view.addView(disc, new LinearLayout.LayoutParams(Ui.px(c, 84), Ui.px(c, 84)));

            position = label(c, hms(0), 28, 400, Ui.INK_ON);
            tabular(position);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            pp.leftMargin = gap;
            view.addView(position, pp);

            seek = new Seek(c);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, Ui.px(c, 40), 1f);
            sp.leftMargin = gap - Ui.px(c, 18);
            sp.rightMargin = gap - Ui.px(c, 18);
            view.addView(seek, sp);

            duration = label(c, hms(0), 28, 400, Ui.INK_DIM);
            tabular(duration);
            view.addView(duration, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            ab = MediaUi.chip(c, "");
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ap.leftMargin = gap;
            view.addView(ab, ap);
            ab.setVisibility(View.GONE);

            chip = MediaUi.chip(c, "");
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.leftMargin = gap;
            view.addView(chip, cp);
            chip.setVisibility(View.GONE);
        }

        void setPlaying(boolean playing) {
            play.set(playing ? G_PAUSE : G_PLAY);
        }

        /** durationMs <= 0 (live or unknown): the seek bar and the duration are hidden. */
        void setTimes(long posMs, long durationMs) {
            position.setText(hms(posMs));
            boolean known = durationMs > 0;
            seek.setVisibility(known ? View.VISIBLE : View.INVISIBLE);
            duration.setVisibility(known ? View.VISIBLE : View.INVISIBLE);
            if (known) {
                duration.setText(hms(durationMs));
                seek.set(posMs / (float) durationMs);
            }
        }

        void setAb(CharSequence s) {
            ab.setText(s);
            ab.setVisibility(s == null || s.length() == 0 ? View.GONE : View.VISIBLE);
        }

        void setChip(CharSequence s) {
            chip.setText(s);
            chip.setVisibility(s == null || s.length() == 0 ? View.GONE : View.VISIBLE);
        }

        FrameLayout.LayoutParams params(Context c, int bottom) {
            FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, BAR_H), Gravity.BOTTOM);
            lp.setMargins(Ui.px(c, SIDE), 0, Ui.px(c, SIDE), Ui.px(c, bottom));
            return lp;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Strip card (mockup 09): glass tile 340 x 236 with the thumbnail (160 high, radius 18) and the name (22)
    // -----------------------------------------------------------------------------------------------------------

    static final class Card {
        final FrameLayout view;
        final ImageView thumb;
        final View playing;

        Card(FrameLayout v, ImageView t, View p) {
            view = v;
            thumb = t;
            playing = p;
        }
    }

    static Card stripCard(Context c, CharSequence name) {
        FrameLayout tile = HomeUi.tile(c, CARD_W, CARD_H);
        int pad = Ui.px(c, 12);
        final float tr = Ui.fx(c, 18);
        ImageView thumb = new ImageView(c);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ph = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xFF2B2B40, 0xFF5B4A7A});
        ph.setCornerRadius(tr);
        thumb.setBackground(ph);
        thumb.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), tr);
            }
        });
        thumb.setClipToOutline(true);
        FrameLayout.LayoutParams tp = at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, THUMB_H), Gravity.TOP);
        tp.setMargins(pad, pad, pad, 0);
        tile.addView(thumb, tp);

        // the "playing" badge: the play glyph on dark glass (no text: VAVA's strip has none)
        FrameLayout badge = new FrameLayout(c);
        badge.setBackground(Ui.shape(0x8C000000, Ui.fx(c, 10), 0, 0));
        badge.addView(new Glyph(c, G_PLAY, Ui.INK_ON), at(Ui.px(c, 18), Ui.px(c, 18), Gravity.CENTER));
        FrameLayout.LayoutParams bp = at(Ui.px(c, 44), Ui.px(c, 32), Gravity.TOP | Gravity.START);
        bp.setMargins(pad + Ui.px(c, 14), pad + Ui.px(c, 14), 0, 0);
        tile.addView(badge, bp);
        badge.setVisibility(View.GONE);

        TextView n = label(c, name, 22, 400, Ui.INK_ON);
        FrameLayout.LayoutParams np = at(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        np.setMargins(pad + Ui.px(c, 6), pad + Ui.px(c, THUMB_H + 14), pad + Ui.px(c, 6), 0);
        tile.addView(n, np);
        return new Card(tile, thumb, badge);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Cards: resume (mockup 10), message with one button, toast
    // -----------------------------------------------------------------------------------------------------------

    /** The resume card: grey chip with a stopwatch, the line (30 semibold) and the sub-line (26, dim). */
    static LinearLayout resumeCard(Context c, CharSequence line, CharSequence sub) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Ui.px(c, 40), Ui.px(c, 30), Ui.px(c, 40), Ui.px(c, 30));
        glass(l, 32);
        FrameLayout chip = new FrameLayout(c);
        chip.setBackground(Ui.shape(GREY_CHIP, Ui.fx(c, 20), 0, 0));
        chip.addView(new Glyph(c, G_CLOCK, 0xFFFFFFFF), at(Ui.px(c, 34), Ui.px(c, 34), Gravity.CENTER));
        l.addView(chip, new LinearLayout.LayoutParams(Ui.px(c, 64), Ui.px(c, 64)));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView a = label(c, line, 30, 600, Ui.INK_ON);
        texts.addView(a);
        TextView b = label(c, sub, 26, 500, Ui.INK_DIM);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(c, 8);
        texts.addView(b, bp);
        // the text column gets its exact width: left to wrap_content it was measured to the shorter line's width
        // on the projector, and the first line came out cut
        int w = (int) Math.ceil(Math.max(a.getPaint().measureText(line.toString()),
                b.getPaint().measureText(sub.toString()))) + Ui.px(c, 2);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = Ui.px(c, 28);
        l.addView(texts, tp);
        return l;
    }

    static FrameLayout.LayoutParams resumeParams(Context c) {
        FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        lp.setMargins(Ui.px(c, SIDE), 0, 0, Ui.px(c, 240));
        return lp;
    }

    /** A centred glass card: the text (30, centred) and one pill button (the white pill while focused). */
    static final class Message {
        final LinearLayout view;
        final TextView button;

        Message(LinearLayout v, TextView b) {
            view = v;
            button = b;
        }
    }

    static Message messageCard(Context c, CharSequence text, CharSequence button) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(Ui.px(c, 56), Ui.px(c, 48), Ui.px(c, 56), Ui.px(c, 44));
        glass(l, 36);
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(Ui.INK_ON);
        Ui.text(t, 30, 600);
        t.setGravity(Gravity.CENTER);
        t.setMaxWidth(Ui.px(c, 820));
        l.addView(t);
        TextView b = label(c, button, 27, 600, 0);
        b.setTextColor(Ui.buttonInk());
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setBackground(Ui.buttonBg(c, Ui.fx(c, 36)));
        b.setPadding(Ui.px(c, 44), 0, Ui.px(c, 44), 0);
        b.setMinWidth(Ui.px(c, 190));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 72));
        bp.topMargin = Ui.px(c, 36);
        l.addView(b, bp);
        return new Message(l, b);
    }

    /**
     * The toast on screen now: a new toast on the same screen replaces it (they never stack). Weak, so a closed
     * screen is never held by it; another screen's toast is left alone. Main thread only.
     */
    private static java.lang.ref.WeakReference<TextView> lastToast;

    /** A short glass toast centred above the bar; removed after {@code ms}; it replaces the one showing. */
    static TextView toast(FrameLayout root, CharSequence text, long ms) {
        Context c = root.getContext();
        TextView prev = lastToast == null ? null : lastToast.get();
        if (prev != null && prev.getParent() == root) root.removeView(prev);
        TextView t = label(c, text, 26, 500, Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.px(c, 36), Ui.px(c, 20), Ui.px(c, 36), Ui.px(c, 20));
        glass(t, 28);
        FrameLayout.LayoutParams lp = at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Ui.px(c, 240);
        root.addView(t, lp);
        lastToast = new java.lang.ref.WeakReference<>(t);
        t.postDelayed(() -> {
            root.removeView(t);
            if (lastToast != null && lastToast.get() == t) lastToast = null;
        }, ms);
        return t;
    }
}
