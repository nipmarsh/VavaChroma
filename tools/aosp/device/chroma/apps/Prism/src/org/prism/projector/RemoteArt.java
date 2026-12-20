package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/**
 * The remote pictures Prism shares between setup's remote step (SetupRemoteStep, mockups 02 and 03) and the pairing
 * overlay (RemotePairActivity): the three rings, the overlay's remote, the green check badge and its glow. All drawn in
 * code at 1080p design sizes times {@code scale} (setup: 1; setup's remote is the drawable setup_remote_closeup).
 */
final class RemoteArt {
    private RemoteArt() {
    }

    /** The green 72 badge with the dark check (setup: on the remote's top-right corner, (680, 326) of the page). */
    static FrameLayout badge(Context c, float scale) {
        FrameLayout badge = new FrameLayout(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Ui.GREEN);
        badge.setBackground(g);
        int s = Math.round(Ui.fx(c, 40 * scale));
        badge.addView(new Check(c), new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        return badge;
    }

    /** box-shadow 0 0 30px rgba(76,217,123,.5) around the 72 badge, as a radial fade in a 192 box. */
    static final class BadgeGlow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BadgeGlow(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float r = getWidth() / 2f, edge = r * 66f / 96f;
            p.setShader(new RadialGradient(r, r, edge, new int[] {0x804CD97B, 0x804CD97B, 0x004CD97B},
                    new float[] {0f, 36f / 66f, 1f}, Shader.TileMode.CLAMP));
            cv.drawCircle(r, r, edge, p);
        }
    }

    /** The check mark in the badge (24 grid path M5 12.5l4.5 4.5L19 7.5, dark, 3 wide). */
    static final class Check extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Check(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(Ui.INK_DARK);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = getWidth() / 24f;
            p.setStrokeWidth(3f * s);
            path.reset();
            path.moveTo(5 * s, 12.5f * s);
            path.lineTo(9.5f * s, 17 * s);
            path.lineTo(19 * s, 7.5f * s);
            cv.drawPath(path, p);
        }
    }

    /** The three rings alone, centred in their (840 x scale) box: setup's remote step puts its own remote over them. */
    static final class Rings extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float scale;

        Rings(Context c, float scale) {
            super(c);
            this.scale = scale;
        }

        @Override
        protected void onDraw(Canvas cv) {
            RemoteArt.rings(cv, p, getWidth() / 2f, getHeight() / 2f, Ui.fx(getContext(), 1) * scale);
        }
    }

    /** The three rings (520/680/840, white 35 % lines at 55/32/16 % opacity, a purple 6 % centre) around (cx, cy). */
    static void rings(Canvas cv, Paint p, float cx, float cy, float u) {
        int[] d = {520, 680, 840};
        int[] a = {140, 82, 41};       // .55 .32 .16 of 255
        for (int i = 0; i < 3; i++) {
            float rad = d[i] / 2f * u;
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, rad, new int[] {0x0FA66CFF, 0x00A66CFF}, new float[] {0f, 0.7f},
                    Shader.TileMode.CLAMP));
            p.setAlpha(a[i]);
            cv.drawCircle(cx, cy, rad, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2 * u);
            p.setColor(0x59FFFFFF);
            p.setAlpha(Math.round(0x59 * a[i] / 255f));
            cv.drawCircle(cx, cy, rad, p);
        }
    }

    /**
     * The three rings ({@link #rings(Canvas, Paint, float, float, float)}) and the remote (the overlay's picture), drawn
     * centred in an 840 x {@code scale} box. {@link #rings(boolean) rings(false)}: the remote alone.
     */
    static final class Remote extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final float scale;
        private boolean rings = true;

        Remote(Context c, float scale) {
            super(c);
            this.scale = scale;
        }

        void rings(boolean v) {
            if (rings == v) return;
            rings = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float u = Ui.fx(getContext(), 1) * scale;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (rings) RemoteArt.rings(cv, p, cx, cy, u);   // qualified: Remote has its own rings(boolean)
            // the remote: 160 x 440 view box centred
            cv.save();
            cv.translate(cx - 80 * u, cy - 220 * u);
            cv.scale(u, u);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x0FFFFFFF);
            r.set(6, 6, 154, 434);
            cv.drawRoundRect(r, 70, 70, p);
            stroke(cv, 0x8CFFFFFF);
            cv.drawRoundRect(r, 70, 70, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            p.setStrokeCap(Paint.Cap.ROUND);
            stroke(cv, 0xB3FFFFFF);
            cv.drawCircle(80, 62, 11, p);
            cv.drawLine(80, 52, 80, 61, p);
            stroke(cv, 0x73FFFFFF);
            cv.drawCircle(80, 160, 52, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x1FFFFFFF);
            cv.drawCircle(80, 160, 22, p);
            stroke(cv, 0xB3FFFFFF);
            cv.drawCircle(80, 160, 22, p);
            stroke(cv, 0x73FFFFFF);
            cv.drawCircle(46, 250, 13, p);
            cv.drawCircle(114, 250, 13, p);
            cv.drawCircle(80, 292, 13, p);
            r.set(66, 330, 94, 394);
            cv.drawRoundRect(r, 14, 14, p);
            cv.restore();
        }

        private void stroke(Canvas cv, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            p.setColor(color);
        }
    }
}
