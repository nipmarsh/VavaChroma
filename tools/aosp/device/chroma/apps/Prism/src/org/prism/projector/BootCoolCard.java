package org.prism.projector;

import android.content.Context;
import android.graphics.PixelFormat;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.CoolDown;

/**
 * Why the fans are at full speed after an update's restart (user 2026-12-25: nothing said it): a glass card at the top
 * left while {@link OtaBootCoolJob} holds them, with one bar and the current and target temperature. A window over
 * everything, as {@link OtaResultNoticeJob}'s notice: it takes no key and no touch. One panel at a time: it is hidden
 * while {@link OtaFinishActivity}, that notice or the shutdown countdown is up ({@link #aside}). Main thread only.
 */
final class BootCoolCard {
    private static BootCoolCard current;
    private static final java.util.Set<String> ASIDE = new java.util.HashSet<>();

    private final Context c;
    private View card;
    private FilesActivity.Bar bar;
    private TextView temps;
    private boolean refused;

    BootCoolCard(Context c) {
        this.c = c;
    }

    /** The panel {@code who} comes up (true) or is gone (false): the card shows when none is up. */
    static void aside(String who, boolean on) {
        if (on) ASIDE.add(who);
        else ASIDE.remove(who);
        if (current != null && current.card != null) current.card.setVisibility(visibility());
    }

    private static int visibility() {
        return ASIDE.isEmpty() ? View.VISIBLE : View.GONE;
    }

    /** {@code percent}: 0..100; {@code t}: the readings. Adds the card the first time. */
    void show(int percent, int[] t) {
        if (card == null && !refused) add();
        if (card == null) return;
        bar.set(percent / 100f);
        int[] now = CoolDown.shown(t);
        if (now != null) temps.setText(c.getString(R.string.cooldown_temps, now[0], now[1]));
    }

    void remove() {
        View v = card;
        card = null;
        if (current == this) current = null;
        if (v == null) return;
        try {
            c.getSystemService(WindowManager.class).removeViewImmediate(v);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "bootcool card remove: " + e);
        }
    }

    private void add() {
        try {
            if (!Settings.canDrawOverlays(c)) throw new IllegalStateException("overlay permission refused");
            LinearLayout p = new LinearLayout(c);
            p.setOrientation(LinearLayout.VERTICAL);
            p.setGravity(Gravity.CENTER_HORIZONTAL);
            Ui.glass(p, 40);
            int h = Ui.px(c, 44), v = Ui.px(c, 32);
            p.setPadding(h, v, h, v);
            p.addView(line(R.string.cooldown_title_after, 30, 600), row(0));
            p.addView(line(R.string.cooldown_after_body, 24, 500), row(12));
            bar = new FilesActivity.Bar(c);
            LinearLayout.LayoutParams bp = row(24);
            bp.height = Ui.px(c, 8);
            p.addView(bar, bp);
            temps = line(0, 24, 500);
            p.addView(temps, row(18));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    Ui.px(c, 760), WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;       // Prism's panels are on the right
            lp.x = Ui.px(c, Ui.EDGE_GAP);
            lp.y = Ui.px(c, Ui.EDGE_GAP);
            lp.setSystemApplicationOverlay(true);
            p.setVisibility(visibility());
            c.getSystemService(WindowManager.class).addView(p, lp);
            card = p;
            current = this;
            Log.i(HardwareGuard.TAG, "bootcool card shown");
        } catch (RuntimeException e) {
            refused = true;         // the cooling goes on without it
            Log.w(HardwareGuard.TAG, "bootcool card not added: " + e);
        }
    }

    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams r = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        r.topMargin = Ui.px(c, top);
        return r;
    }

    private TextView line(int text, int size, int weight) {
        TextView t = new TextView(c);
        if (text != 0) t.setText(text);
        t.setTextColor(Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        Ui.text(t, size, weight);
        return t;
    }
}
