package org.prism.projector;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Setup step 6 (mockup 11): Sign in to Alexa. Shown only when something resolves {@code AVS_LOGIN} (the activity skips the
 * step otherwise). Sign in starts it (NEW_TASK); when setup is back on screen, or it could not start, the step moves on to
 * Done. Not now moves on. This page never reads or types anything of the sign-in.
 */
final class SetupAlexaStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;

    private final SetupActivity host;
    private final FrameLayout page;
    private final View notNow, signIn;
    private boolean first = true;

    SetupAlexaStep(SetupActivity host) {
        this.host = host;
        Context c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_alexa_title)), 96, 176, -1, -1);
        SetupUi.place(c, page, new Badge(c), 960 - 210, 600 - 210, 420, 420);
        LinearLayout pills = SetupUi.pills(c, page);
        notNow = SetupUi.pill(c, c.getText(R.string.setup_not_now));
        signIn = SetupUi.pill(c, c.getText(R.string.setup_sign_in));
        notNow.setOnClickListener(v -> host.next());
        signIn.setOnClickListener(v -> signIn());
        SetupUi.addPill(c, pills, notNow);
        SetupUi.addPill(c, pills, signIn);
    }

    private void signIn() {
        if (host.alexaLaunched) return;
        try {
            host.startActivity(new Intent(SetupActivity.AVS_LOGIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            host.alexaLaunched = true;
            Log.i(TAG, "setup alexa sign-in started");
        } catch (RuntimeException e) {
            Log.w(TAG, "setup alexa sign-in not started: " + e);
            host.next();
        }
    }

    @Override public View view() { return page; }

    @Override public void shown() {
        if (host.alexaLaunched) {            // back from the sign-in (finished or left with Back)
            host.alexaLaunched = false;
            Log.i(TAG, "setup alexa sign-in returned");
            host.next();
            return;
        }
        if (first) {
            first = false;
            signIn.requestFocus();
        }
    }

    @Override public void hidden() { }

    @Override public boolean key(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        View f = page.findFocus();
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (f == signIn) { notNow.requestFocus(); return true; }
                return f == notNow;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (f == notNow) { signIn.requestFocus(); return true; }
                return f == signIn;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            default: return false;
        }
    }

    /** The disc (260, white 7 %, 1.5 px white 12 % edge, two faint halos) with five voice bars. */
    private static final class Badge extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Badge(Context c) {
            super(c);
        }

        @Override protected void onDraw(Canvas cv) {
            float u = getWidth() / 420f * 1f, cx = getWidth() / 2f, cy = getHeight() / 2f;
            float s = Ui.fx(getContext(), 1);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x06FFFFFF);
            cv.drawCircle(cx, cy, 190 * s, p);
            p.setColor(0x04FFFFFF);
            cv.drawCircle(cx, cy, 160 * s, p);
            p.setColor(0x12FFFFFF);
            cv.drawCircle(cx, cy, 130 * s, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, 1.5f * s));
            p.setColor(0x1FFFFFFF);
            cv.drawCircle(cx, cy, 130 * s - p.getStrokeWidth() / 2, p);
            p.setStrokeWidth(3.2f * 2f * s);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(Ui.INK_ON);
            float k = 2f * s;                               // 48 grid scaled to 96
            float[][] bars = {{10, 20, 28}, {17, 14, 34}, {24, 9, 39}, {31, 14, 34}, {38, 20, 28}};
            for (float[] b : bars) {
                float x = cx + (b[0] - 24) * k;
                cv.drawLine(x, cy + (b[1] - 24) * k, x, cy + (b[2] - 24) * k, p);
            }
        }
    }
}
