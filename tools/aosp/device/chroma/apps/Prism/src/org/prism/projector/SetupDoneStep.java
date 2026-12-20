package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Setup step 7 (mockup 12): the green check, "You're all set" and Continue. */
final class SetupDoneStep implements SetupStep {
    private final FrameLayout page;
    private final View button;

    SetupDoneStep(SetupActivity host) {
        Context c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, new Check(c), 960 - 150, 330 - 60, 300, 300);
        TextView t = HomeUi.label(c, c.getText(R.string.setup_done_title), 64, 700, Ui.INK_ON);
        t.setLetterSpacing(-0.5f / 64f);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.START);
        lp.topMargin = Ui.px(c, 330 + 180 + 44);
        page.addView(t, lp);
        LinearLayout pills = SetupUi.pills(c, page);
        button = SetupUi.pill(c, c.getText(R.string.setup_continue));
        button.setOnClickListener(v -> host.finishToHome());
        SetupUi.addPill(c, pills, button);
    }

    @Override public View view() { return page; }
    @Override public void shown() { button.requestFocus(); }
    @Override public void hidden() { }
    @Override public boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        return k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT
                || k == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    /** The 180 green disc with its glow and the dark check (24 grid: M5 12.5l4.5 4.5L19 7.5, 2.6 stroke, scaled to 96). */
    private static final class Check extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Check(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Ui.fx(getContext(), 1), cx = getWidth() / 2f, cy = getHeight() / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, 140 * s,
                    new int[] {0x304CD97B, 0x304CD97B, 0x164CD97B, 0x064CD97B, 0x004CD97B},
                    new float[] {0f, 90f / 140f, 105f / 140f, 125f / 140f, 1f}, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, 140 * s, p);
            p.setShader(null);
            p.setColor(Ui.GREEN);
            cv.drawCircle(cx, cy, 90 * s, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(2.6f * 4 * s);
            p.setColor(0xFF0A0A0D);
            float k = 4 * s;
            Path q = new Path();
            q.moveTo(cx + (5 - 12) * k, cy + (12.5f - 12) * k);
            q.lineTo(cx + (9.5f - 12) * k, cy + (17 - 12) * k);
            q.lineTo(cx + (19 - 12) * k, cy + (7.5f - 12) * k);
            cv.drawPath(q, p);
        }
    }
}
