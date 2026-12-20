package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.NetworkIpSession;

/**
 * VAVA's address step (StateActivity / EthernetStateActivity, AddressConfigFragment, fragment_address_config): the
 * item's title ("- IP address" ...) and VAVA's IPConfigView, twelve digit boxes (each octet as %03d) with dots between.
 * Up / Down change the focused digit (0..2 for an octet's first digit, else 0..9, wrapping); Left / Right move. OK
 * checks the value (MASK unchecked, as VAVA), stores it in {@link NetworkIpActivity#session} and opens the next item
 * of the queue; after the last one the session decides whether Save turns on. Nothing is written to the network here.
 */
public class NetworkAddressActivity extends Activity implements HardwareGuard.Listener {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    static final String EXTRA_QUEUE = "queue", EXTRA_INDEX = "index";
    private static final String TAG = NetworkActivity.TAG;

    private String[] queue;
    private int index;
    private String key;
    private final int[] digits = new int[12];
    private final int[] start = new int[12];
    private final Digit[] boxes = new Digit[12];

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        queue = getIntent().getStringArrayExtra(EXTRA_QUEUE);
        index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        if (queue == null || index < 0 || index >= queue.length || !NetworkIpActivity.session.isOpened()) {
            finish();
            return;
        }
        key = queue[index];
        int[] d = NetworkIpSession.digits(NetworkIpActivity.session.value(key));
        System.arraycopy(d, 0, digits, 0, 12);
        System.arraycopy(d, 0, start, 0, 12);
        build();
        Log.i(TAG, "network address screen opened, " + key + " (" + (index + 1) + "/" + queue.length + ")");
    }

    private int title(String k) {
        switch (k) {
            case NetworkIpSession.MASK: return R.string.network_mask;
            case NetworkIpSession.DNS: return R.string.network_dns;
            case NetworkIpSession.GATEWAY: return R.string.network_gateway;
            default: return R.string.network_ip_address;
        }
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Ui.SCREEN);
        root.setClipChildren(false);
        setContentView(root);
        cover = new Ui.ChildCover(this, findViewById(android.R.id.content));
        TextView t = new TextView(this);
        t.setText("- " + getString(title(key)));
        t.setTextColor(Ui.INK_ON);
        Ui.text(t, 40, 600);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(this, 260);
        root.addView(t, tp);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        for (int i = 0; i < 12; i++) {
            if (i > 0 && i % 3 == 0) {
                TextView dot = new TextView(this);
                dot.setText(".");
                dot.setTextColor(Ui.INK_ON);
                Ui.text(dot, 40);
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                dp.gravity = Gravity.BOTTOM;
                dp.bottomMargin = Ui.px(this, 28);
                dp.setMarginStart(Ui.px(this, 14));
                dp.setMarginEnd(Ui.px(this, 14));
                row.addView(dot, dp);
            }
            boxes[i] = new Digit(this, i);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Ui.px(this, 100), Ui.px(this, 160));
            bp.setMarginStart(Ui.px(this, 14));
            bp.setMarginEnd(Ui.px(this, 14));
            row.addView(boxes[i], bp);
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.px(this, 96 - 20);      // the digit view carries the 10dp arrow band above the box
        root.addView(row, rp);
        boxes[0].requestFocus();
    }

    /** VAVA's OK (DPAD_CENTER): parse, check, store, next step or the end of the queue. */
    private void ok() {
        String value = NetworkIpSession.join(digits);
        NetworkIpSession.Error e = NetworkIpSession.check(key, value);
        if (e != null) {
            NetworkActivity.toast(this, getString(NetworkIpActivity.errorText(e)));
            return;
        }
        NetworkIpSession s = NetworkIpActivity.session;
        s.put(key, value);
        if (index + 1 < queue.length) {
            Intent i = new Intent(this, NetworkAddressActivity.class);
            i.putExtra(EXTRA_QUEUE, queue);
            i.putExtra(EXTRA_INDEX, index + 1);
            startActivity(i);
        } else {
            s.finishSteps();
            Log.i(TAG, "network address steps done, save " + (s.canSave() ? "on" : "off") + " (nothing written)");
        }
        finish();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (NetworkActivity.hooked) HardwareGuard.get(this).start(this);
    }

    @Override
    protected void onStop() {
        HardwareGuard.get(this).stop(this);
        super.onStop();
    }

    /**
     * One digit: a 50x60dp box (#353638, 10dp corners; focused #00BDB0) with the digit (22sp #66CCCCCC, #F0F0F0 once
     * changed; focused 24sp #F0F0F0), and while focused the 12x7dp triangles above and below (#00BDB0 while the key
     * is held).
     */
    private final class Digit extends View {
        private final int i;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Path tri = new Path();
        private boolean upHeld, downHeld;

        Digit(Context c, int i) {
            super(c);
            this.i = i;
            setFocusable(true);
            paint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onFocusChanged(boolean f, int dir, android.graphics.Rect prev) {
            super.onFocusChanged(f, dir, prev);
            invalidate();
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    digits[i] = NetworkIpSession.up(i, digits[i]);
                    upHeld = true;
                    invalidate();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    digits[i] = NetworkIpSession.down(i, digits[i]);
                    downHeld = true;
                    invalidate();
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (e.getRepeatCount() == 0) ok();
                    return true;
                default:
                    return super.onKeyDown(code, e);
            }
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                upHeld = downHeld = false;
                invalidate();
                return true;
            }
            return super.onKeyUp(code, e);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0) return;
            float band = Ui.px(getContext(), 20);
            boolean f = isFocused();
            box.set(0, band, w, h - band);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(f ? Ui.FILL_ON : Ui.DES_BG);
            float r = Ui.px(getContext(), 20);
            cv.drawRoundRect(box, r, r, paint);
            if (f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Ui.ringWidth(getContext()));
                paint.setColor(Ui.RING);
                cv.drawRoundRect(box, r, r, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            paint.setColor(f || digits[i] != start[i] ? Ui.INK_ON : Ui.INK_OFF);
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_PX, Ui.px(getContext(), f ? 48 : 44),
                    getResources().getDisplayMetrics()));
            Paint.FontMetrics fm = paint.getFontMetrics();
            cv.drawText(String.valueOf(digits[i]), w / 2f, box.centerY() - (fm.ascent + fm.descent) / 2f, paint);
            if (!f) return;
            float tw = Ui.px(getContext(), 24), th = Ui.px(getContext(), 14), gap = (band - th) / 2f;
            paint.setColor(upHeld ? Ui.ARROW_ON : Ui.INK_ON);
            tri.reset();
            tri.moveTo(w / 2f, gap);
            tri.lineTo(w / 2f + tw / 2f, gap + th);
            tri.lineTo(w / 2f - tw / 2f, gap + th);
            tri.close();
            cv.drawPath(tri, paint);
            paint.setColor(downHeld ? Ui.ARROW_ON : Ui.INK_ON);
            tri.reset();
            tri.moveTo(w / 2f, h - gap);
            tri.lineTo(w / 2f + tw / 2f, h - gap - th);
            tri.lineTo(w / 2f - tw / 2f, h - gap - th);
            tri.close();
            cv.drawPath(tri, paint);
        }
    }

    // One panel on screen at a time (Ui.ChildCover): hidden while a screen started from here is on top, shown again
    // with the same row focused when it is gone.
    @Override
    public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        if (cover != null) cover.opening();
        try {
            super.startActivityForResult(intent, requestCode, options);
        } catch (RuntimeException e) {
            if (cover != null) cover.cancel();
            throw e;
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (cover != null) cover.windowFocus(hasFocus);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (cover != null) cover.paused();
    }
}
