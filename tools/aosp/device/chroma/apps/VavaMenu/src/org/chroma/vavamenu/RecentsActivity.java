package org.chroma.vavamenu;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.UserHandle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Task manager, opened by pressing Home twice (Android 9's TV "recent apps" screen, which
 * Android 13's TV system UI no longer has). Left/right picks an app, OK opens it, Down closes
 * it (stops the app), Menu closes them all.
 */
public class RecentsActivity extends Activity {
    private static final String TAG = "VavaRecents";
    private LinearLayout row;
    private TextView hint;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Drawable cardBg() {
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(dp(12));
        on.setColor(0xFF2B3A55);
        on.setStroke(dp(3), 0xFFFFC233);
        GradientDrawable off = new GradientDrawable();
        off.setCornerRadius(dp(12));
        off.setColor(0xFF1C2433);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, off);
        return s;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xE0101520);
        TextView title = new TextView(this);
        title.setText(R.string.recents);
        title.setTextSize(28);
        title.setTextColor(0xFFFFFFFF);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(24), dp(32), dp(24), dp(32));
        scroll.addView(row);
        root.addView(scroll, new LinearLayout.LayoutParams(-2, -2));
        hint = new TextView(this);
        hint.setTextSize(18);
        hint.setTextColor(0xFFB0B8C8);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    /** Recent app tasks, newest first, without home screens and this screen. */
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
            card.setBackground(cardBg());
            card.setPadding(dp(16), dp(16), dp(16), dp(16));
            ImageView icon = new ImageView(this);
            TextView label = new TextView(this);
            label.setTextColor(0xFFFFFFFF);
            label.setTextSize(18);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(2);
            try {
                icon.setImageDrawable(pm.getApplicationIcon(p));
                label.setText(pm.getApplicationLabel(pm.getApplicationInfo(p, 0)));
            } catch (PackageManager.NameNotFoundException e) {
                label.setText(p);
            }
            card.addView(icon, new LinearLayout.LayoutParams(dp(96), dp(96)));
            card.addView(label, new LinearLayout.LayoutParams(dp(180), -2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(212), dp(200));
            lp.setMargins(dp(12), 0, dp(12), 0);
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

    /** Closes the app: removes its task and stops it, as Android 9's recents screen did. */
    private void close(int taskId, String p) {
        try {
            ActivityTaskManager.getService().removeTask(taskId);
        } catch (Exception e) {
            Log.w(TAG, "cannot remove task " + taskId, e);
        }
        try {
            getSystemService(ActivityManager.class).forceStopPackage(p);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot stop " + p, e);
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
