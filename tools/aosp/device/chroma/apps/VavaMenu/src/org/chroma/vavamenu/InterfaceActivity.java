package org.chroma.vavamenu;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Settings > Interface, and the question asked once after the first setup: which home screen to use,
 * Prism or Projectivy Launcher (downloaded from its developer when picked), and, on its own row, the
 * optional Aptoide TV app store (downloaded from Aptoide when picked; the home screen stays). See Home.
 * Drawn like VAVA Settings' pages (measured on its screens, 1080p at 320 dpi): a 340 dp panel on the
 * right, #333333, title at the top, 77 dp rows split by 1 dp black lines, value and chevron in #CCCCCC
 * on the right, and the focused row grown 10 % on VAVA's teal gradient. From Settings it covers VAVA's
 * panel exactly, so it reads as one of its pages.
 */
public class InterfaceActivity extends Activity {
    static final String EXTRA_FIRST = "first";
    /** Prism's Interface screen: {@code apply} = prism | projectivy (Home.apply, then close). */
    static final String EXTRA_APPLY = "apply";
    /** {@code pick} = projectivy | aptoide (the download with its progress, then close). */
    static final String EXTRA_PICK = "pick";

    private static final int PANEL = 0xFF333333, LINE = 0xFF000000, VALUE = 0xFFCCCCCC, LABEL = 0xFFEEEEEE;
    private static final int TEAL_L = 0xFF00867D, TEAL_R = 0xFF00BCAF, ERROR = 0xFFFF8A80;

    private boolean first;
    private boolean busy;
    private boolean closeWhenDone;
    private TextView hint;
    private Row prism, projectivy, aptoide;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /** One row of a VAVA Settings page: label on the left, value and chevron on the right. */
    private final class Row extends FrameLayout {
        final TextView label, value, chevron;

        Row(int text, Runnable click) {
            super(InterfaceActivity.this);
            setFocusable(true);
            setClipChildren(false);
            LinearLayout in = new LinearLayout(getContext());
            in.setGravity(Gravity.CENTER_VERTICAL);
            in.setPadding(dp(30), 0, dp(30), 0);
            label = text(getString(text), 15, LABEL);
            in.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            value = text("", 14, VALUE);
            in.addView(value);
            chevron = text("\u203A", 22, VALUE);
            chevron.setPadding(dp(8), 0, 0, dp(3));
            in.addView(chevron);
            addView(in, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            GradientDrawable teal = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[] {TEAL_L, TEAL_R});
            setOnFocusChangeListener((v, on) -> {
                setBackground(on ? teal : null);
                setElevation(on ? dp(8) : 0);
                animate().scaleX(on ? 1.1f : 1f).scaleY(on ? 1.1f : 1f).setDuration(150).start();
                label.setTextColor(on ? Color.WHITE : LABEL);
                value.setTextColor(on ? Color.WHITE : VALUE);
                chevron.setTextColor(on ? Color.WHITE : VALUE);
            });
            setOnClickListener(v -> click.run());
        }
    }

    private TextView text(String t, float sp, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setSingleLine(false);
        return v;
    }

