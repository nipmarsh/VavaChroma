package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.HomeChoice;
import org.prism.projector.core.HomeForward;

/**
 * Personalization > Interface, and the question asked once after the first setup (extra boolean {@code first}): which
 * home screen the Home key opens. A glass side panel with exactly three rows: Prism and Projectivy (the home screens,
 * {@link HomeChoice#CHOICES}), then a gap and the "Aptoide TV store" row (an optional app store, not a home screen).
 * A check mark shows the home screen in use. VAVA's own home screen is no longer offered (it is not in the image); a
 * stored "vava" reads as Prism.
 *
 * <p>Everything happens here (it used to go through VavaMenu, no longer in the image): choosing writes
 * {@code chroma_home} and hides or shows Projectivy ({@link HomeDownloads#apply}), then Home opens the chosen screen
 * ({@link HomeForwarder}). Projectivy when missing, and the Aptoide TV store, are downloaded from their developers with
 * the progress in the row's value ("42%"); the result (or why it failed) shows under the rows. Back waits while a
 * download runs. One download at a time ({@link HomeDownloads#start}); it keeps going when Home is pressed, stores a
 * Projectivy choice by itself, and a new Interface screen shows its progress.
 *
 * <p>With {@code first=true} the focus starts on Prism and Back is the same as choosing the focused row (the Aptoide row
 * counts as Prism). If a choice already exists, Back just closes.
 */
public class PersonalizationInterfaceActivity extends Activity {
    static final String EXTRA_FIRST = "first";

