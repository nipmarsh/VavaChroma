package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.AboutDiskInfo;

/**
 * The pieces only About's screens use, in Prism's dark glass look: the near-black full-screen page of the help, name,
 * update and disclaimer pages, the focus drawable of their buttons and list items (brighter glass with the white
 * ring), the two description glass cards of Device Info and Diskinfo, and our own drawing of the disk graphic (VAVA's
 * PNGs are not used). Sizes are {@link Ui}'s 1080p pixels.
 */
final class AboutUi {
    private AboutUi() {}

    /** The full-screen pages (name, update, disclaimer, the help answer side) */
    static final int SCREEN = Ui.SCREEN;
    /** The help page's list side */
    static final int HELP_LIST = 0xFF141418;
    /** The last focused help tab */
    static final int TAB_ON = Ui.BLUE;
    /** The name field's fill and the buttons at rest */
    static final int EDIT_FILL = 0x14FFFFFF;
    static final int BUTTON_OFF = 0x1AFFFFFF;
    /** The disk legend: free, used, system */
    static final int DOT_REMAIN = 0xFF3A3A44, DOT_USED = Ui.BLUE, DOT_SYSTEM = 0xFFFFFFFF;

    /** A transparent-window, full-screen root painted {@code color}: VAVA's fragment pages cover the picture. */
    static FrameLayout screen(Activity a, int color) {
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        FrameLayout r = new FrameLayout(a);
        r.setBackgroundColor(color);
        a.setContentView(r, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return r;
    }

    /** The focus background (brighter glass with the white ring) with {@code radius} px corners; unfocused
     *  {@code off} (0 = nothing). */
    static Drawable focusBg(float radius, int off) {
        android.util.DisplayMetrics m = android.content.res.Resources.getSystem().getDisplayMetrics();
        int ring = Math.max(1, Math.round(2f * Math.max(m.widthPixels, m.heightPixels) / 1920f));
        GradientDrawable on = Ui.shape(Ui.FILL_ON, radius, ring, Ui.RING);
        GradientDrawable no = new GradientDrawable();
        no.setCornerRadius(radius);
        no.setColor(off);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, no);
        return s;
    }

    /** The name field: white 8 % glass, rounded 20, the white ring. */
    static Drawable editBg(Context c) {
        return Ui.shape(EDIT_FILL, Ui.fx(c, 20), Ui.ringWidth(c), Ui.RING);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Description boxes of the side panel (description_device_info / description_disk_info)
    // ---------------------------------------------------------------------------------------------------------

    /** The shared shell of both boxes: a glass card rounded 28, 480 wide, 24 left of the panel. */
    static LinearLayout box(Context c) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.VERTICAL);
        Ui.glass(b, 28);
        b.setVisibility(View.INVISIBLE);
        return b;
    }

    /** One 26 px secondary-ink line of a box, 30 px from its left edge. */
    static TextView boxLine(Context c, LinearLayout box, int topMargin, int bottomMargin) {
        TextView t = new TextView(c);
        t.setTextColor(Ui.INK);
        Ui.text(t, 26);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.px(c, 30), topMargin, 0, bottomMargin);
        box.addView(t, lp);
        return t;
    }

    /** Puts {@code box} in {@code root}, 480 wide, its right edge 24 left of the floating panel. */
    static FrameLayout.LayoutParams boxParams(Context c) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, 480), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.rightMargin = Ui.px(c, Ui.EDGE_GAP + Ui.PANEL_W + 24);
        return lp;
    }

    /** The device info box's side tab: kept as a view (the screen places it) but empty in the glass look. */
    static View sideTab(Context c) {
        return new View(c);
    }

    /** A legend dot (7dp disc) of the disk box. */
    static View dot(Context c, final int color) {
        return new View(c) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas cv) {
                p.setColor(color);
                cv.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, p);
            }
        };
    }

    // ---------------------------------------------------------------------------------------------------------
    // Disk graphic (VAVA's SectorView over ic_disk_info_outside, under ic_disk_info_center)
    // ---------------------------------------------------------------------------------------------------------

    /** The pie of VAVA's SectorView: system wedge white, the used wedge blue right after it; animates like VAVA's. */
    static final class Pie extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final AboutDiskInfo.Frame frame = new AboutDiskInfo.Frame();
        private AboutDiskInfo info;

        Pie(Context c) {
            super(c);
            paint.setStyle(Paint.Style.FILL);
        }

        private final Runnable stepper = new Runnable() {
            @Override
            public void run() {
                if (info == null) return;
                boolean more = info.step(frame);
                invalidate();
                if (more) handler.postDelayed(this, AboutDiskInfo.STEP_MS);
            }
        };

        void setDiskInfo(long system, long used, long free) {
            info = new AboutDiskInfo(system, used, free);
        }

        /** VAVA's startAnim: nothing when there is no system wedge; else from empty. */
        void startAnim() {
            handler.removeCallbacks(stepper);
            if (info == null || !info.animates()) return;
            frame.system = 0f;
            frame.used = 0f;
            handler.post(stepper);
        }

        @Override
        protected void onDetachedFromWindow() {
            handler.removeCallbacks(stepper);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            rect.set(0, 0, getWidth(), getHeight());
            paint.setColor(Color.WHITE);
            cv.drawArc(rect, AboutDiskInfo.START, frame.system, true, paint);
            paint.setColor(DOT_USED);
            float in = Ui.px(getContext(), 10);                     // VAVA's raw 10 px inset
            rect.set(in, in, getWidth() - in, getHeight() - in);
            cv.drawArc(rect, AboutDiskInfo.usedStart(frame.system), frame.used, true, paint);
        }
    }

    /** The disk graphic: a 100dp square with the grey disc (90dp), the pie over it and the dark centre disc on top. */
    static Pie diskGraphic(Context c, FrameLayout holder) {
        View outside = new View(c) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas cv) {
                p.setShader(new LinearGradient(0, 0, getWidth(), getHeight(), 0xFF3A3A44, 0xFF2A2A32, Shader.TileMode.CLAMP));
                cv.drawCircle(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f, p);
            }
        };
        holder.addView(outside, new FrameLayout.LayoutParams(Ui.px(c, 180), Ui.px(c, 180), Gravity.CENTER));
        Pie pie = new Pie(c);
        holder.addView(pie, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View centre = new View(c) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas cv) {
                float w = getWidth(), h = getHeight();
                float r = w * 0.335f, cx = w * 0.46f, cy = h * 0.5f;      // the disc of ic_disk_info_center
                p.setShader(new RadialGradient(cx + w * 0.03f, cy + h * 0.04f, r * 1.35f,
                        new int[] {0x66000000, 0x66000000, 0x00000000}, new float[] {0f, 0.74f, 1f}, Shader.TileMode.CLAMP));
                cv.drawCircle(cx + w * 0.03f, cy + h * 0.04f, r * 1.35f, p);
                p.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, 0xFF1C1C22, 0xFF0A0A0D, Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, r, p);
            }
        };
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.px(c, 89), Ui.px(c, 91), Gravity.TOP | Gravity.START);
        cp.leftMargin = Ui.px(c, 10) + Ui.px(c, 45);              // the 90dp centre layout sits in the middle of the 100dp square
        cp.topMargin = Ui.px(c, 10) + Ui.px(c, 43);
        holder.addView(centre, cp);
        return pie;
    }
}
