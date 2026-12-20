package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import org.prism.projector.core.Lyrics;

/**
 * The music screen's lyrics (mockup 12), drawn in the layout (VAVA used a TYPE_PHONE overlay window): the current
 * line (36 semibold) with the sweep, a bright fill that moves across it in time to the next line, and the next line
 * under it (30, dim). Before the first stamp the first line shows as the next one.
 */
final class LyricsView extends View {
    /** 1080p sizes from mockup 12. */
    private static final int CURRENT = 36, NEXT = 30, GAP = 16;
    /** The swept part of the current line; the part still to come. */
    private static final int SWEPT = 0xFFF5F5F7, TO_COME = 0x8CF5F5F7, NEXT_INK = 0xFF71717A;

    private final TextPaint cur = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint nxt = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private Lyrics lyrics;
    private int index = -2;
    private float sweep;

    LyricsView(Context c) {
        super(c);
        cur.setTypeface(Ui.font(c, 600));
        cur.setTextSize(Ui.fx(c, CURRENT));
        nxt.setTypeface(Ui.font(c, 400));
        nxt.setTextSize(Ui.fx(c, NEXT));
        nxt.setColor(NEXT_INK);
    }

    void setLyrics(Lyrics l) {
        if (l == lyrics) return;
        lyrics = l;
        index = -2;
        sweep = 0;
        invalidate();
    }

    /**
     * Moves to the line at {@code posMs}. Returns the new line index when it changed (for the log), else
     * Integer.MIN_VALUE.
     */
    int setPosition(long posMs) {
        if (lyrics == null) return Integer.MIN_VALUE;
        int i = lyrics.indexAt(posMs);
        float s = lyrics.sweep(posMs);
        boolean moved = i != index;
        if (moved || Math.abs(s - sweep) > 0.002f) {
            index = i;
            sweep = s;
            invalidate();
        }
        return moved ? i : Integer.MIN_VALUE;
    }

    /** The text of line i, or "" outside the list. */
    String line(int i) {
        if (lyrics == null || i < 0 || i >= lyrics.lines().size()) return "";
        return lyrics.lines().get(i).text;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        Paint.FontMetrics a = cur.getFontMetrics(), b = nxt.getFontMetrics();
        int h = (int) Math.ceil((a.descent - a.ascent) + Ui.fx(getContext(), GAP) + (b.descent - b.ascent));
        setMeasuredDimension(MeasureSpec.getSize(wSpec), h);
    }

    @Override protected void onDraw(Canvas cv) {
        if (lyrics == null) return;
        float w = getWidth();
        Paint.FontMetrics a = cur.getFontMetrics(), b = nxt.getFontMetrics();
        float y1 = -a.ascent;
        float y2 = (a.descent - a.ascent) + Ui.fx(getContext(), GAP) - b.ascent;
        String now = TextUtils.ellipsize(line(index), cur, w, TextUtils.TruncateAt.END).toString();
        String next = TextUtils.ellipsize(line(index + 1), nxt, w, TextUtils.TruncateAt.END).toString();
        if (!now.isEmpty()) {
            float tw = cur.measureText(now);
            cur.setColor(TO_COME);
            cv.drawText(now, 0, y1, cur);
            if (sweep > 0f || index + 1 >= lyrics.lines().size()) {
                float x = index + 1 >= lyrics.lines().size() ? tw : tw * sweep;
                cv.save();
                cv.clipRect(0, 0, x, getHeight());
                cur.setColor(SWEPT);
                cv.drawText(now, 0, y1, cur);
                cv.restore();
            }
        }
        if (!next.isEmpty()) cv.drawText(next, 0, y2, nxt);
    }
}
