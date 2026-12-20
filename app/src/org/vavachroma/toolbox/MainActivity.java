package org.vavachroma.toolbox;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * One screen, three modes (intent extra "mode"): the menu, the device report, the list of launchable activities.
 * Everything is a list of rows, so the projector's remote (D-pad + OK) drives it.
 */
public class MainActivity extends Activity {

    /** A row: its text and what OK does (null: information only). */
    private static final class Row {
        final String text;
        final Runnable action;
        Row(String text, Runnable action) { this.text = text; this.action = action; }
        @Override public String toString() { return text; }
    }

    // Words that point to what we look for: the power-off prompt, CEC, debugging, hidden factory menus
    private static final String[] INTERESTING = {"power", "shutdown", "standby", "cec", "hdmi", "debug", "develop",
            "adb", "factory", "engineer", "hidden", "secret", "test", "vava", "eshare", "setting"};

    private final List<Row> rows = new ArrayList<>();
    private String report = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String mode = getIntent().getStringExtra("mode");
        if ("report".equals(mode)) buildReport();
        else if ("activities".equals(mode)) buildActivities(false);
        else if ("interesting".equals(mode)) buildActivities(true);
        else buildMenu();
        show();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Menu
    // ---------------------------------------------------------------------------------------------------------
    private void buildMenu() {
        setTitle("Chroma Toolbox");
        rows.add(new Row("1. About device: press \"Build number\" 7 times (turns on developer options)",
                () -> open(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                        "com.android.settings/.Settings$DeviceInfoSettingsActivity",
                        "com.android.tv.settings/.about.AboutActivity")));
        rows.add(new Row("2. Developer options: turn on \"USB debugging\"",
                () -> open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                        "com.android.settings/.Settings$DevelopmentSettingsDashboardActivity",
                        "com.android.settings/.Settings$DevelopmentSettingsActivity",
                        "com.android.settings/.DevelopmentSettings",
                        "com.android.tv.settings/.system.development.DevelopmentActivity")));
        rows.add(new Row("Back up to USB (do this before installing another system)",
                () -> startActivity(new Intent(this, BackupActivity.class))));
        rows.add(new Row("3. Full Android settings (the ones VAVA hides)",
                () -> open(new Intent(Settings.ACTION_SETTINGS),
                        "com.android.settings/.Settings", "com.android.tv.settings/.MainSettings")));
        rows.add(new Row("4. Device report (and save it to the USB stick)", () -> mode("report")));
        rows.add(new Row("5. Interesting activities (power, CEC, HDMI, debug, factory, VAVA…)", () -> mode("interesting")));
        rows.add(new Row("6. All launchable activities", () -> mode("activities")));
        if (CecStandby.needed()) {
            rows.add(new Row("7. Turn off with the HDMI source (CEC standby) + keep Custom brightness: start / check"
                    + " (also starts by itself when the projector boots)", this::startCecStandby));
        }
        rows.add(new Row("", null));
        rows.add(new Row("State: " + adbState(), null));
        rows.add(new Row("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") · " + Build.MANUFACTURER
                + " " + Build.MODEL + " · " + Build.HARDWARE, null));
    }

    private String adbState() {
        int dev = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
        int adb = Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0);
        String tcp = prop("service.adb.tcp.port");
        if (tcp.isEmpty()) tcp = prop("persist.adb.tcp.port");
        return "developer options " + (dev != 0 ? "ON" : "off") + " · ADB debugging "
                + (adb != 0 ? "ON" : "off") + " · network ADB "
                + (tcp.isEmpty() || "0".equals(tcp) ? "no" : localIp() + ":" + tcp);
    }

    /** The projector's IPv4 address on the local network (what the root kit asks for), "?" if none. */
    private static String localIp() {
        try {
            for (java.net.NetworkInterface ni : Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return "?";
    }

    /** Starts the CEC standby watcher through the local ADB (network: off the UI thread). */
    private void startCecStandby() {
        toast("CEC watcher…");
        new Thread(() -> {
            String msg;
            try {
                msg = "CEC watcher: " + CecStandby.start(getApplicationContext()).trim();
            } catch (Exception e) {
                msg = "CEC watcher failed: " + e.getMessage() + " (is USB debugging on?)";
            }
            final String m = msg;
            runOnUiThread(() -> toast(m));
        }).start();
    }

    private void mode(String m) {
        startActivity(new Intent(this, MainActivity.class).putExtra("mode", m));
    }

    /** Opens the screen: the standard intent first, then known component names (Android phone and TV settings). */
    private void open(Intent first, String... components) {
        List<Intent> tries = new ArrayList<>();
        tries.add(first);
        for (String c : components) tries.add(new Intent().setComponent(ComponentName.unflattenFromString(c)));
        StringBuilder errors = new StringBuilder();
        for (Intent i : tries) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                errors.append(e.getClass().getSimpleName()).append(' ');
            }
        }
        toast("Screen not found or not allowed on this device (" + errors.toString().trim() + ")");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Report
    // ---------------------------------------------------------------------------------------------------------
    private void buildReport() {
        setTitle("Report");
        StringBuilder r = new StringBuilder();
        r.append("Chroma Toolbox report ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())).append("\n\n");
        r.append("== Build ==\n");
        r.append("MANUFACTURER=").append(Build.MANUFACTURER).append("\nBRAND=").append(Build.BRAND)
                .append("\nMODEL=").append(Build.MODEL).append("\nDEVICE=").append(Build.DEVICE)
                .append("\nPRODUCT=").append(Build.PRODUCT).append("\nBOARD=").append(Build.BOARD)
                .append("\nHARDWARE=").append(Build.HARDWARE).append("\nFINGERPRINT=").append(Build.FINGERPRINT)
                .append("\nDISPLAY=").append(Build.DISPLAY).append("\nTYPE=").append(Build.TYPE)
                .append("\nTAGS=").append(Build.TAGS).append("\nRELEASE=").append(Build.VERSION.RELEASE)
                .append(" SDK=").append(Build.VERSION.SDK_INT).append("\nSECURITY_PATCH=").append(Build.VERSION.SECURITY_PATCH)
                .append("\n\n== State ==\n").append(adbState()).append("\n\n");
        r.append("== Properties (getprop) ==\n").append(run("getprop")).append("\n");
        // Android settings tables: saving one report before and one after changing a picture setting shows where
        // the projector stores it (and whether it is written at all)
        for (String table : new String[]{"system", "secure", "global"}) {
            r.append("== Settings ").append(table).append(" ==\n").append(settingsTable(table)).append("\n");
        }
        r.append("== Packages ==\n");
        List<String> pk = new ArrayList<>();
        for (PackageInfo p : getPackageManager().getInstalledPackages(0))
            pk.add(p.packageName + " " + p.versionName + (p.applicationInfo != null && (p.applicationInfo.flags & 1) != 0 ? " [system]" : ""));
        Collections.sort(pk);
        for (String s : pk) r.append(s).append('\n');
        r.append("\n== Interesting activities ==\n");
        for (String a : activities(true)) r.append(a).append('\n');
        report = r.toString();

        rows.add(new Row(">> Save this report to the USB stick", this::saveReport));
        for (String line : report.split("\n")) rows.add(new Row(line, null));
    }

    private void saveReport() {
        // App-specific folder of each storage: writable without permission, including on the USB stick
        File[] dirs = getExternalFilesDirs(null);
        StringBuilder done = new StringBuilder();
        String name = "chroma-report-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
        for (File d : dirs) {
            if (d == null) continue;
            try {
                if (!d.exists() && !d.mkdirs()) continue;
                File f = new File(d, name);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(report.getBytes(StandardCharsets.UTF_8)); }
                done.append(f.getAbsolutePath()).append('\n');
            } catch (Exception e) {
                done.append("failed ").append(d.getAbsolutePath()).append(" : ").append(e.getMessage()).append('\n');
            }
        }
        toast(done.length() == 0 ? "No storage found" : "Written:\n" + done);
        rows.add(1, new Row("Written: " + done.toString().trim(), null));
        show();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Activities
    // ---------------------------------------------------------------------------------------------------------
    private void buildActivities(boolean interestingOnly) {
        setTitle(interestingOnly ? "Interesting activities" : "All activities");
        for (String a : activities(interestingOnly)) {
            final String comp = a;
            rows.add(new Row(a, () -> {
                try {
                    startActivity(new Intent().setComponent(ComponentName.unflattenFromString(comp)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) {
                    toast("Refused: " + e.getClass().getSimpleName());
                }
            }));
        }
        if (rows.isEmpty()) rows.add(new Row("No activity found", null));
    }

    /** Exported activities ("package/class"), interesting ones first. */
    private List<String> activities(boolean interestingOnly) {
        List<String> hit = new ArrayList<>(), rest = new ArrayList<>();
        for (PackageInfo p : getPackageManager().getInstalledPackages(PackageManager.GET_ACTIVITIES)) {
            if (p.activities == null) continue;
            for (ActivityInfo a : p.activities) {
                if (!a.exported || a.packageName.equals(getPackageName())) continue;
                String c = a.packageName + "/" + a.name;
                String low = c.toLowerCase(Locale.ROOT);
                boolean interesting = false;
                for (String w : INTERESTING) if (low.contains(w)) { interesting = true; break; }
                if (interesting) hit.add(c); else if (!interestingOnly) rest.add(c);
            }
        }
        Collections.sort(hit);
        Collections.sort(rest);
        hit.addAll(rest);
        return hit;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------
    private void show() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(18, 18, 24));
        root.setPadding(48, 32, 48, 32);
        TextView title = new TextView(this);
        title.setText(getTitle());
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setPadding(0, 0, 0, 16);
        root.addView(title);
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<Row>(this, android.R.layout.simple_list_item_1, rows) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView v = (TextView) super.getView(pos, convert, parent);
                Row r = getItem(pos);
                v.setTextColor(r.action != null ? Color.WHITE : Color.rgb(170, 170, 180));
                v.setTextSize(r.action != null ? 20 : 15);
                v.setGravity(Gravity.CENTER_VERTICAL);
                return v;
            }
        });
        list.setOnItemClickListener((AdapterView<?> a, View v, int pos, long id) -> {
            Runnable r = rows.get(pos).action;
            if (r != null) r.run();
        });
        list.setItemsCanFocus(false);
        // Highlight well visible from the sofa (the default one is a faint grey on this dark background)
        android.graphics.drawable.StateListDrawable sel = new android.graphics.drawable.StateListDrawable();
        sel.addState(new int[]{android.R.attr.state_focused}, new android.graphics.drawable.ColorDrawable(Color.rgb(30, 140, 120)));
        sel.addState(new int[]{android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(Color.rgb(30, 140, 120)));
        sel.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setSelector(sel);
        list.setDrawSelectorOnTop(false);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        list.requestFocus();
        // The first row that does something is selected from the start (remote: no touch mode)
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).action != null) { list.setSelection(i); break; }
    }

    /** Every row of content://settings/<table> as name=value (what the app may read). */
    private String settingsTable(String table) {
        StringBuilder s = new StringBuilder();
        try (android.database.Cursor c = getContentResolver().query(android.net.Uri.parse("content://settings/" + table),
                new String[]{"name", "value"}, null, null, null)) {
            if (c == null) return "(unreadable)\n";
            List<String> lines = new ArrayList<>();
            while (c.moveToNext()) lines.add(c.getString(0) + "=" + c.getString(1));
            Collections.sort(lines);
            for (String l : lines) s.append(l).append('\n');
        } catch (Exception e) {
            s.append("(").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage()).append(")\n");
        }
        return s.toString();
    }

    private String prop(String key) {
        String v = run("getprop " + key).trim();
        return v;
    }

    private static String run(String cmd) {
        StringBuilder out = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) out.append(l).append('\n');
            }
            p.waitFor();
        } catch (Exception e) {
            out.append("(").append(cmd).append(" : ").append(e.getMessage()).append(")\n");
        }
        return out.toString();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
