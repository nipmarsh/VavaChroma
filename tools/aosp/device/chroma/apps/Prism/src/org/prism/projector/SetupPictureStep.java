package org.prism.projector;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Setup step 4 (mockup 09): Screen Adjustment. Electronic Focus and Keystone Correction open Prism's own screens
 * ({@link FocusActivity}, {@link KeystoneActivity}); Back returns to this page. Nothing here moves the hardware. The
 * focus starts on Next.
 */
final class SetupPictureStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;

    private final SetupActivity host;
    private final FrameLayout page;
    private final View focusTile, keystoneTile, next;
    private boolean first = true;

    SetupPictureStep(SetupActivity host) {
        this.host = host;
        final Context c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        float[][] corners = {{30, 30, 1, 1}, {1920 - 30 - 56, 30, -1, 1}, {30, 1080 - 30 - 56, 1, -1}, {1920 - 30 - 56, 1080 - 30 - 56, -1, -1}};
        for (float[] k : corners) SetupUi.place(c, page, new Corner(c, k[2] > 0, k[3] > 0), (int) k[0], (int) k[1], 56, 56);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_picture_title)), 96, 176, -1, -1);
        SetupUi.place(c, page, SetupUi.sub(c, c.getText(R.string.setup_picture_hint)), 96, 256, -1, -1);
        focusTile = tile(c, R.string.image_focus, true);
        keystoneTile = tile(c, R.string.image_keystone, false);
        focusTile.setOnClickListener(v -> open(FocusActivity.class));
        keystoneTile.setOnClickListener(v -> open(KeystoneActivity.class));
        SetupUi.place(c, page, focusTile, 96, 380, 440, 280);
        SetupUi.place(c, page, keystoneTile, 96 + 440 + 36, 380, 440, 280);
        LinearLayout pills = SetupUi.pills(c, page);
        next = SetupUi.pill(c, c.getText(R.string.setup_next));
        next.setOnClickListener(v -> host.next());
        SetupUi.addPill(c, pills, next);
    }

    private void open(Class<?> screen) {
        Log.i(TAG, "setup picture open " + screen.getSimpleName());
        try {
            host.startActivity(new Intent(host, screen));
        } catch (RuntimeException e) {
            Log.w(TAG, "setup picture: " + screen.getSimpleName() + " not started: " + e);
        }
    }

    private static View tile(Context c, int label, boolean focusIcon) {
        FrameLayout t = HomeUi.tile(c, 440, 280);
        t.setClickable(true);
        int pad = Ui.px(c, 36);
        t.addView(new Icon(c, focusIcon), new FrameLayout.LayoutParams(Ui.px(c, 84), Ui.px(c, 84), Gravity.TOP | Gravity.START));
        ((FrameLayout.LayoutParams) t.getChildAt(0).getLayoutParams()).setMargins(pad, pad, 0, 0);
        TextView l = HomeUi.label(c, c.getText(label), 32, 600, Ui.INK_ON);
        l.setIncludeFontPadding(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
        lp.setMargins(pad, 0, pad, pad);
        t.addView(l, lp);
        return t;
    }

    @Override public View view() { return page; }

    @Override public void shown() {
        if (first) {                         // back from Focus or Keystone: the focus stays where it was
            first = false;
            next.requestFocus();
        }
    }

    @Override public void hidden() { }

    @Override public boolean key(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        View f = page.findFocus();
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (f == next) { focusTile.requestFocus(); return true; }
                return f == focusTile || f == keystoneTile;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (f == focusTile || f == keystoneTile) { next.requestFocus(); return true; }
                return f == next;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (f == keystoneTile) { focusTile.requestFocus(); return true; }
                if (f == next) { keystoneTile.requestFocus(); return true; }
                return f == focusTile;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (f == focusTile) { keystoneTile.requestFocus(); return true; }
                if (f == keystoneTile) { next.requestFocus(); return true; }
                return f == next;
            default: return false;
        }
    }

    /** A corner guide: two 2 px lines, white 35 %, 56 square. */
    private static final class Corner extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean left, top;

        Corner(Context c, boolean left, boolean top) {
            super(c);
            this.left = left;
            this.top = top;
            p.setColor(0x59FFFFFF);
            p.setStrokeWidth(Math.max(1f, Ui.fx(c, 2)));
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), x = left ? 0 : w, y = top ? 0 : h;
            float hw = p.getStrokeWidth() / 2;
            float xe = left ? hw : w - hw, ye = top ? hw : h - hw;
            cv.drawLine(x, ye, left ? w : 0, ye, p);
            cv.drawLine(xe, y, xe, top ? h : 0, p);
        }
    }

    /** The two icons of the tiles, drawn on the mockup's 48 grid: a focus target, and a keystone trapezoid. */
    private static final class Icon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean focus;

        Icon(Context c, boolean focus) {
            super(c);
            this.focus = focus;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 48f;
            p.setStrokeWidth(1.8f * s);
            p.setColor(Ui.INK_ON);
            p.setPathEffect(null);
            if (focus) {
                cv.drawCircle(24 * s, 24 * s, 16 * s, p);
                cv.drawCircle(24 * s, 24 * s, 6 * s, p);
                Path t = new Path();
                t.moveTo(24 * s, 2 * s); t.lineTo(24 * s, 10 * s);
                t.moveTo(24 * s, 38 * s); t.lineTo(24 * s, 46 * s);
                t.moveTo(2 * s, 24 * s); t.lineTo(10 * s, 24 * s);
                t.moveTo(38 * s, 24 * s); t.lineTo(46 * s, 24 * s);
                cv.drawPath(t, p);
            } else {
                Path q = new Path();
                q.moveTo(8 * s, 10 * s); q.lineTo(40 * s, 10 * s); q.lineTo(34 * s, 38 * s); q.lineTo(14 * s, 38 * s); q.close();
                cv.drawPath(q, p);
                p.setColor(Ui.INK_DIM);
                p.setPathEffect(new DashPathEffect(new float[] {3 * s, 3 * s}, 0));
                cv.drawRoundRect(new RectF(12 * s, 10 * s, 36 * s, 38 * s), s, s, p);
            }
        }
    }
}
