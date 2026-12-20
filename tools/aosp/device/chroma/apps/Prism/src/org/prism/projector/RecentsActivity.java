package org.prism.projector;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.UserHandle;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import org.prism.projector.core.RecentsStop;

/**
 * Recent apps, opened by pressing Home twice (Android 9's TV "recent apps" screen, which Android 13's TV system UI no
 * longer has; our frameworks patch, PhoneWindowManager, sends {@code org.prism.projector.RECENTS} to this package).
 * Moved here from VavaMenu, which is no longer in the image; same behaviour, in Prism's glass look: one glass bar over
 * the picture with a card per recent app. Left/right picks an app, OK opens it, Down closes it (removes its task and
 * stops the app, never a protected one: {@link RecentsStop}), Menu closes them all.
 */
public class RecentsActivity extends Activity {
    private static final String TAG = "PrismRecents";
    private LinearLayout row;
    private TextView hint;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = Ui.root(this);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(bar, Ui.PANEL_RADIUS);
        Ui.noClip(bar);
        bar.setPadding(Ui.px(this, 32), Ui.px(this, 24), Ui.px(this, 32), Ui.px(this, 28));
        TextView title = Ui.title(this, getText(R.string.recents_title));
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(this, 80)));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(HorizontalScrollView.OVER_SCROLL_NEVER);
        Ui.noClip(scroll);
        row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.px(this, 12), Ui.px(this, 20), Ui.px(this, 12), Ui.px(this, 20));
        Ui.noClip(row);
        scroll.addView(row);
        bar.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        hint = new TextView(this);
        hint.setTextColor(Ui.INK_DIM);
        Ui.text(hint, 26);
        hint.setGravity(Gravity.CENTER);
        bar.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        int g = Ui.px(this, Ui.EDGE_GAP);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.setMargins(g, g, g, g);
        root.addView(bar, lp);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    /** Recent app tasks, newest first, without home screens and this app. */
    private List<ActivityManager.RecentTaskInfo> tasks() {
        List<ActivityManager.RecentTaskInfo> out = new ArrayList<>();
        PackageManager pm = getPackageManager();
        List<String> homes = new ArrayList<>();
        for (ResolveInfo r : pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) {
            homes.add(r.activityInfo.packageName);
        }
        try {
            for (ActivityManager.RecentTaskInfo t : ActivityTaskManager.getInstance().getRecentTasks(
                    30, ActivityManager.RECENT_IGNORE_UNAVAILABLE, UserHandle.myUserId())) {
                String p = pkg(t);
                if (p == null || p.equals(getPackageName()) || homes.contains(p)) continue;
                out.add(t);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot read recent tasks", e);
        }
        return out;
    }

    private static String pkg(ActivityManager.RecentTaskInfo t) {
        if (t.baseActivity != null) return t.baseActivity.getPackageName();
        if (t.baseIntent != null && t.baseIntent.getComponent() != null) {
            return t.baseIntent.getComponent().getPackageName();
        }
        return null;
    }

    private void refresh() {
        row.removeAllViews();
        PackageManager pm = getPackageManager();
        List<ActivityManager.RecentTaskInfo> list = tasks();
        for (ActivityManager.RecentTaskInfo t : list) {
            String p = pkg(t);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setFocusable(true);
            card.setClickable(true);
            card.setBackground(Ui.focusBg(this, Ui.fx(this, 28), Ui.FILL));
            card.setStateListAnimator(Ui.focusScale(card, Ui.TILE_SCALE));
            card.setPadding(Ui.px(this, 20), Ui.px(this, 20), Ui.px(this, 20), Ui.px(this, 20));
            ImageView icon = new ImageView(this);
            TextView label = new TextView(this);
            label.setTextColor(Ui.rowInk());
            label.setDuplicateParentStateEnabled(true);
            Ui.text(label, 28, 500);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(2);
            try {
                icon.setImageDrawable(pm.getApplicationIcon(p));
                label.setText(pm.getApplicationLabel(pm.getApplicationInfo(p, 0)));
            } catch (PackageManager.NameNotFoundException e) {
                label.setText(p);
            }
            card.addView(icon, new LinearLayout.LayoutParams(Ui.px(this, 144), Ui.px(this, 144)));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Ui.px(this, 260), ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.topMargin = Ui.px(this, 16);
            card.addView(label, tp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.px(this, 300), Ui.px(this, 300));
            lp.setMargins(Ui.px(this, 12), 0, Ui.px(this, 12), 0);
            final int id = t.persistentId;
            card.setOnClickListener(v -> open(id));
            card.setOnKeyListener((v, code, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DEL) {
                    int at = row.indexOfChild(v);
                    close(id, p);
                    refresh();
                    focus(Math.min(at, row.getChildCount() - 1));
                    return true;
                }
                return false;
            });
            row.addView(card, lp);
        }
        hint.setText(list.isEmpty() ? getString(R.string.recents_none) : getString(R.string.recents_hint));
        focus(0);
    }

    private void focus(int i) {
        if (i >= 0 && i < row.getChildCount()) row.getChildAt(i).requestFocus();
    }

    private void open(int taskId) {
        try {
            ActivityTaskManager.getService().startActivityFromRecents(taskId, null);
        } catch (Exception e) {
            Log.w(TAG, "cannot open task " + taskId, e);
        }
        finish();
    }

    /**
     * Closes the app: removes its task and, for an ordinary user app only, stops it, as Android 9's recents screen
     * did. Persistent and system-uid apps, LiveTV, VAVA's services, Alexa, MediaTek's TV stack, the screen-sharing
     * receivers and Prism keep running (task removed only; {@link RecentsStop}).
     */
    private void close(int taskId, String p) {
        try {
            ActivityTaskManager.getService().removeTask(taskId);
        } catch (Exception e) {
            Log.w(TAG, "cannot remove task " + taskId, e);
        }
        if (!mayForceStop(p)) {
            Log.i(TAG, "task removed, app kept running: " + p);
            return;
        }
        try {
            getSystemService(ActivityManager.class).forceStopPackage(p);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot stop " + p, e);
        }
    }

    private boolean mayForceStop(String p) {
        if (p == null) return false;
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(p, 0);
            return RecentsStop.mayForceStop(p, true, (ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0, ai.uid);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_MENU) {
            for (ActivityManager.RecentTaskInfo t : tasks()) close(t.persistentId, pkg(t));
            refresh();
            return true;
        }
        return super.onKeyDown(code, ev);
    }
}
