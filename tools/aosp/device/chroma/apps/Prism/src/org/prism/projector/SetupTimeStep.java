package org.prism.projector;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.icu.text.TimeZoneFormat;
import android.icu.text.TimeZoneNames;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;

import org.prism.projector.core.GeneralClockSession;
import org.prism.projector.core.SetupZones;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Setup step 5 (mockup 10): Time Zone Setting. The full list of the platform's zones grouped by UTC offset, the zone in
 * force first selected (green dot); OK on a row only moves the dot. The 24-hour switch starts at the current setting
 * ({@code DateFormat.is24HourFormat}) and writes like General does ({@link GeneralClockSession}); in a dry run it only
 * logs. Complete hands the chosen zone to the activity, which runs the end writes.
 */
final class SetupTimeStep implements SetupStep {
    private static final String TAG = HardwareGuard.TAG;
    private static final int ROW = 68;

    private final SetupActivity host;
    private final FrameLayout page;
    private final ListView list;
    private List<String> ids = new ArrayList<>();
    private List<CharSequence> names = new ArrayList<>(), gmts = new ArrayList<>();
    private String chosen;               // the zone Complete writes: the one in force until another row is chosen
    private String selected;             // the row that carries the dot (the canonical twin of an alias zone in force)
    private boolean loaded, wantFocus;
    private final SetupNetworkUi.Row clockRow;
    private final SetupNetworkUi.Switch sw;
    private final View complete;
    private final GeneralClockSession clock;
    private boolean on, first = true;

