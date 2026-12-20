package org.prism.projector;

import android.app.Activity;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextClock;

import org.prism.projector.core.GeneralStore;
import org.prism.projector.core.HomeApps;
import org.prism.projector.core.HomeStartGuard;
import org.prism.projector.core.SetupDone;
import org.prism.projector.core.HomeTools;
import org.prism.projector.core.InputBar;
import org.prism.projector.core.InputIds;
import org.prism.projector.core.InputSwitchSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prism Home (mockup v3): a full-screen page, not an overlay. Top bar (wordmark; network, Bluetooth, clock), then
 * three rows: Inputs (read from {@link TvInputManager} into {@link InputBar} exactly as {@link InputsActivity} does,
 * with a callback while started), Apps ({@link HomeApps#row}, at most 8, then "All apps") and Tools
 * ({@link HomeTools#visible}). D-pad: LEFT/RIGHT along a row and on to the next/previous row at its ends (the first and last tiles stop), UP/DOWN to the nearest tile by x in the next row that
 * has tiles. OK on an input goes through {@link InputSwitchSession} and starts LiveTV as the bar does; Back does
 * nothing; Home again (onNewIntent) puts the focus back on the playing input.
 *
 * <p>Crash guard: {@link HomeStartGuard#started} in onCreate, {@link HomeStartGuard#drawn} on the first drawn frame.
 * Log lines (tag Prism): {@code home focus KIND INDEX}, {@code home apps N (usage: ...)}, {@code home ok KIND INDEX}.
 */
public class HomeActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    private static final String TV_PKG = "com.mediatek.wwtv.tvcenter";
    private static final String TV_MAIN = "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity";
    private static final int MAX_APPS = 8;
    private static final long USAGE_WINDOW_MS = 90L * 24 * 60 * 60 * 1000;

    private static final int K_INPUT = 0, K_APP = 1, K_ALL = 2, K_TOOL = 3, K_CARD = 4;
    private static final String[] KIND = {"input", "app", "all", "tool", "music"};

    private GeneralStore store;
    private TvInputManager tim;
    private TvInputManager.TvInputCallback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean usageLogged;

    private InputBar bar;
    private HomeUi.InputTile[] inputTiles = new HomeUi.InputTile[0];
    private LinearLayout inputsRow, appsRow, toolsRow;
    private HorizontalScrollView appsScroll;
    private final List<HomeApps.Entry> appEntries = new ArrayList<>();
    private final List<HomeTools.Tool> tools = new ArrayList<>();
    private String storePkg;
    private HomeUi.Glyph net, bt;
    private int appsGeneration;
    private HomeUi.NowCard card;
    private MediaSessionManager sessions;
    private MediaController music;
    private boolean sessionsListening;

    // ---------------------------------------------------------------------------------------------------------
    // Life cycle
    // ---------------------------------------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SettingsStore(getApplicationContext().getContentResolver());
        final HomeStartGuard guard = new HomeStartGuard(store);
        guard.started(versionCode());
        tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        build();
        final View root = getWindow().getDecorView();
        root.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
            private boolean done;

            @Override
            public void onDraw() {
                if (done) return;
                done = true;
                final ViewTreeObserver.OnDrawListener self = this;
                main.post(() -> {
                    guard.drawn();
                    disableFinishedSetup();
                    if (root.getViewTreeObserver().isAlive()) root.getViewTreeObserver().removeOnDrawListener(self);
                });
            }
        });
        fillTools();
        focusPlaying();
    }

    /**
     * First drawn frame: when the first setup is done ({@code prism_setup_done} = 1) but its HOME activity is still enabled
     * (the system image enabled it at boot, or setup's own disable never ran), switch it off for good. DONT_KILL_APP; the
     * component is only touched while it is explicitly enabled.
     */
    private void disableFinishedSetup() {
        try {
            if (!SetupDone.isDone(store)) return;
            final ComponentName setup = new ComponentName(this, SetupActivity.class);
            if (getPackageManager().getComponentEnabledSetting(setup) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return;
            getPackageManager().setComponentEnabledSetting(setup, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
            Log.i(TAG, "home: setup was done, SetupActivity disabled");
        } catch (RuntimeException e) {
            Log.w(TAG, "home: setup not disabled: " + e);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        startInputs();
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
        IntentFilter sf = new IntentFilter();
        sf.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        sf.addAction(WifiManager.RSSI_CHANGED_ACTION);
        sf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        sf.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        registerReceiver(status, sf);
        refreshStatus();
        loadApps();
        fillTools();
        startMusicCard();
    }

    @Override
    protected void onStop() {
        new HomeStartGuard(store).stopped();     // covered before the first frame is not a failed start
        stopInputs();
        stopMusicCard();
        try { unregisterReceiver(packages); } catch (RuntimeException ignored) { }
        try { unregisterReceiver(status); } catch (RuntimeException ignored) { }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    /** Home pressed again (singleTask): back to the playing input, Apps row scrolled home. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (appsScroll != null) appsScroll.scrollTo(0, 0);
        focusPlaying();
    }

    @Override
    public void onBackPressed() {
        // Back on Home does nothing, as on VAVA.
    }

    private int versionCode() {
        try {
            return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return 0;
        }
    }

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            forgetArt(i.getData() == null ? null : i.getData().getSchemeSpecificPart());
            loadApps();
            fillTools();
        }
    };

    private final BroadcastReceiver status = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            refreshStatus();
        }
    };

    // ---------------------------------------------------------------------------------------------------------
    // Layout (1080p px; margins 96, top bar at 56, rows at 232 / 510 / 804, titles 52 above)
    // ---------------------------------------------------------------------------------------------------------

    private void build() {
        FrameLayout root = new FrameLayout(this);
        Ui.noClip(root);
        root.addView(new HomeUi.Glow(this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int m = Ui.px(this, 96);

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new HomeUi.Wordmark(this));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        net = new HomeUi.Glyph(this, HomeUi.G_WIFI, Ui.INK, 2f);
        bt = new HomeUi.Glyph(this, HomeUi.G_BT, Ui.INK, 2f);
        int icon = Ui.px(this, 34), gap = Ui.px(this, 28);
        top.addView(net, new LinearLayout.LayoutParams(icon, icon));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(icon, icon);
        bp.setMarginStart(gap);
        top.addView(bt, bp);
        TextClock clock = new TextClock(this);
        clock.setTextColor(Ui.INK);
        Ui.text(clock, 30, 500);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.setMarginStart(gap);
        top.addView(clock, cp);
        card = new HomeUi.NowCard(this);
        top.addView(card.view);
        card.view.setTag(new int[] {K_CARD, 0});
        card.view.setOnFocusChangeListener((v, focused) -> {
            if (focused) Log.i(TAG, "home focus music 0");
        });
        card.view.setOnClickListener(v -> ok(K_CARD, 0));
        place(root, top, m, 56, ViewGroup.LayoutParams.MATCH_PARENT, 64, m);

        // Rows
        place(root, HomeUi.rowTitle(this, R.string.home_inputs), m, 180, ViewGroup.LayoutParams.WRAP_CONTENT, -1, 0);
        inputsRow = row();
        place(root, inputsRow, m, 232, ViewGroup.LayoutParams.WRAP_CONTENT, 170, 0);

        place(root, HomeUi.rowTitle(this, R.string.home_apps), m, 458, ViewGroup.LayoutParams.WRAP_CONTENT, -1, 0);
        appsRow = row();
        appsScroll = new HorizontalScrollView(this);
        appsScroll.setHorizontalScrollBarEnabled(false);
        appsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        appsScroll.setSmoothScrollingEnabled(true);
        appsScroll.setFillViewport(false);
        int pad = Ui.px(this, 20);
        appsScroll.setPadding(m, pad, m, pad);
        Ui.noClip(appsScroll);
        appsScroll.addView(appsRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(this, 180) + 2 * pad);
        sp.topMargin = Ui.px(this, 510) - pad;
        root.addView(appsScroll, sp);

        place(root, HomeUi.rowTitle(this, R.string.home_tools), m, 752, ViewGroup.LayoutParams.WRAP_CONTENT, -1, 0);
        toolsRow = row();
        place(root, toolsRow, m, 804, ViewGroup.LayoutParams.WRAP_CONTENT, 112, 0);

        setContentView(root);

        // Inputs: one tile per bar input (VAVA's order, USB last); text and dots come in onStart.
        bar = new InputBar(true);
        List<InputBar.Tile> tiles = bar.tiles();
        inputTiles = new HomeUi.InputTile[tiles.size()];
        for (int i = 0; i < tiles.size(); i++) {
            int n = tiles.get(i).number;
            int glyph = n == InputIds.AV ? HomeUi.G_AV : n == InputIds.USB ? HomeUi.G_USB : HomeUi.G_HDMI;
            inputTiles[i] = new HomeUi.InputTile(this, n, glyph);
            add(inputsRow, inputTiles[i].view, K_INPUT, i);
        }
        drawInputs();
        setApps(new ArrayList<>(), new HashMap<>());
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(r);
        return r;
    }

    /** Adds {@code v} at (x, y) in 1080p px; {@code w}/{@code h} 1080p px or a LayoutParams constant (-1 h = wrap). */
    private void place(FrameLayout root, View v, int x, int y, int w, int h, int rightMargin) {
        int pw = w < 0 ? w : Ui.px(this, w);
        int ph = h == -1 ? ViewGroup.LayoutParams.WRAP_CONTENT : Ui.px(this, h);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(pw, ph, Gravity.TOP | Gravity.START);
        p.leftMargin = x;
        p.topMargin = Ui.px(this, y);
        p.rightMargin = rightMargin;
        root.addView(v, p);
    }

    /** Adds a tile to a row (28 apart), tagged with its kind and index for the key walk and the focus log. */
    private void add(LinearLayout row, final View tile, final int kind, final int index) {
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) tile.getLayoutParams();
        if (row.getChildCount() > 0) p.setMarginStart(Ui.px(this, 28));
        tile.setTag(new int[] {kind, index});
        tile.setOnFocusChangeListener((v, focused) -> {
            if (kind == K_INPUT && index < inputTiles.length) inputTiles[index].focusChanged(focused);
            if (focused) Log.i(TAG, "home focus " + KIND[kind] + " " + index);
        });
        tile.setOnClickListener(v -> ok(kind, index));
        row.addView(tile, p);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Top bar status
    // ---------------------------------------------------------------------------------------------------------

    private void refreshStatus() {
        int kind = HomeUi.G_WIFI, level = 0;
        boolean dim = true;
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                kind = HomeUi.G_ETHERNET;
                dim = false;
            } else if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiManager wm = getSystemService(WifiManager.class);
                WifiInfo wi = wm.getConnectionInfo();
                int max = Math.max(1, wm.getMaxSignalLevel());
                int l = wi == null ? 0 : wm.calculateSignalLevel(wi.getRssi());
                level = Math.max(1, Math.round(3f * l / max));
                dim = false;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "home network status: " + e);
        }
        net.set(kind, level, dim);
        boolean on = false;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            on = a != null && a.isEnabled();
        } catch (RuntimeException e) {
            Log.w(TAG, "home bluetooth status: " + e);
        }
        bt.set(HomeUi.G_BT, 3, !on);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Inputs (as InputsActivity reads them)
    // ---------------------------------------------------------------------------------------------------------

    private int stateOf(String tifId) {
        try {
            return tim.getInputState(tifId);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private void startInputs() {
        if (tim == null) return;
        if (callback != null) tim.unregisterCallback(callback);
        callback = new TvInputManager.TvInputCallback() {
            @Override
            public void onInputStateChanged(String inputId, int state) {
                if (bar != null && bar.setState(inputId, state)) drawInputs();
            }

            // A CEC device (a streamer waking) or a port can register after Home read the list (inputs are added
            // late at start-up): read the whole list again, or its port stays "No signal" with no CEC device and
            // a press is refused although selecting the input would wake the device.
            @Override
            public void onInputAdded(String inputId) {
                refillInputs("added " + inputId);
            }

            @Override
            public void onInputRemoved(String inputId) {
                refillInputs("removed " + inputId);
            }

            @Override
            public void onInputUpdated(String inputId) {
                refillInputs("updated " + inputId);
            }
        };
        tim.registerCallback(callback, main);
        fillInputs();
        drawInputs();
    }

    private void refillInputs(String why) {
        if (callback == null) return;   // stopped meanwhile
        Log.i(TAG, "home inputs refill: " + why);
        fillInputs();
        drawInputs();
    }

    private void stopInputs() {
        if (tim != null && callback != null) tim.unregisterCallback(callback);
        callback = null;
    }

    /** Copied from InputsActivity.fill(): custom labels, CEC devices (inputs whose parent is a port), states. */
    private void fillInputs() {
        bar = new InputBar(true);
        for (int n : InputIds.BAR) bar.setState(InputIds.tifId(n), stateOf(InputIds.tifId(n)));
        List<TvInputInfo> list;
        try {
            list = tim.getTvInputList();
        } catch (RuntimeException e) {
            Log.w(TAG, "home inputs: " + e);
            return;
        }
        for (TvInputInfo info : list) {
            String id = info.getId();
            CharSequence custom = info.loadCustomLabel(this);
            if (InputIds.number(id) != InputIds.NONE) {
                bar.setCustomLabel(id, custom == null ? null : custom.toString());
                continue;
            }
            String parent = info.getParentId();
            if (parent != null && InputIds.number(parent) != InputIds.NONE) {
                CharSequence name = custom != null ? custom : info.loadLabel(this);
                bar.setCecDevice(parent, id, name == null ? null : name.toString(), stateOf(id));
            }
        }
    }

    /** The playing input's number: general_last_channel, where 0 (LiveTV's default, VAVA's wizard) is HDMI 1. */
    private int lastChannel() {
        return playingInput(GeneralStore.intOf(store.get(GeneralStore.GLOBAL, InputSwitchSession.LAST), InputIds.NONE));
    }

    /** general_last_channel 0 counts as HDMI 1 (HW7); any other value is the input number as written. */
    static int playingInput(int lastChannel) {
        return lastChannel == 0 ? InputIds.HDMI1 : lastChannel;
    }

    /** Name; sub-line = VAVA's port name under a custom/CEC name, "No signal" when not connected; dot = playing. */
    private void drawInputs() {
        int last = lastChannel();
        List<InputBar.Tile> tiles = bar.tiles();
        for (int i = 0; i < inputTiles.length && i < tiles.size(); i++) {
            InputBar.Tile t = tiles.get(i);
            String port = InputIds.vavaName(t.number);
            boolean noSignal = t.number != InputIds.USB && !t.connected;
            String sub = noSignal ? getString(R.string.home_no_signal)
                    : (t.name != null && !t.name.equals(port) ? port : null);
            inputTiles[i].bind(t.name, sub, t.number == last && t.number != InputIds.USB, noSignal);
        }
    }

    /** The playing input's tile (general_last_channel), else InputBar's first focus. */
    private void focusPlaying() {
        int last = lastChannel();
        int focus = bar.firstFocus(last);
        for (int i = 0; i < inputTiles.length; i++) if (inputTiles[i].number == last) focus = i;
        if (focus >= 0 && focus < inputTiles.length) inputTiles[focus].view.requestFocus();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Apps
    // ---------------------------------------------------------------------------------------------------------

    private static String key(String pkg, String activity) {
        return pkg + "/" + activity;
    }

    /** An app tile's picture: its banner, else its icon (either may be null). */
    private static final class Art {
        final Drawable banner, icon;

        Art(Drawable banner, Drawable icon) {
            this.banner = banner;
            this.icon = icon;
        }
    }

    /**
     * Banners and icons by pkg/activity, kept in memory so Home reads nothing from storage but the list; a package
     * broadcast drops that package's entries.
     */
    private final Map<String, Art> artCache = new ConcurrentHashMap<>();

    private void forgetArt(String pkg) {
        if (pkg == null) return;
        for (String k : new ArrayList<>(artCache.keySet())) if (k.startsWith(pkg + "/")) artCache.remove(k);
    }

    /** The packages the Tools row opens (the store HomeTools picks; Files is Prism's own): not repeated in Apps. */
    private Set<String> toolPackages() {
        Set<String> have = installedToolPackages();
        Set<String> r = new HashSet<>();
        String store = HomeTools.storePackage(have);
        if (store != null) r.add(store);
        return r;
    }

    /** Reads the apps and last use on the worker (art from the cache, loaded once); the newest load wins. */
    private void loadApps() {
        final int gen = ++appsGeneration;
        final PackageManager pm = getPackageManager();
        try {
            worker.execute(() -> {
                List<HomeApps.Entry> all = new ArrayList<>();
                Map<String, ResolveInfo> infos = new HashMap<>();
                collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, true, all, infos);
                collect(pm, Intent.CATEGORY_LAUNCHER, false, all, infos);
                Set<String> tools = toolPackages();
                List<HomeApps.Entry> listed = new ArrayList<>();
                for (HomeApps.Entry e : all) if (!tools.contains(e.pkg)) listed.add(e);
                List<HomeApps.Entry> row = HomeApps.row(listed, lastUsed(), MAX_APPS);
                Map<String, Art> art = new HashMap<>();
                for (HomeApps.Entry e : row) {
                    String k = key(e.pkg, e.activity);
                    Art a = artCache.get(k);
                    if (a == null) {
                        ResolveInfo ri = infos.get(k);
                        if (ri == null) continue;
                        try {
                            ActivityInfo ai = ri.activityInfo;
                            Drawable b = ai.loadBanner(pm);
                            a = new Art(b, b == null ? ai.loadIcon(pm) : null);
                            artCache.put(k, a);
                        } catch (RuntimeException ex) {
                            Log.w(TAG, "home app art " + e.pkg + ": " + ex);
                            continue;
                        }
                    }
                    art.put(k, a);
                }
                main.post(() -> {
                    if (gen != appsGeneration || isDestroyed()) return;
                    setApps(row, art);
                });
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "home apps load: " + e);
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
            String k = key(ai.packageName, ai.name);
            if (!infos.containsKey(k)) infos.put(k, ri);
        }
    }

    /** Last use per package over 90 days; empty (A to Z order) when UsageStats answers nothing or refuses. */
    private Map<String, Long> lastUsed() {
        Map<String, Long> r = new HashMap<>();
        String how;
        try {
            UsageStatsManager um = getSystemService(UsageStatsManager.class);
            long now = System.currentTimeMillis();
            Map<String, UsageStats> m = um.queryAndAggregateUsageStats(now - USAGE_WINDOW_MS, now);
            if (m != null) for (Map.Entry<String, UsageStats> e : m.entrySet()) r.put(e.getKey(), e.getValue().getLastTimeUsed());
            how = r.isEmpty() ? "empty" : "ok " + r.size();
        } catch (SecurityException e) {
            how = "refused " + e.getMessage();
        } catch (RuntimeException e) {
            how = "error " + e;
        }
        if (!usageLogged) {
            usageLogged = true;
            Log.i(TAG, "home usage stats: " + how);
        }
        return r;
    }

    /** The art shown by the current row, by pkg/activity (to see whether a rebuild changes anything). */
    private final Map<String, Art> shownArt = new HashMap<>();

    /**
     * Rebuilds the Apps row, unless the ordered list and its art are the ones shown. The focus stays on the same
     * app (pkg/activity) or on "All apps"; an app that left the row hands the focus to the same slot.
     */
    private void setApps(List<HomeApps.Entry> row, Map<String, Art> art) {
        if (appsRow.getChildCount() > 0 && sameRow(row, art)) return;
        View f = getCurrentFocus();
        String focusedKey = null;
        int focusedSlot = -1;
        if (f != null && f.getParent() == appsRow) {
            focusedSlot = appsRow.indexOfChild(f);
            int[] tag = (int[]) f.getTag();
            focusedKey = tag[0] == K_ALL ? "all" : key(appEntries.get(tag[1]).pkg, appEntries.get(tag[1]).activity);
        }
        appEntries.clear();
        appEntries.addAll(row);
        shownArt.clear();
        shownArt.putAll(art);
        appsRow.removeAllViews();
        int focusAt = -1;
        for (int i = 0; i < row.size(); i++) {
            HomeApps.Entry e = row.get(i);
            String k = key(e.pkg, e.activity);
            Art a = art.get(k);
            add(appsRow, HomeUi.appTile(this, a == null ? null : fresh(a.banner), a == null ? null : fresh(a.icon), e.label),
                    K_APP, i);
            if (k.equals(focusedKey)) focusAt = i;
        }
        add(appsRow, HomeUi.allAppsTile(this, getText(R.string.home_all_apps)), K_ALL, 0);
        if ("all".equals(focusedKey)) focusAt = appsRow.getChildCount() - 1;
        if (focusAt < 0 && focusedSlot >= 0) focusAt = Math.min(focusedSlot, appsRow.getChildCount() - 1);
        if (focusAt >= 0) appsRow.getChildAt(focusAt).requestFocus();
        Log.i(TAG, "home apps " + row.size());
    }

    private boolean sameRow(List<HomeApps.Entry> row, Map<String, Art> art) {
        if (row.size() != appEntries.size()) return false;
        for (int i = 0; i < row.size(); i++) {
            HomeApps.Entry a = row.get(i), b = appEntries.get(i);
            String k = key(a.pkg, a.activity);
            if (!k.equals(key(b.pkg, b.activity)) || !a.label.equals(b.label) || art.get(k) != shownArt.get(k)) return false;
        }
        return true;
    }

    /** A view's own copy of a cached drawable (one Drawable must not sit in two views). */
    private static Drawable fresh(Drawable d) {
        if (d == null) return null;
        Drawable.ConstantState cs = d.getConstantState();
        return cs == null ? d : cs.newDrawable();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tools
    // ---------------------------------------------------------------------------------------------------------

    private boolean installed(String pkg) {
        try {
            getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private Set<String> installedToolPackages() {
        Set<String> have = new HashSet<>();
        for (String p : new String[] {HomeTools.APTOIDE, HomeTools.VAVA_STORE}) {
            if (installed(p)) have.add(p);
        }
        return have;
    }

    private void fillTools() {
        Set<String> have = installedToolPackages();
        List<HomeTools.Tool> now = HomeTools.visible(have);
        String nowStore = HomeTools.storePackage(have);
        if (now.equals(tools) && toolsRow.getChildCount() == now.size()
                && (nowStore == null ? storePkg == null : nowStore.equals(storePkg))) return;
        int focused = -1;
        View f = getCurrentFocus();
        if (f != null && f.getParent() == toolsRow) focused = toolsRow.indexOfChild(f);
        tools.clear();
        tools.addAll(now);
        storePkg = nowStore;
        toolsRow.removeAllViews();
        for (int i = 0; i < tools.size(); i++) {
            View v;
            switch (tools.get(i)) {
                case FILES: v = HomeUi.toolTile(this, Ui.BLUE, HomeUi.G_FOLDER, getText(R.string.home_files)); break;
                case STORE: v = HomeUi.toolTile(this, Ui.ORANGE, HomeUi.G_BAG, getText(R.string.home_store)); break;
                case SETTINGS: v = HomeUi.toolTile(this, Ui.GREY, HomeUi.G_GEAR, getText(R.string.home_settings)); break;
                default: v = HomeUi.toolTile(this, Ui.GREEN, HomeUi.G_HELP, getText(R.string.home_help)); break;
            }
            add(toolsRow, v, K_TOOL, i);
        }
        if (focused >= 0 && toolsRow.getChildCount() > 0) {
            toolsRow.getChildAt(Math.min(focused, toolsRow.getChildCount() - 1)).requestFocus();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Now-playing card (the PrismMusic session, while Home is started)
    // ---------------------------------------------------------------------------------------------------------

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener = list -> pickMusic(list);

    private final MediaController.Callback musicCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState s) {
            drawCard();
        }

        @Override
        public void onMetadataChanged(MediaMetadata m) {
            drawCard();
        }

        @Override
        public void onSessionDestroyed() {
            pickMusic(null);
        }
    };

    private void startMusicCard() {
        try {
            if (sessions == null) sessions = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (sessionsListening) sessions.removeOnActiveSessionsChangedListener(sessionsListener);
            sessions.addOnActiveSessionsChangedListener(sessionsListener, null, main);
            sessionsListening = true;
            pickMusic(null);
        } catch (RuntimeException e) {
            Log.w(TAG, "home music card: " + e);
        }
    }

    private void stopMusicCard() {
        try {
            if (sessions != null && sessionsListening) sessions.removeOnActiveSessionsChangedListener(sessionsListener);
        } catch (RuntimeException ignored) { }
        sessionsListening = false;
        dropController();
        card.view.setVisibility(View.GONE);
    }

    private void dropController() {
        if (music != null) {
            try { music.unregisterCallback(musicCallback); } catch (RuntimeException ignored) { }
            music = null;
        }
    }

    /** Re-reads the active sessions (the list the listener gave, else asks) and follows Prism's own. */
    private void pickMusic(List<MediaController> list) {
        if (!sessionsListening) return;
        MediaController found = null;
        try {
            if (list == null) list = sessions.getActiveSessions(null);
            for (MediaController c : list) {
                if (getPackageName().equals(c.getPackageName())) {
                    found = c;
                    break;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "home music sessions: " + e);
        }
        if (found == null || music == null || !found.getSessionToken().equals(music.getSessionToken())) {
            dropController();
            music = found;
            if (music != null) music.registerCallback(musicCallback, main);
        }
        drawCard();
    }

    private void drawCard() {
        PlaybackState ps = music == null ? null : music.getPlaybackState();
        int st = ps == null ? PlaybackState.STATE_NONE : ps.getState();
        boolean playing = st == PlaybackState.STATE_PLAYING;
        boolean show = playing || st == PlaybackState.STATE_PAUSED;
        if (show) {
            MediaMetadata m = music.getMetadata();
            card.bind(m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE),
                    m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST),
                    m == null ? null : m.getBitmap(MediaMetadata.METADATA_KEY_ART), playing);
            if (card.view.getVisibility() != View.VISIBLE) Log.i(TAG, "home music card shown");
            card.view.setVisibility(View.VISIBLE);
        } else if (card.view.getVisibility() == View.VISIBLE) {
            Log.i(TAG, "home music card hidden");
            if (card.view.hasFocus()) focusPlaying();
            card.view.setVisibility(View.GONE);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Keys
    // ---------------------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK) return true;        // Back does nothing
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        View f = getCurrentFocus();
        LinearLayout[] rows = {inputsRow, appsRow, toolsRow};
        if (f != null && f == card.view) {
            // The card is alone on its row: DOWN to the nearest Inputs tile, the other arrows stay on it.
            if ((k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_UP)) return true;
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    View n = nearest(inputsRow, centreX(f));
                    if (n != null) n.requestFocus();
                }
                return true;
            }
        }
        int r = -1;
        for (int i = 0; i < rows.length; i++) if (f != null && f.getParent() == rows[i]) r = i;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                if (!down) return true;
                if (r < 0) return super.dispatchKeyEvent(e);
                int step = k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                int i = rows[r].indexOfChild(f) + step;
                if (i >= 0 && i < rows[r].getChildCount()) {
                    rows[r].getChildAt(i).requestFocus();
                    return true;
                }
                // Past a row's end: the first tile of the next row (RIGHT) or the last of the previous one (LEFT);
                // the screen's very first and last tiles stop.
                for (int t = r + step; t >= 0 && t < rows.length; t += step) {
                    int n = rows[t].getChildCount();
                    if (n == 0) continue;
                    rows[t].getChildAt(step > 0 ? 0 : n - 1).requestFocus();
                    break;
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (!down) return true;
                if (r < 0) return super.dispatchKeyEvent(e);
                int step = k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                if (r == 0 && step < 0) {
                    if (card.view.getVisibility() == View.VISIBLE) card.view.requestFocus();
                    return true;
                }
                for (int t = r + step; t >= 0 && t < rows.length; t += step) {
                    View n = nearest(rows[t], centreX(f));
                    if (n != null) {
                        n.requestFocus();
                        break;
                    }
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0 && f != null && f.getTag() instanceof int[]) {
                    int[] tag = (int[]) f.getTag();
                    ok(tag[0], tag[1]);
                }
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private static float centreX(View v) {
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        return xy[0] + v.getWidth() / 2f;
    }

    /** The row's tile whose centre is nearest {@code x} on screen (an off-screen app tile counts by its real place). */
    private static View nearest(LinearLayout row, float x) {
        View best = null;
        float d = Float.MAX_VALUE;
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            float dd = Math.abs(centreX(c) - x);
            if (dd < d) {
                d = dd;
                best = c;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------------------------------------------------
    // OK
    // ---------------------------------------------------------------------------------------------------------

    private void ok(int kind, int index) {
        Log.i(TAG, "home ok " + KIND[kind] + " " + index);
        switch (kind) {
            case K_INPUT:
                if (index < inputTiles.length) switchTo(inputTiles[index].number);
                break;
            case K_APP:
                if (index < appEntries.size()) {
                    HomeApps.Entry e = appEntries.get(index);
                    start(new Intent(Intent.ACTION_MAIN)
                            .addCategory(e.leanback ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER)
                            .setClassName(e.pkg, e.activity)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                }
                break;
            case K_ALL:
                start(new Intent(this, HomeAllAppsActivity.class));
                break;
            case K_TOOL:
                if (index < tools.size()) openTool(tools.get(index));
                break;
            case K_CARD:
                start(new Intent(this, MusicPlayerActivity.class));
                break;
            default:
                break;
        }
    }

    private void openTool(HomeTools.Tool t) {
        switch (t) {
            case FILES:
                start(new Intent().setClassName(HomeTools.FILES_PACKAGE, HomeTools.FILES_ACTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                break;
            case STORE: {
                Intent i = storePkg == null ? null : getPackageManager().getLeanbackLaunchIntentForPackage(storePkg);
                if (i == null && storePkg != null) i = getPackageManager().getLaunchIntentForPackage(storePkg);
                if (i != null) start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                else Log.w(TAG, "home store: no launch intent for " + storePkg);
                break;
            }
            case SETTINGS:
                // In its own task with the settings key's intent (PhoneWindowManager chromaVavaKey: ACTION_MAIN, same
                // flags). Started inside Home's task, the menu stayed in Home's task while its singleTask screens
                // (Network, Bluetooth...) opened in another one, and the menu panel showed under them. CLEAR_TASK:
                // every opening is a fresh menu, never one stacked on a menu task left in the background.
                start(new Intent(Intent.ACTION_MAIN).setClass(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                                | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                break;
            case HELP:
                start(new Intent(this, AboutHelpActivity.class));
                break;
            default:
                break;
        }
    }

    private void start(Intent i) {
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            Log.w(TAG, "home start " + i + ": " + e);
        }
    }

    /**
     * The bar's path (InputsActivity.act): a fresh {@link InputSwitchSession} per press; SWITCH writes
     * general_last_channel and starts LiveTV on the passthrough URI (undo if the start fails), OPEN_FILES starts the
     * file manager. Home is on top, so "TV on top" is false: OK on the playing input starts LiveTV on it again.
     * NO_SIGNAL (the tile reads "No signal" and has no CEC device): nothing starts, Home stays (Android 13 black-screen
     * guard, see InputSwitchSession).
     */
    private void switchTo(int n) {
        InputSwitchSession session = new InputSwitchSession(store);
        session.open();
        if (tim != null) fillInputs();    // decide on the list as it is now, not as it was when Home was drawn
        boolean noSignal = bar != null && bar.noSignal(n);
        Log.i(TAG, "home inputs press n=" + n + " port state=" + stateOf(InputIds.tifId(n)) + " noSignal=" + noSignal);
        InputSwitchSession.Decision d = session.choose(n, false, noSignal);
        String target = session.target();
        boolean ok = d != InputSwitchSession.Decision.REFUSED;
        try {
            if (d == InputSwitchSession.Decision.SWITCH) {
                startActivity(new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(target))
                        .setClassName(TV_PKG, TV_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (d == InputSwitchSession.Decision.OPEN_FILES) {
                startActivity(new Intent().setClassName(InputIds.USB_PACKAGE, InputIds.USB_ACTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "home inputs start failed: " + e);
            ok = false;
            if (d == InputSwitchSession.Decision.SWITCH) {
                Log.w(TAG, "home inputs undo after failed start " + (session.undo() ? "ok" : "error"));
            }
        }
        Log.i(TAG, "home inputs switch n=" + n + " target=" + target + " decision=" + d + " result=" + (ok ? "ok" : "error"));
        drawInputs();
    }
}
