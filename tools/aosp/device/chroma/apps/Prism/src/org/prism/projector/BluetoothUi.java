package org.prism.projector;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.Animation;
import android.view.animation.LinearInterpolator;
import android.view.animation.RotateAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The pieces of VAVA's Bluetooth screens that the shared {@link Ui} does not have, drawn by our own code in Prism's
 * dark glass look (1080p pixels scaled by {@link Ui#px}):
 * <ul>
 * <li>right_child_item's switch (Prism's iOS-style switch at the row's end), its "action" spinner and its signal
 *     check mark;</li>
 * <li>fragment_device_management's tabs and bt_device_item rows;</li>
 * <li>bt_pairing_layout / activity_bt_pairing: the pairing dialog (left a dark translucent part, right a glass panel
 *     with the list of window_confirm_item actions as pills).</li>
 * </ul>
 * Icons are our own vector drawables (res/drawable/bluetooth_*.xml) or Canvas drawings; no VAVA file is used.
 */
final class BluetoothUi {
    private BluetoothUi() {}

    /** wifi_item_bg_selector / window_confirm_item_bg_selector: brighter glass with the white ring when on. */
    static StateListDrawable itemBg(Context c, int state) {
        GradientDrawable on = Ui.shape(Ui.FILL_ON, Ui.fx(c, Ui.ROW_RADIUS), Ui.ringWidth(c), Ui.RING);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {state}, on);
        s.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    /** A full-screen opaque page or a dialog window: not dimmed, the window background transparent. */
    static FrameLayout window(Activity a) {
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        a.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        FrameLayout r = new FrameLayout(a);
        a.setContentView(r, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        return r;
    }

    /** {@link Ui#row} with its forward chevron replaced by {@code end} ({@code w} x {@code h} px at the row's end;
     *  a 70 x 32 switch is drawn 78 x 46); {@code end} null: no end view. */
    static LinearLayout row(Context c, CharSequence label, boolean enabled, View end, int w, int h) {
        LinearLayout r = Ui.row(c, label, enabled);
        r.removeViewAt(r.getChildCount() - 1);          // Ui.row's chevron
        if (end != null) {
            if (end instanceof SwitchView) {
                w = 78;
                h = 46;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(c, w), Ui.px(c, h));
            lp.setMarginStart(Ui.px(c, 12));
            r.addView(end, lp);
        }
        return r;
    }

    // ---------------------------------------------------------------------------------------------------------
    // The switch (Ui.drawSwitch: green pill open, white 16 % closed, white knob). open()/close() animate it in
    // VAVA's 200 ms; the listener fires at the end.
    // ---------------------------------------------------------------------------------------------------------

    static final class SwitchView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private float pos;          // 0 off .. 1 on
        private boolean checked;
        private ValueAnimator anim;

        SwitchView(Context c) {
            super(c);
        }

        boolean isChecked() {
            return checked;
        }

        /** Without animation (VAVA RightAdapter binding setSwitchState). */
        void set(boolean on) {
            if (anim != null) anim.cancel();
            checked = on;
            pos = on ? 1f : 0f;
            invalidate();
        }

        /** VAVA open()/close(): animate, then run {@code done}. */
        void animateTo(boolean on, Runnable done) {
            if (anim != null) anim.cancel();
            checked = on;
            anim = ValueAnimator.ofFloat(pos, on ? 1f : 0f);
            anim.setDuration(org.prism.projector.core.BluetoothSwitchSession.SWITCH_ANIM_MS);
            anim.addUpdateListener(a -> {
                pos = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(android.animation.Animator a) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (!cancelled && done != null) done.run();
                }
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Ui.drawSwitch(cv, paint, track, getWidth(), getHeight(), pos);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // ic_signal_loading: a white ring that fades out around its turn, rotated 800 ms per turn (aim_rotate:
    // endless; anim_rotate_false: 8 turns, then the scan icon hides).
    // ---------------------------------------------------------------------------------------------------------

    static final class Spinner extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();

        Spinner(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            paint.setShader(new SweepGradient(w / 2f, h / 2f, new int[] {0x00F0F0F0, 0xFFF0F0F0}, null));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), sw = w / 9f;
            paint.setStrokeWidth(sw);
            oval.set(sw, sw, w - sw, getHeight() - sw);
            cv.drawArc(oval, 10, 340, false, paint);
        }

        /** Rotate 800 ms per turn; {@code turns} 0 = endless. {@code end} runs after the last turn. */
        void spin(int turns, Runnable end) {
            RotateAnimation r = new RotateAnimation(0, 360, Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f);
            r.setDuration(800);
            r.setInterpolator(new LinearInterpolator());
            r.setRepeatCount(turns <= 0 ? Animation.INFINITE : turns - 1);
            r.setFillAfter(false);
            if (end != null) {
                r.setAnimationListener(new Animation.AnimationListener() {
                    @Override public void onAnimationStart(Animation a) {}
                    @Override public void onAnimationRepeat(Animation a) {}
                    @Override public void onAnimationEnd(Animation a) {
                        end.run();
                    }
                });
            }
            startAnimation(r);
        }
    }

    static ImageView icon(Context c, int res) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return v;
    }

    // ---------------------------------------------------------------------------------------------------------
    // bt_device_item: 120 high with a 6 gap, the glass focus look; device icon 40 px 28 in; name 28 px after it; at
    // the right a 40 px status icon and the status text left of it. Focused (BTCacheAdapter): icon alpha 1, texts
    // primary ink; else alpha 0.6, texts secondary ink.
    // ---------------------------------------------------------------------------------------------------------

    static final class DeviceRow {
        final FrameLayout view;
        final ImageView icon;
        final TextView name;
        final FrameLayout statusIcon;
        final TextView status;

        DeviceRow(Context c) {
            view = new FrameLayout(c);
            view.setFocusable(true);
            view.setClickable(true);
            view.setBackground(itemBg(c, android.R.attr.state_focused));
            LinearLayout line = new LinearLayout(c);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            icon = new ImageView(c);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 40), Ui.px(c, 40));
            ip.setMarginStart(Ui.px(c, 28));
            line.addView(icon, ip);
            name = new TextView(c);
            Ui.text(name, 28);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            np.setMarginStart(Ui.px(c, 30));
            line.addView(name, np);
            status = new TextView(c);
            Ui.text(status, 28);
            status.setSingleLine(true);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.setMarginEnd(Ui.px(c, 30));
            line.addView(status, sp);
            statusIcon = new FrameLayout(c);
            LinearLayout.LayoutParams sip = new LinearLayout.LayoutParams(Ui.px(c, 40), Ui.px(c, 40));
            sip.setMarginEnd(Ui.px(c, 28));
            line.addView(statusIcon, sip);
            view.addView(line, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 120));
            vp.bottomMargin = Ui.px(c, Ui.ROW_GAP);
            view.setLayoutParams(vp);
            focus(false);
        }

        void focus(boolean on) {
            icon.setAlpha(on ? 1f : 0.6f);
            Grow.set(view, on ? Ui.ROW_SCALE : 1f);
            name.setTextColor(on ? Ui.INK_ON : Ui.INK);
            status.setTextColor(on ? Ui.INK_ON : Ui.INK);
        }

        /** The status icon: a drawable, or the spinner when {@code res} is 0. */
        void statusIcon(int res) {
            statusIcon.removeAllViews();
            View v;
            if (res == 0) {
                Spinner s = new Spinner(view.getContext());
                v = s;
                statusIcon.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                s.spin(0, null);
            } else {
                v = icon(view.getContext(), res);
                statusIcon.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // window_confirm_item: a pill 88 high with 28 px side margins: white 10 % with the label in primary ink, the
    // white pill with dark text while focused (label 30 px semibold, centred).
    // ---------------------------------------------------------------------------------------------------------

    static LinearLayout confirmItem(Context c, CharSequence label) {
        LinearLayout item = new LinearLayout(c);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setFocusable(true);
        item.setClickable(true);
        FrameLayout box = new FrameLayout(c);
        box.setBackground(Ui.buttonBg(c, Ui.fx(c, 44)));
        box.setDuplicateParentStateEnabled(true);       // the item has the focus: without it no white pill, dark on dark
        TextView t = new TextView(c);
        t.setText(label);
        Ui.text(t, 30, 600);
        t.setTextColor(Ui.INK_ON);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        box.addView(t, tp);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, Ui.px(c, 88), 1f);
        bp.setMarginStart(Ui.px(c, 28));
        bp.setMarginEnd(Ui.px(c, 28));
        item.addView(box, bp);
        item.setOnFocusChangeListener((v, has) -> {
            t.setTextColor(has ? Ui.INK_DARK : Ui.INK_ON);
            Grow.set(box, has ? Ui.ROW_SCALE : 1f);
        });
        Ui.noClip(item);
        item.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 108)));
        return item;
    }

    /** bt_pairing_layout's pieces. */
    static final class PairingLayout {
        LinearLayout root, left, right, actions;
        ImageView icon;
        TextView title, tip, code;
        android.widget.EditText input;
    }

    /**
     * bt_pairing_layout (and activity_bt_pairing, which adds the input field): left part weight 1, near-black
     * translucent: the 260 px device image 240 in, centred; beside it the title 34 px semibold, the tip 28 px secondary
     * ink, the code 60 px semibold primary ink (the input, 600 px wide, same font, in its place). Right part: a glass
     * panel 500 wide (48 from the edges) with the action list centred.
     */
    static PairingLayout pairingLayout(Context c) {
        PairingLayout p = new PairingLayout();
        p.root = new LinearLayout(c);
        p.root.setOrientation(LinearLayout.HORIZONTAL);
        p.root.setBackgroundColor(0xE60A0A0D);          // behind both parts: no edge between them
        p.left = new LinearLayout(c);
        p.left.setOrientation(LinearLayout.HORIZONTAL);
        p.left.setGravity(Gravity.CENTER_VERTICAL);
        p.icon = new ImageView(c);
        p.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 260), Ui.px(c, 260));
        ip.setMarginStart(Ui.px(c, 240));
        p.left.addView(p.icon, ip);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        p.title = new TextView(c);
        Ui.text(p.title, 34, 600);
        p.title.setTextColor(Ui.INK_ON);
        col.addView(p.title);
        p.tip = new TextView(c);
        Ui.text(p.tip, 28);
        p.tip.setTextColor(Ui.INK);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(c, 30);
        col.addView(p.tip, tp);
        p.code = new TextView(c);
        Ui.text(p.code, 60, 600);
        p.code.setLetterSpacing(0.12f);
        p.code.setTextColor(Ui.INK_ON);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.px(c, 60);
        col.addView(p.code, cp);
        p.input = new android.widget.EditText(c);
        Ui.text(p.input, 60, 600);
        p.input.setTextColor(Ui.INK_ON);
        p.input.setBackground(Ui.shape(0x14FFFFFF, Ui.fx(c, 20), Ui.ringWidth(c), Ui.RING));
        p.input.setPadding(Ui.px(c, 24), Ui.px(c, 8), Ui.px(c, 24), Ui.px(c, 8));
        p.input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        p.input.setVisibility(View.GONE);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(Ui.px(c, 600),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ep.topMargin = Ui.px(c, 60);
        col.addView(p.input, ep);
        p.left.addView(col, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        p.root.addView(p.left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        p.right = new LinearLayout(c);
        p.right.setOrientation(LinearLayout.VERTICAL);
        p.right.setGravity(Gravity.CENTER_VERTICAL);
        Ui.glass(p.right, Ui.PANEL_RADIUS);
        p.actions = new LinearLayout(c);
        p.actions.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(p.actions);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.right.addView(p.actions, ap);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 500), ViewGroup.LayoutParams.MATCH_PARENT);
        int g = Ui.px(c, Ui.EDGE_GAP);
        rp.setMargins(g, g, g, g);
        p.root.addView(p.right, rp);
        return p;
    }

    /** left_in / right_in (250 ms): the left part slides in from the left, the right part from the right;
     *  left_out / right_out the other way. */
    static void slide(PairingLayout p, boolean in, Runnable end) {
        android.view.animation.TranslateAnimation l = new android.view.animation.TranslateAnimation(
                Animation.RELATIVE_TO_SELF, in ? -1f : 0f, Animation.RELATIVE_TO_SELF, in ? 0f : -1f,
                Animation.RELATIVE_TO_SELF, 0f, Animation.RELATIVE_TO_SELF, 0f);
        android.view.animation.TranslateAnimation r = new android.view.animation.TranslateAnimation(
                Animation.RELATIVE_TO_SELF, in ? 1f : 0f, Animation.RELATIVE_TO_SELF, in ? 0f : 1f,
                Animation.RELATIVE_TO_SELF, 0f, Animation.RELATIVE_TO_SELF, 0f);
        l.setDuration(250);
        r.setDuration(250);
        l.setFillAfter(!in);
        r.setFillAfter(!in);
        if (end != null) {
            r.setAnimationListener(new Animation.AnimationListener() {
                @Override public void onAnimationStart(Animation a) {}
                @Override public void onAnimationRepeat(Animation a) {}
                @Override public void onAnimationEnd(Animation a) {
                    end.run();
                }
            });
        }
        p.left.startAnimation(l);
        p.right.startAnimation(r);
    }

    /** VAVA's device images (BTPairingDialog by class) and row icons (BTCacheAdapter). */
    static int bigImage(int kind) {
        switch (kind) {
            case org.prism.projector.core.BluetoothDeviceSession.BIG_PHONE: return R.drawable.bluetooth_img_phone;
            case org.prism.projector.core.BluetoothDeviceSession.BIG_REMOTE: return R.drawable.bluetooth_img_remote;
            case org.prism.projector.core.BluetoothDeviceSession.BIG_HEADPHONE: return R.drawable.bluetooth_img_headphone;
            case org.prism.projector.core.BluetoothDeviceSession.BIG_SPEAKER: return R.drawable.bluetooth_img_speaker;
            default: return R.drawable.bluetooth_img_connected;
        }
    }

    static int rowIcon(int kind) {
        switch (kind) {
            case org.prism.projector.core.BluetoothDeviceSession.ICON_PHONE: return R.drawable.bluetooth_ic_phone;
            case org.prism.projector.core.BluetoothDeviceSession.ICON_REMOTE: return R.drawable.bluetooth_ic_remote;
            case org.prism.projector.core.BluetoothDeviceSession.ICON_HEADSET_MIC: return R.drawable.bluetooth_ic_headset_mic;
            case org.prism.projector.core.BluetoothDeviceSession.ICON_HEADSET: return R.drawable.bluetooth_ic_headset;
            default: return R.drawable.bluetooth_ic_bluetooth;
        }
    }
}
