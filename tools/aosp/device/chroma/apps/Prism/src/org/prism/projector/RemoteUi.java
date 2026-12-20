package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Pieces of the remote pairing overlay (RemotePairActivity) in Prism's dark glass look: the pairing tip with the Back
 * and Menu keys drawn as small rounded key caps (where AutoPair put its ic_back / ic_menu pictures), and the overlay's
 * buttons (MediaUi's message card button: white 10 %, the white pill while focused).
 */
final class RemoteUi {
    private RemoteUi() {
    }

    static final int KEY_BACK = 1, KEY_MENU = 2;

    /**
     * AutoPair's tip (AutoPairService.showInitTip): part 1, part 2 and part 3 one after the other; the Back key replaces
     * the second-last character of part 1 (the space inside 「 」), the Menu key the last character of part 2 (its "!"),
     * at the same places as AutoPair's CenterImageSpan.
     */
    static CharSequence tip(Context c, int part1, int part2, int part3) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        String one = c.getString(part1), two = c.getString(part2);
        SpannableString s1 = new SpannableString(one), s2 = new SpannableString(two);
        if (one.length() >= 2) {
            s1.setSpan(key(c, KEY_BACK), one.length() - 2, one.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (two.length() >= 1) {
            s2.setSpan(key(c, KEY_MENU), two.length() - 1, two.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        b.append(s1).append(s2).append(c.getString(part3));
        return b;
    }

    /** A key cap as a text span, centred on the line. */
    static ImageSpan key(Context c, int kind) {
        KeyCap k = new KeyCap(c, kind);
        k.setBounds(0, 0, k.getIntrinsicWidth(), k.getIntrinsicHeight());
        return new ImageSpan(k, DynamicDrawableSpan.ALIGN_CENTER);
    }

    /** An overlay button: 27 semibold, 72 high, at least 190 wide (MediaUi.messageCard's button). */
    static TextView button(Context c, CharSequence text) {
        TextView b = MediaUi.label(c, text, 27, 600, 0);
        b.setTextColor(Ui.buttonInk());
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setBackground(Ui.buttonBg(c, Ui.fx(c, 36)));
        b.setPadding(Ui.px(c, 44), 0, Ui.px(c, 44), 0);
        b.setMinWidth(Ui.px(c, 190));
        b.setStateListAnimator(Ui.focusScale(b, MediaUi.FOCUS_SCALE));
        return b;
    }

    static void addButton(Context c, LinearLayout row, TextView b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 72));
        if (row.getChildCount() > 0) lp.leftMargin = Ui.px(c, 20);
        row.addView(b, lp);
    }

    /**
     * A remote key as a rounded key cap: 56 x 40 (1080p px), white 14 % fill, 1.5 white 35 % edge, the key's glyph
     * (24 grid, 2 wide, primary ink) inside; 8 px of space on each side.
     */
    static final class KeyCap extends Drawable {
        private static final int W = 56, H = 40, GAP = 8;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final int kind;
        private final float u;

        KeyCap(Context c, int kind) {
            this.kind = kind;
            this.u = Ui.fx(c, 1);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round((W + 2 * GAP) * u);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(H * u);
        }

        @Override
        public void draw(Canvas cv) {
            android.graphics.Rect b = getBounds();
            float x0 = b.left + GAP * u, y0 = b.top + (b.height() - H * u) / 2f;
            r.set(x0, y0, x0 + W * u, y0 + H * u);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x24FFFFFF);
            cv.drawRoundRect(r, 12 * u, 12 * u, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, 1.5f * u));
            p.setColor(0x59FFFFFF);
            cv.drawRoundRect(r, 12 * u, 12 * u, p);
            // glyph: 24 grid scaled to 26 px, centred in the cap
            float s = 26 * u / 24f;
            cv.save();
            cv.translate(r.centerX() - 12 * s, r.centerY() - 12 * s);
            cv.scale(s, s);
            p.setColor(Ui.INK_ON);
            p.setStrokeWidth(2f);
            path.reset();
            if (kind == KEY_BACK) {         // a return arrow: head at the left, the tail turning down at the right
                path.moveTo(9, 5);
                path.lineTo(4, 10);
                path.lineTo(9, 15);
                path.moveTo(4, 10);
                path.lineTo(15, 10);
                path.arcTo(new RectF(10, 10, 20, 20), -90, 180);
                path.lineTo(11, 20);
                cv.drawPath(path, p);
            } else {                        // three lines, as MediaUi's menu glyph
                cv.drawLine(5, 7, 19, 7, p);
                cv.drawLine(5, 12, 19, 12, p);
                cv.drawLine(5, 17, 19, 17, p);
            }
            cv.restore();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
