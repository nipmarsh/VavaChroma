package org.prism.projector;

import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

/**
 * The only place that makes a focused button bigger (with {@link Ui#focusScale}, which calls {@link #whole}): a
 * button that grows must never be cut by the boxes around it. Android cuts a child at its box's padding and a box at
 * its own edge unless each is told not to, and every new card had to remember that; here it is done for them.
 * tools/tests/test_prism_no_crop.py refuses a scale set anywhere else in Prism.
 */
final class Grow {
    private Grow() {}

    /** Sets the size of {@code v} now, its boxes told not to cut it. */
    static void set(View v, float sx, float sy) {
        unclip(v);
        v.setScaleX(sx);
        v.setScaleY(sy);
    }

    static void set(View v, float s) {
        set(v, s, s);
    }

    /** The same, eased over {@code ms}. */
    static void ease(View v, float s, int ms) {
        unclip(v);
        v.animate().scaleX(s).scaleY(s).setDuration(ms).start();
    }

    /** {@code v} will grow with its focus: its boxes are told not to cut it, each time it is put on a screen. */
    static void whole(View v) {
        if (v.isAttachedToWindow()) unclip(v);
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View w) {
                unclip(w);
            }

            @Override
            public void onViewDetachedFromWindow(View w) { }
        });
    }

    /**
     * Up from {@code v}, until a box that has to cut: a scroll list, a box cut to its outline, or the box holding a
     * scroll list (the list's rows must not draw outside it).
     */
    private static void unclip(View v) {
        for (ViewParent p = v.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup g = (ViewGroup) p;
            if (g.getId() == android.R.id.content || scrolls(g) || g.getClipToOutline()) return;
            for (int i = 0; i < g.getChildCount(); i++) if (scrolls(g.getChildAt(i))) return;
            Ui.noClip(g);
        }
    }

    private static boolean scrolls(View v) {
        return v instanceof ScrollView || v instanceof HorizontalScrollView;
    }

    /** Logs "cropped button" when the focused {@code v} (or the grown box in it) is cut by a box or the screen. */
    static void check(String screen, View v) {
        View g = v;
        if (v.getScaleX() == 1f && v instanceof ViewGroup) {
            ViewGroup b = (ViewGroup) v;
            for (int i = 0; i < b.getChildCount(); i++) if (b.getChildAt(i).getScaleX() > 1f) g = b.getChildAt(i);
        }
        RectF r = new RectF(0, 0, g.getWidth(), g.getHeight());
        Rect c = new Rect();
        Outline o = new Outline();
        View at = g;
        while (at.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) at.getParent();
            at.getMatrix().mapRect(r);
            r.offset(at.getLeft() - p.getScrollX(), at.getTop() - p.getScrollY());
            if (p.getClipToPadding() && (p.getPaddingLeft() | p.getPaddingTop() | p.getPaddingRight() | p.getPaddingBottom()) != 0) {
                c.set(p.getPaddingLeft(), p.getPaddingTop(), p.getWidth() - p.getPaddingRight(), p.getHeight() - p.getPaddingBottom());
                if (cut(r, c, screen, v, p, "padding")) return;
            }
            if (p.getClipToOutline() && p.getOutlineProvider() != null) {
                o.setEmpty();
                p.getOutlineProvider().getOutline(p, o);
                if (o.getRect(c) && cut(r, c, screen, v, p, "outline")) return;
            }
            boolean top = !(p.getParent() instanceof ViewGroup);
            c.set(0, 0, p.getWidth(), p.getHeight());
            if ((top || ((ViewGroup) p.getParent()).getClipChildren()) && cut(r, c, screen, v, p, top ? "screen" : "edge")) return;
            at = p;
        }
    }

    private static boolean cut(RectF r, Rect c, String screen, View v, View by, String what) {
        if (r.left >= c.left - 1 && r.top >= c.top - 1 && r.right <= c.right + 1 && r.bottom <= c.bottom + 1) return false;
        Log.w(HardwareGuard.TAG, "cropped button " + screen + " " + v.getClass().getSimpleName() + " by the " + what + " of "
                + by.getClass().getSimpleName() + ": " + r.toShortString() + " in " + c.toShortString());
        return true;
    }
}