    private View line() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        first = getIntent().getBooleanExtra(EXTRA_FIRST, false);
        // apply / pick are honoured only through the permission-protected alias .InterfaceAction
        boolean viaAlias = getIntent().getComponent() != null
                && "org.chroma.vavamenu.InterfaceAction".equals(getIntent().getComponent().getClassName());
        String apply = viaAlias ? getIntent().getStringExtra(EXTRA_APPLY) : null;
        if (Home.PRISM.equals(apply) || Home.PROJECTIVY.equals(apply)) {
            // asked by Prism's Interface screen: no screen here; write the choice, then close. After the first
            // setup the question is over, so Home goes on to the chosen home screen.
            Home.apply(this, apply);
            if (first) goHome();
            else finish();
            return;
        }
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        // From Settings, VAVA's page stays visible on the left as with its own sub-pages; after the first
        // setup there is nothing behind, so the left side gets VAVA's dark background
        if (first) root.setBackgroundColor(0xFF121212);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        root.addView(panel, new FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        if (first) {
            // First setup: laid out like the setup wizard's pages (the TV setup layout): title and
            // explanation large on the left, the choices centred in the panel on the right
            panel.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout guide = new LinearLayout(this);
            guide.setOrientation(LinearLayout.VERTICAL);
            guide.setGravity(Gravity.CENTER_VERTICAL);
            guide.setPadding(dp(64), 0, dp(48), 0);
            TextView big = text(getString(R.string.home_title_first), 30, Color.WHITE);
            guide.addView(big);
            hint = text(getString(R.string.home_hint), 15, 0xFFB0B0B0);
            hint.setPadding(0, dp(16), 0, 0);
            hint.setLineSpacing(dp(4), 1f);
            guide.addView(hint);
            FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            gp.rightMargin = dp(340);
            root.addView(guide, gp);
        } else {
            TextView title = text(getString(R.string.home_title), 20, Color.WHITE);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setPadding(dp(30), 0, dp(30), 0);
            panel.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(77)));
        }

        prism = new Row(R.string.home_prism, () -> pick(Home.PRISM));
        panel.addView(prism, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(77)));
        panel.addView(line());
        projectivy = new Row(R.string.home_projectivy, () -> pick(Home.PROJECTIVY));
        panel.addView(projectivy, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(77)));
        panel.addView(line());

        // the app store is not a home screen: a gap, then its own row
        View gap = new View(this);
        panel.addView(gap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));
        panel.addView(line());
        aptoide = new Row(R.string.store_aptoide, this::pickAptoide);
        panel.addView(aptoide, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(77)));
        panel.addView(line());

        if (!first) {
            hint = text(getString(R.string.home_hint), 13, 0xFF999999);
            hint.setPadding(dp(30), dp(24), dp(30), 0);
            hint.setLineSpacing(dp(3), 1f);
            panel.addView(hint);
        }

        setContentView(root);
        refresh();
        // default focus: the current choice; Prism when unset or Prism
        String now = Home.chosen(this);
        (Home.PROJECTIVY.equals(now) ? projectivy : prism).requestFocus();
        String pick = viaAlias ? getIntent().getStringExtra(EXTRA_PICK) : null;
        if ("projectivy".equals(pick)) {
            closeWhenDone = true;
            pick(Home.PROJECTIVY);
        } else if ("aptoide".equals(pick)) {
            closeWhenDone = true;
            pickAptoide();
        }
    }

    private void refresh() {
        String cur = Home.chosen(this);
        if (cur == null) cur = first ? "" : Home.PRISM;     // unset means Prism
        if (Home.VAVA.equals(cur)) cur = Home.PRISM;         // an old stored "vava" is Prism
        prism.value.setText(Home.PRISM.equals(cur) ? getString(R.string.home_current) : "");
        projectivy.value.setText(Home.PROJECTIVY.equals(cur) ? getString(R.string.home_current)
                : Home.isInstalled(this, Home.PROJECTIVY_PKG) ? "" : getString(R.string.home_download_short));
        aptoide.value.setText(Home.isInstalled(this, Home.APTOIDE_PKG) ? getString(R.string.store_installed)
                : getString(R.string.home_download_short));
    }

    private void pickAptoide() {
        if (Home.isInstalled(this, Home.APTOIDE_PKG) && closeWhenDone) {
            finish();                                            // already there: nothing to download
            return;
        }
        if (busy || Home.isInstalled(this, Home.APTOIDE_PKG)) return;
        busy = true;
        aptoide.value.setText(getString(R.string.home_percent, 0));
        new Thread(() -> {
            String err = Home.installAptoide(this,
                    pct -> runOnUiThread(() -> aptoide.value.setText(getString(R.string.home_percent, pct))));
            runOnUiThread(() -> {
                busy = false;
                if (err == null && closeWhenDone) {
                    finish();
                    return;
                }
                status(err == null ? getString(R.string.store_done) : getString(R.string.store_failed, err), err != null);
                refresh();
            });
        }, "aptoide-install").start();
    }

    private void status(String text, boolean error) {
        hint.setText(text);
        hint.setTextColor(error ? ERROR : first ? 0xFFB0B0B0 : 0xFF999999);
    }

    private void pick(String choice) {
        if (busy) return;
        if (Home.PRISM.equals(choice)) {
            Home.apply(this, choice);
            goHome();
            return;
        }
        busy = true;
        projectivy.value.setText(getString(R.string.home_percent, 0));
        new Thread(() -> {
            String err = Home.installProjectivy(this,
                    pct -> runOnUiThread(() -> projectivy.value.setText(getString(R.string.home_percent, pct))));
            runOnUiThread(() -> {
                busy = false;
                if (err == null) {
                    Home.apply(this, Home.PROJECTIVY);
                    goHome();
                } else {
                    // keep (or set, on the first start) Prism Home
                    if (Home.chosen(this) == null) Home.apply(this, Home.PRISM);
                    status(getString(R.string.home_failed, err), true);
                    refresh();
                }
            });
        }, "projectivy-install").start();
    }

    private void goHome() {
        startActivity(new Intent(this, HomeForwarder.class).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (busy && keyCode == KeyEvent.KEYCODE_BACK) return true;   // wait for the install
        if (first && keyCode == KeyEvent.KEYCODE_BACK) {
            // first start, nothing chosen yet: leaving keeps Prism Home. A choice already made
            // (this screen opened again) is left as it is.
            if (Home.chosen(this) == null) pick(Home.PRISM);
            else finish();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }
}
