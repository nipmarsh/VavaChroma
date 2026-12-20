package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.prism.projector.core.HomeApps;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "All apps": every launchable, non-excluded app once, A to Z, in a grid of 5 columns of Home's app tiles (320 x 180,
 * gap 28, margins 96) under the title in the row-title style. The grid scrolls vertically with focus. LEFT/RIGHT go on
 * to the next/previous row at a row's end (the first and last tiles stop), UP/DOWN keep the column. OK opens the app,
 * Back returns to Home. Loaded on a worker like Home, again at each start and on every package added, removed, updated
 * or disabled while it is open (an app Prism installs appears without reopening); the focus stays on the same app.
 */
public class HomeAllAppsActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final int COLS = 5;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<HomeApps.Entry> entries = new ArrayList<>();
    private final List<View> tiles = new ArrayList<>();
    private LinearLayout grid;
    private ScrollView scroll;
    private int generation;
    /** The focused app's package: the tile to focus again after a rebuild (onStart, a package change). */
    private String focusedPkg;

    @Override
    protected void onStop() {
        Ui.FocusMemory.stopped(this, focusedPkg);   // kept for a relaunch while the opened app is in front
        try { unregisterReceiver(packages); } catch (RuntimeException ignored) { }
        super.onStop();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        focusedPkg = Ui.FocusMemory.take(this);     // relaunched (not a new opening): the app that had the focus
        FrameLayout root = new FrameLayout(this);
        Ui.noClip(root);
        root.addView(new HomeUi.Glow(this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int m = Ui.px(this, 96);

        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.leftMargin = m;
        tp.topMargin = Ui.px(this, 56);
        root.addView(HomeUi.rowTitle(this, R.string.home_all_apps), tp);

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setSmoothScrollingEnabled(true);
        Ui.noClip(scroll);
        int pad = Ui.px(this, 20);
        scroll.setPadding(m, pad, m, pad);
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(grid);
        scroll.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        sp.topMargin = Ui.px(this, 112) - pad;
        root.addView(scroll, sp);
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");      // package broadcasts carry a package: URI; without it the filter never matches
        registerReceiver(packages, pf);
        load();                           // the first load, and whatever changed while another app was in front
    }

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // An update sends REMOVED (replacing) then ADDED and REPLACED: reload once the new version is there.
            if (Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction())
                    && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            Log.i(TAG, "all apps refresh " + i.getAction() + " "
                    + (i.getData() == null ? null : i.getData().getSchemeSpecificPart()));
            load();
        }
    };

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    /** Reads the apps on the worker; the newest load wins. */
    private void load() {
        final int gen = ++generation;
        final PackageManager pm = getPackageManager();
        try {
            worker.execute(() -> {
                List<HomeApps.Entry> all = new ArrayList<>();
                Map<String, ResolveInfo> infos = new HashMap<>();
                collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, true, all, infos);
                collect(pm, Intent.CATEGORY_LAUNCHER, false, all, infos);
                List<HomeApps.Entry> list = HomeApps.grid(all);
                List<Drawable[]> art = new ArrayList<>();
                for (HomeApps.Entry e : list) {
                    Drawable banner = null, icon = null;
                    ResolveInfo ri = infos.get(e.pkg + "/" + e.activity);
                    if (ri != null) {
                        try {
                            ActivityInfo ai = ri.activityInfo;
                            banner = ai.loadBanner(pm);
                            if (banner == null) icon = ai.loadIcon(pm);
                        } catch (RuntimeException ex) {
                            Log.w(TAG, "all apps art " + e.pkg + ": " + ex);
                        }
                    }
                    art.add(new Drawable[] {banner, icon});
                }
                main.post(() -> {
                    if (gen == generation && !isDestroyed()) show(list, art);
                });
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "all apps load: " + e);
        }
    }

    private static void collect(PackageManager pm, String category, boolean leanback, List<HomeApps.Entry> out,
            Map<String, ResolveInfo> infos) {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null) continue;
            CharSequence l = ri.loadLabel(pm);
            out.add(new HomeApps.Entry(ai.packageName, ai.name, l == null ? ai.packageName : l.toString(), leanback));
            String k = ai.packageName + "/" + ai.name;
            if (!infos.containsKey(k)) infos.put(k, ri);
        }
    }

    private void show(List<HomeApps.Entry> list, List<Drawable[]> art) {
        // The focused app, by package: the remembered one (kept by each tile's focus listener, and across a relaunch)
        // rather than getCurrentFocus(), which a removed or not yet focused tile no longer answers.
        List<String> before = new ArrayList<>();
        for (HomeApps.Entry e : entries) before.add(e.pkg);
        List<String> after = new ArrayList<>();
        for (HomeApps.Entry e : list) after.add(e.pkg);
        int focus;
        if (before.isEmpty() && focusedPkg != null && after.contains(focusedPkg)) {
            focus = after.indexOf(focusedPkg);      // the first fill of a relaunched screen
        } else {
            View f = getCurrentFocus();
            int at = f == null ? -1 : tiles.indexOf(f);
            if (at < 0 && focusedPkg != null) at = before.indexOf(focusedPkg);
            focus = HomeApps.keepFocus(before, at, after);
        }
        entries.clear();
        entries.addAll(list);
        tiles.clear();
        grid.removeAllViews();
        int gap = Ui.px(this, 28);
        LinearLayout row = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % COLS == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                Ui.noClip(row);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rp.topMargin = gap;
                grid.addView(row, rp);
            }
            HomeApps.Entry e = list.get(i);
            View t = HomeUi.appTile(this, art.get(i)[0], art.get(i)[1], e.label);
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) t.getLayoutParams();
            if (i % COLS > 0) p.setMarginStart(gap);
            final int index = i;
            t.setOnFocusChangeListener((v, focused) -> {
                if (!focused) return;
                focusedPkg = e.pkg;
                Log.i(TAG, "all apps focus " + index);
            });
            t.setOnClickListener(v -> open(index));
            row.addView(t, p);
            tiles.add(t);
        }
        Log.i(TAG, "all apps " + list.size());
        // Before the layout of the new grid: the ScrollView keeps its scroll and, at its layout, moves only as far as
        // the tile needs to be fully in view (ScrollView.requestChildFocus defers to onLayout while the layout is dirty).
        if (focus >= 0) tiles.get(focus).requestFocus();
    }

    private void open(int index) {
        if (index < 0 || index >= entries.size()) return;
        HomeApps.Entry e = entries.get(index);
        Log.i(TAG, "all apps ok " + index + " " + e.pkg);
        try {
            startActivity(new Intent(Intent.ACTION_MAIN)
                    .addCategory(e.leanback ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                    .setClassName(e.pkg, e.activity)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (RuntimeException ex) {
            Log.w(TAG, "all apps start " + e.pkg + ": " + ex);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        View f = getCurrentFocus();
        int i = f == null ? -1 : tiles.indexOf(f);
        switch (k) {
            case KeyEvent.KEYCODE_BACK:
                if (!down) return true;
                finish();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (!down) return true;
                if (i < 0) {
                    if (!tiles.isEmpty()) tiles.get(0).requestFocus();
                    return true;
                }
                int n = i;
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) n = i + 1;
                else if (k == KeyEvent.KEYCODE_DPAD_LEFT) n = i - 1;
                else if (k == KeyEvent.KEYCODE_DPAD_DOWN) n = i + COLS;
                else n = i - COLS;
                if (k == KeyEvent.KEYCODE_DPAD_DOWN && n >= tiles.size() && i / COLS < (tiles.size() - 1) / COLS) {
                    n = tiles.size() - 1;      // the last row is shorter: its last tile
                }
                if (n >= 0 && n < tiles.size()) tiles.get(n).requestFocus();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0 && i >= 0) open(i);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }
}
