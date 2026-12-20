package org.prism.projector;

import android.content.Context;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.prism.projector.core.HomeChoice;

/**
 * Setup step 4: Home screen and apps (user, 2026-12-18: the Projectivy / Aptoide TV choice is a setup step, no longer a
 * question after Done). The rows of Personalization > Interface: Prism or Projectivy (one checked: the home screen),
 * then the Aptoide TV store (checked: download it). Nothing is written while choosing; Next stores the home screen
 * ({@link HomeDownloads#apply}) and starts the downloads in the background ({@link HomeDownloads#queue}: Projectivy
 * first, it stores the choice itself when installed, or Prism when it fails), so the setup goes on meanwhile. A dry run
 * only logs. The step comes after Network: the downloads need it.
 */
final class SetupAppsStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;

    private final SetupActivity host;
    private final FrameLayout page;
    private final PersonalizationUi.Row prism, projectivy, aptoide;
    private final View next;
    private String home;
    private boolean wantAptoide;
    private View lastRow;
    private boolean first = true;

    SetupAppsStep(SetupActivity host) {
        this.host = host;
        final Context c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_apps_title)), 96, 176, -1, -1);
        android.widget.TextView hint = SetupUi.sub(c, c.getText(R.string.setup_apps_hint));
        hint.setSingleLine(false);                         // the long languages need two lines (fr was cut, 2026-12-18)
        hint.setMaxLines(2);
        hint.setLineSpacing(Ui.px(c, 8), 1f);
        SetupUi.place(c, page, hint, 96, 256, 1100, -1);
        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(list);
        LinearLayout homes = SetupNetworkUi.panel(c), stores = SetupNetworkUi.panel(c);   // the Network step's glass cards
        prism = new PersonalizationUi.Row(c, c.getText(R.string.home_choice_prism), true, false, true, false);
        projectivy = new PersonalizationUi.Row(c, c.getText(R.string.home_choice_projectivy), true, false, true, false);
        aptoide = new PersonalizationUi.Row(c, c.getText(R.string.home_store_aptoide), true, false, true, false);
        prism.setOnClickListener(v -> prism.startAnim(() -> pick(HomeChoice.PRISM)));
        projectivy.setOnClickListener(v -> projectivy.startAnim(() -> pick(HomeChoice.PROJECTIVY)));
        aptoide.setOnClickListener(v -> aptoide.startAnim(this::toggleAptoide));
        homes.addView(prism);
        homes.addView(projectivy);
        stores.addView(aptoide);
        for (PersonalizationUi.Row r : new PersonalizationUi.Row[] {prism, projectivy, aptoide}) {
            ((LinearLayout.LayoutParams) r.getLayoutParams()).bottomMargin = 0;     // the card's padding spaces them
        }
        list.addView(homes);
        View gap = new View(c);
        list.addView(gap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 36)));
        list.addView(stores);
        SetupUi.place(c, page, list, 96, 380, 1100, -1);
        LinearLayout pills = SetupUi.pills(c, page);
        next = SetupUi.pill(c, c.getText(R.string.setup_next));
        next.setOnClickListener(v -> done());
        SetupUi.addPill(c, pills, next);
        home = HomeScreens.target(c) == HomeChoice.Target.PROJECTIVY ? HomeChoice.PROJECTIVY : HomeChoice.PRISM;
        lastRow = prism;
        refresh();
    }

    private void pick(String choice) {
        home = choice;
        refresh();
    }

    private void toggleAptoide() {
        if (HomeDownloads.isInstalled(host, HomeScreens.APTOIDE_PKG)) return;      // installed already: nothing to choose
        wantAptoide = !wantAptoide;
        refresh();
    }

    private void refresh() {
        boolean aptoideThere = HomeDownloads.isInstalled(host, HomeScreens.APTOIDE_PKG);
        prism.setChecked(HomeChoice.PRISM.equals(home));
        projectivy.setChecked(HomeChoice.PROJECTIVY.equals(home));
        aptoide.setChecked(wantAptoide && !aptoideThere);
        String size = host.getString(R.string.home_download_short);
        projectivy.setValue(HomeDownloads.isInstalled(host, HomeScreens.PROJECTIVY_PKG) ? "" : size);
        aptoide.setValue(aptoideThere ? host.getString(R.string.home_installed) : size);
    }

    /** Next: store the home screen, start the downloads chosen (a dry run logs them), then the next step. */
    private void done() {
        boolean projectivyMissing = HomeChoice.PROJECTIVY.equals(home)
                && !HomeDownloads.isInstalled(host, HomeScreens.PROJECTIVY_PKG);
        boolean aptoideNeeded = wantAptoide && !HomeDownloads.isInstalled(host, HomeScreens.APTOIDE_PKG);
        if (host.dryRun()) {
            Log.i(TAG, "setup dry apps home=" + home + " projectivy_download=" + projectivyMissing
                    + " aptoide_download=" + aptoideNeeded + " (nothing written)");
        } else {
            Log.i(TAG, "setup apps home=" + home + " projectivy_download=" + projectivyMissing + " aptoide_download=" + aptoideNeeded);
            try {
                if (projectivyMissing) HomeDownloads.queue(host, HomeChoice.PROJECTIVY);   // stores the choice when it ends
                else HomeDownloads.apply(host, home);
                if (aptoideNeeded) HomeDownloads.queue(host, HomeDownloads.APTOIDE);
            } catch (RuntimeException e) {
                Log.w(TAG, "setup apps: " + e);
            }
        }
        host.next();
    }

    @Override public View view() { return page; }

    @Override public void shown() {
        refresh();
        if (first) {
            first = false;
            (HomeChoice.PROJECTIVY.equals(home) ? projectivy : prism).requestFocus();
        }
    }

    @Override public void hidden() { }

    @Override public boolean key(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        View f = page.findFocus();
        boolean onRow = f == prism || f == projectivy || f == aptoide;
        if (onRow) lastRow = f;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (f == next) { aptoide.requestFocus(); return true; }
                if (f == aptoide) { projectivy.requestFocus(); return true; }
                if (f == projectivy) { prism.requestFocus(); return true; }
                return f == prism;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (f == prism) { projectivy.requestFocus(); return true; }
                if (f == projectivy) { aptoide.requestFocus(); return true; }
                if (f == aptoide) { next.requestFocus(); return true; }
                return f == next;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (onRow) { next.requestFocus(); return true; }
                return f == next;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (f == next) { lastRow.requestFocus(); return true; }
                return onRow;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                return e.getRepeatCount() > 0;                  // a held OK is one press
            default: return false;
        }
    }
}