    SetupTimeStep(SetupActivity host) {
        this.host = host;
        final android.content.Context c = host;
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.general_zone_title)), 96, 176, -1, -1);
        chosen = TimeZone.getDefault().getID();
        selected = chosen;

        LinearLayout zonePanel = SetupNetworkUi.panel(c);
        list = new ListView(c);
        list.setDivider(new InsetDrawable(new ColorDrawable(0x12FFFFFF), Ui.px(c, 26), 0, Ui.px(c, 26), 0));
        list.setDividerHeight(Math.max(1, Ui.px(c, 1)));
        list.setItemsCanFocus(true);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setSelector(new ColorDrawable(0));
        list.setAdapter(new Adapter());
        zonePanel.addView(list, new LinearLayout.LayoutParams(-1, Ui.px(c, 7 * ROW + 6)));
        zonePanel.setClipChildren(true);
        SetupUi.place(c, page, zonePanel, 96, 300, 1000, 503);

        clock = new GeneralClockSession(host.settings());
        on = clock.open(DateFormat.is24HourFormat(c));
        LinearLayout clockPanel = SetupNetworkUi.panel(c);
        clockRow = new SetupNetworkUi.Row(c, null, c.getText(R.string.general_clock24));
        sw = new SetupNetworkUi.Switch(c);
        sw.set(on);
        clockRow.add(sw, 64, 36);
        clockRow.value.setVisibility(View.GONE);
        clockRow.setOnClickListener(v -> toggle());
        clockPanel.addView(clockRow);
        SetupUi.place(c, page, clockPanel, 1160, 300, 664, -1);

        LinearLayout pills = SetupUi.pills(c, page);
        load();                                          // the labels are built off the main thread
        complete = SetupUi.pill(c, c.getText(R.string.setup_complete));
        complete.setOnClickListener(v -> host.finishSetup(chosen));
        SetupUi.addPill(c, pills, complete);
    }

    private static String canonical(String id) {
        String k = android.icu.util.TimeZone.getCanonicalID(id);
        return k == null ? id : k;
    }

    /** The zones to offer, grouped by offset, with their city names and GMT texts: built on a worker thread. */
    private void load() {
        final String current = chosen;
        new Thread(() -> {
            Locale loc = Locale.getDefault();
            final long now = System.currentTimeMillis();
            List<String> choice = SetupZones.choosable(java.util.Arrays.asList(TimeZone.getAvailableIDs()),
                    SetupTimeStep::canonical, current);
            List<SetupZones.Group> groups = SetupZones.groups(choice, id -> TimeZone.getTimeZone(id).getOffset(now));
            TimeZoneNames tzn = TimeZoneNames.getInstance(loc);
            TimeZoneFormat fmt = TimeZoneFormat.getInstance(loc);
            Date d = new Date(now);
            final List<String> i2 = new ArrayList<>();
            final List<CharSequence> n2 = new ArrayList<>(), g2 = new ArrayList<>();
            for (SetupZones.Group g : groups) {
                for (String id : g.ids) {
                    String name = tzn.getExemplarLocationName(id);
                    if (name == null || name.isEmpty()) name = id.substring(id.lastIndexOf('/') + 1).replace('_', ' ');
                    i2.add(id);
                    n2.add(name);
                    g2.add(GeneralZones.gmtText(fmt, loc, TimeZone.getTimeZone(id), d));
                }
            }
            final String row = SetupZones.rowFor(i2, SetupTimeStep::canonical, current);
            page.post(() -> {
                ids = i2;
                names = n2;
                gmts = g2;
                selected = row;
                loaded = true;
                ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                if (wantFocus) focusCurrent();
            });
        }, "setup-zones").start();
    }

    private void toggle() {
        on = !on;
        sw.set(on);
        if (host.dryRun()) {
            Log.i(TAG, "setup dry clock24=" + on);
        } else {
            boolean ok = clock.set(on);
            Log.i(TAG, "setup write clock24=" + on + " ok=" + ok);
        }
    }

    private int indexOfChosen() {
        return Math.max(0, ids.indexOf(selected));
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return ids.size(); }
        @Override public Object getItem(int i) { return ids.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            SetupNetworkUi.Row r = old instanceof SetupNetworkUi.Row ? (SetupNetworkUi.Row) old : null;
            if (r == null) {
                r = new SetupNetworkUi.Row(host, null, "");
                r.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(host, ROW)));
                r.add(SetupNetworkUi.dot(host, Ui.GREEN, 12), 12, 12);
            }
            r.name.setText(names.get(i));
            r.value.setText(gmts.get(i));
            r.right.getChildAt(1).setVisibility(ids.get(i).equals(selected) ? View.VISIBLE : View.GONE);
            final String id = ids.get(i);
            r.setOnClickListener(v -> {
                chosen = id;
                selected = id;
                ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
            });
            return r;
        }
    }

    @Override public View view() { return page; }

    @Override public void shown() {
        if (!first) return;
        first = false;
        wantFocus = true;
        if (loaded) focusCurrent();
    }

    /** First selection: the zone in force, a few rows from the top, focused. */
    private void focusCurrent() {
        wantFocus = false;
        final int at = indexOfChosen();
        list.post(() -> {
            list.setSelectionFromTop(at, Ui.px(host, ROW) * 3);
            list.post(() -> {
                View v = list.getChildAt(at - list.getFirstVisiblePosition());
                if (v != null) v.requestFocus(); else list.requestFocus();
            });
        });
    }

    @Override public void hidden() { }

    @Override public boolean key(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        View f = page.findFocus();
        boolean inList = f != null && f.getParent() == list;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (inList) { clockRow.requestFocus(); return true; }
                if (f == clockRow) { complete.requestFocus(); return true; }
                return f == complete;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (f == clockRow) { focusList(); return true; }
                if (f == complete) { clockRow.requestFocus(); return true; }
                return inList;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (f == clockRow) { complete.requestFocus(); return true; }
                return f == complete;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (f == complete) { clockRow.requestFocus(); return true; }
                return f == clockRow;
            default: return false;
        }
    }

    private void focusList() {
        int at = indexOfChosen();
        View v = list.getChildAt(at - list.getFirstVisiblePosition());
        if (v == null) v = list.getChildAt(0);
        if (v != null) v.requestFocus(); else list.requestFocus();
    }
}
