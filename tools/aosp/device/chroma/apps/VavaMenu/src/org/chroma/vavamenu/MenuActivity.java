package org.chroma.vavamenu;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The VAVA menu itself: every tool on one screen, plus the auto-switch setting.
 * Drawn like VAVA's own home screen: dark grey tiles, thin white line icons, teal section names,
 * and a teal tile under the focus that grows a little.
 */
public class MenuActivity extends Activity {
    private static final Object[][] INPUTS = {
        {"hdmi1", R.string.hdmi1, R.drawable.mi_hdmi},
        {"hdmi2", R.string.hdmi2, R.drawable.mi_hdmi},
        {"hdmi3", R.string.hdmi3, R.drawable.mi_hdmi},
        {"av", R.string.av, R.drawable.mi_av},
    };
    private static final Object[][] TOOLS = {
        {"files", R.string.files, R.drawable.mi_files},
        {"store", R.string.store, R.drawable.mi_store},
        {"apps", R.string.apps, R.drawable.mi_grid},
        {"settings", R.string.settings, R.drawable.mi_projector},
        {"system", R.string.system, R.drawable.mi_gear},
        {"help", R.string.help, R.drawable.mi_help},
    };

    // VAVA's home screen colours
    private static final int BG = 0xFF161616, BAR = 0xFF1E1E1E, TILE = 0xFF2C2C2C;
    private static final int TEAL = 0xFF00A99D, TEAL_LIGHT = 0xFF00C2B2, DIM = 0xFFA6A6A6;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Drawable tileBg() {
        GradientDrawable on = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {TEAL, TEAL_LIGHT});
        on.setCornerRadius(dp(6));
        GradientDrawable off = new GradientDrawable();
        off.setCornerRadius(dp(6));
        off.setColor(TILE);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, off);
        return s;
    }

    /** White when focused, soft grey otherwise: for labels and icons. */
    private static ColorStateList ink() {
        return new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {Color.WHITE, DIM});
    }

    private static final View.OnFocusChangeListener GROW = (v, has) -> {
        v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setDuration(150).start();
        v.setElevation(has ? 8f : 0f);
    };

    private TextView section(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(TEAL);
        t.setTextSize(17);
        t.setPadding(0, dp(18), 0, dp(10));
        return t;
    }

    private LinearLayout row(Object[][] items, int w, int h, int textSize, Button[] first) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setBaselineAligned(false);   // a shrunk label must not push its tile down
        r.setClipChildren(false);
        r.setClipToPadding(false);
        for (Object[] t : items) {
            final String tool = (String) t[0];
            Button b = new Button(this);
            b.setText((Integer) t[1]);
            b.setAllCaps(false);
            b.setTextColor(ink());
            b.setTextSize(textSize);
            // one line, shrunk to fit: longer labels ("Réglages projecteur") must not wrap and get cut
            b.setMaxLines(1);
            b.setAutoSizeTextTypeUniformWithConfiguration(11, textSize, 1, TypedValue.COMPLEX_UNIT_SP);
            b.setCompoundDrawablesWithIntrinsicBounds(0, (Integer) t[2], 0, 0);
            b.setCompoundDrawableTintList(ink());
            b.setCompoundDrawablePadding(dp(6));
            b.setBackground(tileBg());
            b.setStateListAnimator(null);
            b.setPadding(dp(6), dp(14), dp(6), dp(10));
            b.setOnFocusChangeListener(GROW);
            b.setOnClickListener(v -> Tools.open(this, tool));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(w), dp(h));
            lp.setMarginEnd(dp(16));
            r.addView(b, lp);
            if (first[0] == null) first[0] = b;
        }
        return r;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);

        // top bar, like VAVA's (its logo is VAVA's: the menu's name is written instead)
        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setLetterSpacing(0.08f);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setBackgroundColor(BAR);
        title.setElevation(dp(4));
        title.setPadding(dp(48), 0, dp(48), 0);
        page.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(dp(48), dp(4), dp(48), dp(16));
        Button[] first = {null};
        body.addView(section(R.string.inputs));
        body.addView(row(INPUTS, 200, 104, 19, first));
        body.addView(section(R.string.tools));
        body.addView(row(TOOLS, 128, 104, 14, first));

        page.addView(body);
        setContentView(page);
        if (first[0] != null) first[0].requestFocus();
    }
}