    private boolean first;
    private boolean closing;
    private boolean busy;
    private PersonalizationUi.Row rowPrism, rowProjectivy, rowAptoide;
    private TextView status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        first = getIntent().getBooleanExtra(EXTRA_FIRST, false);
        Ui.Panel panel = Ui.sidePanel(this, R.string.home_interface_title);
        rowPrism = choiceRow(R.string.home_choice_prism, HomeChoice.PRISM);
        rowProjectivy = choiceRow(R.string.home_choice_projectivy, HomeChoice.PROJECTIVY);
        panel.list.addView(rowPrism);
        panel.list.addView(rowProjectivy);
        View gap = new View(this);
        panel.list.addView(gap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 40)));
        rowAptoide = new PersonalizationUi.Row(this, getString(R.string.home_store_aptoide), true, false, false, false);
        rowAptoide.setOnClickListener(v -> rowAptoide.startAnim(this::pickAptoide));
        panel.list.addView(rowAptoide);
        status = new TextView(this);
        status.setTextColor(Ui.INK_DIM);
        Ui.text(status, 26);
        status.setLineSpacing(Ui.px(this, 6), 1f);
        status.setPaddingRelative(Ui.px(this, 28), Ui.px(this, 24), Ui.px(this, 28), Ui.px(this, 8));
        status.setVisibility(View.GONE);
        panel.list.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        String running = HomeDownloads.running();
        if (running != null) {                              // a download from an earlier screen is still going
            busy = true;
            HomeDownloads.listen(downloads);
            downloads.progress(running, HomeDownloads.percent());
        }
        refresh();
        (first ? rowPrism : current()).requestFocus();     // first start: Prism, whatever is set already
        Log.i(PersonalizationSettings.TAG, "interface screen opened first=" + first + " (no writes on open)");
    }

    private PersonalizationUi.Row choiceRow(int label, String choice) {
        PersonalizationUi.Row r = new PersonalizationUi.Row(this, getString(label), true, false, true, false);
        r.setOnClickListener(v -> r.startAnim(() -> choose(choice)));
        return r;
    }

    private PersonalizationUi.Row current() {
        switch (HomeScreens.target(this)) {
            case PROJECTIVY: return rowProjectivy;
            default: return rowPrism;
        }
    }

    private void refresh() {
        if (busy) return;                                   // the row values show the progress
        HomeChoice.Target t = HomeScreens.target(this);
        rowPrism.setChecked(t == HomeChoice.Target.PRISM);
        rowProjectivy.setChecked(t == HomeChoice.Target.PROJECTIVY);
        rowProjectivy.setValue(t == HomeChoice.Target.PROJECTIVY || HomeScreens.installed(this, HomeScreens.PROJECTIVY_PKG)
                ? "" : getString(R.string.home_download_short));
        rowAptoide.setValue(HomeScreens.installed(this, HomeScreens.APTOIDE_PKG) ? getString(R.string.home_installed)
                : getString(R.string.home_download_short));
    }

    private void showStatus(CharSequence text, boolean error) {
        status.setText(text);
        status.setTextColor(error ? Ui.WARN : Ui.INK_DIM);
        status.setVisibility(View.VISIBLE);
    }

    /**
     * OK on Prism or Projectivy. Projectivy that is not installed (or hidden) goes through its download first, then Home
     * opens it. Otherwise the choice is stored; Home opens it only after the first setup, from Settings the screen just
     * closes (as before).
     */
    private void choose(String choice) {
        if (closing || busy) return;
        if (HomeChoice.PROJECTIVY.equals(choice) && !HomeScreens.installed(this, HomeScreens.PROJECTIVY_PKG)) {
            downloadProjectivy();
            return;
        }
        applied(choice, first);
    }

    /** Stores the choice, then opens Home ({@code home}) or closes. */
    private void applied(String choice, boolean home) {
        HomeDownloads.apply(this, choice);
        openHomeAndClose(home);
    }

    private void openHomeAndClose(boolean home) {
        closing = true;
        if (home) {
            try {
                startActivity(new Intent(this, HomeForwarder.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            } catch (RuntimeException e) {
                Log.w(PersonalizationSettings.TAG, "interface: Home not opened: " + e);
            }
        }
        finish();
    }

    private void downloadProjectivy() {
        download(HomeChoice.PROJECTIVY);
    }

    /** OK on the Aptoide TV store row: download and install it; the home screen stays as it is. */
    private void pickAptoide() {
        if (closing || busy || HomeDownloads.isInstalled(this, HomeScreens.APTOIDE_PKG)) return;
        download(HomeDownloads.APTOIDE);
    }

    /** Starts the download (off the main thread, in HomeDownloads); Back and every row wait until it ends. */
    private void download(String what) {
        if (!HomeDownloads.start(this, what, downloads)) return;   // another one runs (busy is set then)
        busy = true;
        status.setVisibility(View.GONE);
        downloads.progress(what, 0);
    }

    private final HomeDownloads.Listener downloads = new HomeDownloads.Listener() {
        @Override
        public void progress(String what, int pct) {
            if (isDestroyed()) return;
            (HomeChoice.PROJECTIVY.equals(what) ? rowProjectivy : rowAptoide)
                    .setValue(getString(R.string.home_percent, pct));
        }

        @Override
        public void done(String what, String err) {
            busy = false;
            if (isDestroyed()) return;
            if (HomeChoice.PROJECTIVY.equals(what)) {
                // HomeDownloads stored the choice already (Projectivy, or Prism when it failed and none was set)
                if (err != null) {
                    showStatus(getString(R.string.home_projectivy_failed, err), true);
                    refresh();
                } else {
                    openHomeAndClose(true);
                }
                return;
            }
            showStatus(err == null ? getString(R.string.home_aptoide_done)
                    : getString(R.string.home_aptoide_failed, err), err != null);
            refresh();
        }
    };

    @Override
    protected void onDestroy() {
        HomeDownloads.detach(downloads);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {                                               // the screen showed (either mode): clear the question's crash guard
            Settings.Global.putInt(getContentResolver(), HomeForward.ASK_STARTS, 0);
        } catch (RuntimeException e) {
            Log.w(PersonalizationSettings.TAG, "interface: question guard not cleared: " + e);
        }
        if (first && HomeScreens.chosen(this) != null && !closing && !busy) {  // stale first-mode screen: a choice exists
            closing = true;
            finish();
            return;
        }
        refresh();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;          // no row has a chevron
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() > 0) {
            return true;                                                  // a held OK is one press
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing || busy) return;                                     // wait for the download
        if (first && HomeScreens.chosen(this) == null) {
            // first start: Back is choosing the focused row; the Aptoide row is not a home screen, so it means Prism
            View f = getCurrentFocus();
            choose(f == rowProjectivy ? HomeChoice.PROJECTIVY : HomeChoice.PRISM);
            return;
        }
        closing = true;
        super.onBackPressed();
    }
}
