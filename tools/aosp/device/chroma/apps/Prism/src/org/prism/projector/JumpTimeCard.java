package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.TimeJump;

/**
 * Jump to time: a centred glass card with hh:mm:ss as six digit boxes (the digit-group editor of Prism's
 * {@code NetworkAddressActivity}). Up/Down change the focused digit (wrapping; the tens of minutes and seconds stop
 * at 5), Left/Right move between digits, OK jumps ({@link TimeJump#clamp}), Back closes. It starts at the position.
 */
final class JumpTimeCard {
    interface Done {
        /** {@code ms} already clamped to the film; called once, after the card is gone. */
        void jump(long ms);
    }

    private static final int[] MAX = {9, 9, 5, 9, 5, 9};

    private final FrameLayout root;
    private final LinearLayout card;
    private final Done done;
    private final long durationMs;
    private final int[] digits = new int[6];
    private final Digit[] boxes = new Digit[6];
    private int focus;

    JumpTimeCard(FrameLayout root, long positionMs, long durationMs, Done done) {
        this.root = root;
        this.done = done;
        this.durationMs = durationMs;
        Context c = root.getContext();
        long s = Math.max(0, positionMs) / 1000;
        int h = (int) Math.min(99, s / 3600), m = (int) (s / 60 % 60), sec = (int) (s % 60);
        digits[0] = h / 10;
        digits[1] = h % 10;
        digits[2] = m / 10;
        digits[3] = m % 10;
        digits[4] = sec / 10;
        digits[5] = sec % 10;

        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Ui.px(c, 64), Ui.px(c, 44), Ui.px(c, 64), Ui.px(c, 48));
        MediaUi.glass(card, 36);
        Ui.noClip(card);
        TextView t = MediaUi.label(c, c.getText(R.string.media_jump_time), 34, 600, Ui.INK_ON);
        card.addView(t);
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.noClip(row);
        for (int i = 0; i < 6; i++) {
            if (i > 0 && i % 2 == 0) {
                TextView colon = MediaUi.label(c, ":", 48, 500, Ui.INK_ON);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                cp.setMargins(Ui.px(c, 10), 0, Ui.px(c, 10), 0);
                row.addView(colon, cp);
            }
            boxes[i] = new Digit(c, i);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Ui.px(c, 92), Ui.px(c, 150));
            bp.setMargins(Ui.px(c, 8), 0, Ui.px(c, 8), 0);
            row.addView(boxes[i], bp);
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.px(c, 24);
        card.addView(row, rp);
        root.addView(card, MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        focus = 0;
        boxes[0].invalidate();
    }

    long valueMs() {
        return TimeJump.toMs(digits[0] * 10 + digits[1], digits[2] * 10 + digits[3], digits[4] * 10 + digits[5]);
    }

    void close() {
        root.removeView(card);
    }

    /** All keys while the card is up; false only for keys it leaves to the player (volume, media keys). */
    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int d = digits[focus] + (code == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                    if (d > MAX[focus]) d = 0;
                    if (d < 0) d = MAX[focus];
                    digits[focus] = d;
                }
                boxes[focus].held = down ? (code == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1) : 0;
                boxes[focus].invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    int to = focus + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    if (to < 0 || to > 5) {
                        MediaUi.shake(card);
                    } else {
                        int from = focus;
                        focus = to;
                        boxes[from].invalidate();
                        boxes[to].invalidate();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0) {
                    long ms = TimeJump.clamp(valueMs(), durationMs);
                    close();
                    done.jump(ms);
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
                if (down && e.getRepeatCount() == 0) {
                    close();
                    done.jump(-1);
                }
                return true;
            default:
                if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                    if (down) {
                        digits[focus] = Math.min(MAX[focus], code - KeyEvent.KEYCODE_0);
                        boxes[focus].invalidate();
                        if (focus < 5) {
                            focus++;
                            boxes[focus - 1].invalidate();
                            boxes[focus].invalidate();
                        }
                    }
                    return true;
                }
                return false;
        }
    }

    /** One digit box (as NetworkAddressActivity's): brighter glass with the white ring and arrows while focused. */
    private final class Digit extends View {
        private final int i;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Path tri = new Path();
        int held;

        Digit(Context c, int i) {
            super(c);
            this.i = i;
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Ui.font(c, 600));
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0) return;
            Context c = getContext();
            float band = Ui.px(c, 22);
            boolean f = focus == i;
            box.set(0, band, w, h - band);
            float r = Ui.px(c, 20);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(f ? Ui.FILL_ON : Ui.DES_BG);
            cv.drawRoundRect(box, r, r, paint);
            if (f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Ui.px(c, 3));
                paint.setColor(0xFFFFFFFF);
                cv.drawRoundRect(box, r, r, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            paint.setColor(f ? Ui.INK_ON : Ui.INK);
            paint.setTextSize(Ui.px(c, f ? 52 : 46));
            Paint.FontMetrics fm = paint.getFontMetrics();
            cv.drawText(String.valueOf(digits[i]), w / 2f, box.centerY() - (fm.ascent + fm.descent) / 2f, paint);
            if (!f) return;
            float tw = Ui.px(c, 24), th = Ui.px(c, 14), gap = (band - th) / 2f;
            paint.setColor(held > 0 ? Ui.ARROW_ON : Ui.INK_ON);
            tri.reset();
            tri.moveTo(w / 2f, gap);
            tri.lineTo(w / 2f + tw / 2f, gap + th);
            tri.lineTo(w / 2f - tw / 2f, gap + th);
            tri.close();
            cv.drawPath(tri, paint);
            paint.setColor(held < 0 ? Ui.ARROW_ON : Ui.INK_ON);
            tri.reset();
            tri.moveTo(w / 2f, h - gap);
            tri.lineTo(w / 2f + tw / 2f, h - gap - th);
            tri.lineTo(w / 2f - tw / 2f, h - gap - th);
            tri.close();
            cv.drawPath(tri, paint);
        }
    }
}
