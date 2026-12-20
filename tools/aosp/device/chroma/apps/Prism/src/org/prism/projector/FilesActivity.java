package org.prism.projector;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.os.storage.VolumeInfo;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import androidx.core.graphics.PathParser;

import org.prism.projector.core.CardBack;
import org.prism.projector.core.CopyCheck;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PlayScope;
import org.prism.projector.core.StorageText;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prism Files (VAVA's XMExplorer; mockups 01 and 02): one activity with its own Back stack. The devices page lists
 * internal storage ("Local storage") and every mounted public volume (a USB stick) with its icon, name, used/total bar
 * and "Available" text; a {@link StorageManager.StorageVolumeCallback} keeps it live and closes the browser when its
 * volume goes away. OK on a device opens {@link FilesBrowser} (category list + 5-column grid) over the same page.
 * <p>Exported with no permission (Home and the Inputs bar start it by name). It reads no extra and no data
 * from the intent: every path it uses comes from {@link StorageManager}'s volumes.
 * <p>Opening a file: video, audio and image go to Prism's players by component (file:// URI and a {@link PlayScope}
 * extra); documents get VIEW with a {@link MediaFileProvider} content:// URI granted for reading to the resolved
 * target only; APKs get VIEW with the package MIME type (the system installer). Anything else does nothing, as VAVA.
 */
public class FilesActivity extends Activity {
    static final String TAG = PlayerEngine.TAG;
    static final String AUTHORITY = "org.prism.projector.files";
    /** USB chip colour (the mockup's teal). */
    static final int CHIP_USB = 0xFF2BB8C9;
    /** 1080p sizes (mockup 01). */
    // DEV_W 560: at 460 "704.5 MB / 25.1 GB" + "Available 24.4 GB" did not fit and the free space ended in "..."
    // (2026-12-18); 560 leaves room for "Disponibile 999.9 GB" next to "999.9 GB / 999.9 GB".
    private static final int M = 96, DEV_W = 560, DEV_H = 330, DEV_GAP = 40, DEV_PAD = 40;

    /** A storage volume shown on the devices page. */
    static final class Device {
        final String root;
        final CharSequence name;
        final boolean primary;
        final String uuid;
        long total = -1, free = -1;

        Device(String root, CharSequence name, boolean primary, String uuid) {
            this.root = root;
            this.name = name;
            this.primary = primary;
            this.uuid = uuid;
        }
    }

    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final ExecutorService thumbs = Executors.newSingleThreadExecutor();
    final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b.getAllocationByteCount();
        }
    };

    private StorageManager sm;
    FrameLayout root;
    private FrameLayout devicesPage;
    private LinearLayout deviceRow;
    private final List<View> deviceTiles = new ArrayList<>();
    private final List<Device> devices = new ArrayList<>();
    private int deviceFocus;
    private FilesBrowser browser;
    private int sizesGen;
    /** The modal card on screen (copy, replace, delete question, deleting), or null: it gets every key. */
    FilesMenu.Card card;            // the modal card showing (FilesBrowser compares it), or null
    private FilesMenu.CopyCard copyCard;
    /** Copy / Cut: the canonical source path waiting for Paste, and whether it is a Cut. */
    private String[] clip;
    private boolean clipMove;
    private boolean pasting;

    private final BroadcastReceiver progress = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            onProgress(i);
        }
    };

    private final StorageManager.StorageVolumeCallback volumes = new StorageManager.StorageVolumeCallback() {
        @Override public void onStateChanged(StorageVolume v) {
            Log.i(TAG, "media files volume " + v.getUuid() + " state=" + v.getState());
            if (isDestroyed()) return;
            if (browser != null && !browser.device.primary && browser.device.uuid != null
                    && browser.device.uuid.equals(v.getUuid()) && !mounted(v)) {
                Log.i(TAG, "media files browser volume removed: closing the browser");
                closeBrowser(); // refreshes the devices itself
                return;
            }
            refreshDevices();
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sm = getSystemService(StorageManager.class);
        build();
        refreshDevices();
        sm.registerStorageVolumeCallback(getMainExecutor(), volumes);
        // FileCopyService's progress, from Prism only (setPackage); not exported to other apps
        registerReceiver(progress, new IntentFilter(FileCopyService.ACTION_PROGRESS), Context.RECEIVER_NOT_EXPORTED);
    }

    /** A copy card left over (no "end" came: the service died or was gone): closed, so it cannot trap the remote. */
    @Override protected void onResume() {
        super.onResume();
        if (copyCard != null && CardBack.staleCopyCard(copyCard.showing(), FileCopyService.running, copyCard.shownAt,
                android.os.SystemClock.uptimeMillis())) {
            Log.w(TAG, "media files copy card left over, closed");
            closeCopyCard();
        }
    }

    @Override protected void onRestart() {
        super.onRestart();
        // back from a player, the viewer or the albums: files may have been deleted there
        if (browser != null) browser.refresh();
        else refreshDevices();
    }

    @Override protected void onDestroy() {
        sm.unregisterStorageVolumeCallback(volumes);
        unregisterReceiver(progress);
        if (browser != null) browser.close();
        worker.shutdownNow();
        thumbs.shutdownNow();
        cache.evictAll();
        super.onDestroy();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Devices page (mockup 01)
    // -----------------------------------------------------------------------------------------------------------

    private void build() {
        root = new FrameLayout(this);
        Ui.noClip(root);
        root.addView(new HomeUi.Glow(this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int m = Ui.px(this, M);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new HomeUi.Wordmark(this));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        TextClock clock = new TextClock(this);
        clock.setTextColor(Ui.INK);
        Ui.text(clock, 30, 500);
        top.addView(clock);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(this, 64), Gravity.TOP);
        tp.setMargins(m, Ui.px(this, 56), m, 0);
        root.addView(top, tp);

        devicesPage = new FrameLayout(this);
        Ui.noClip(devicesPage);
        TextView title = MediaUi.label(this, getText(R.string.home_files), 56, 700, Ui.INK_ON);
        FrameLayout.LayoutParams hp = MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hp.setMargins(m, Ui.px(this, 176), m, 0);
        devicesPage.addView(title, hp);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        Ui.noClip(scroll);
        int pad = Ui.px(this, 30);
        scroll.setPadding(m, pad, m, pad);
        deviceRow = new LinearLayout(this);
        deviceRow.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(deviceRow);
        scroll.addView(deviceRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams sp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        sp.topMargin = Ui.px(this, 330) - pad;
        devicesPage.addView(scroll, sp);
        root.addView(devicesPage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    static boolean mounted(StorageVolume v) {
        String s = v.getState();
        return Environment.MEDIA_MOUNTED.equals(s) || Environment.MEDIA_MOUNTED_READ_ONLY.equals(s);
    }

    /** Internal storage first, then every mounted public volume (a USB stick or disk), as XMExplorer's list. */
    private List<Device> readDevices() {
        List<Device> out = new ArrayList<>();
        for (StorageVolume v : sm.getStorageVolumes()) {
            if (!mounted(v) || v.getDirectory() == null) continue;
            String path;
            try {
                path = v.getDirectory().getCanonicalPath();
            } catch (IOException e) {
                continue;
            }
            if (!path.startsWith("/storage/")) continue;
            if (v.isPrimary()) {
                out.add(0, new Device(path, getText(R.string.media_local_storage), true, null));
            } else {
                out.add(new Device(path, volumeName(v), false, v.getUuid()));
            }
        }
        return out;
    }

    /** The volume's file-system label, else its UUID (VAVA), else the system's description. */
    private CharSequence volumeName(StorageVolume v) {
        String label = null;
        try {
            VolumeInfo vi = v.getUuid() == null ? null : sm.findVolumeByUuid(v.getUuid());
            if (vi != null) label = vi.fsLabel;
        } catch (RuntimeException | LinkageError e) {
            // hidden platform API (linked directly, platform_apis): a changed framework must not crash the page
            Log.w(TAG, "media files volume label: " + e);
        }
        String n = StorageText.volumeName(label, v.getUuid());
        if (n.isEmpty()) {
            String d = v.getDescription(this);
            return d == null ? "" : d;
        }
        return n;
    }

    /** Reads the volumes (canonical paths, labels) and their sizes on the worker, then shows them. */
    void refreshDevices() {
        final int gen = ++sizesGen;
        worker.execute(() -> {
            List<Device> list = readDevices();
            // sizes (StatFs) here too: a slow stick never holds the page
            for (Device d : list) {
                File f = new File(d.root);
                d.total = f.getTotalSpace();
                d.free = f.getUsableSpace();
            }
            main.post(() -> {
                if (!isDestroyed() && gen == sizesGen) showDevices(list);
            });
        });
    }

    private void showDevices(List<Device> list) {
        devices.clear();
        devices.addAll(list);
        deviceRow.removeAllViews();
        deviceTiles.clear();
        for (int i = 0; i < list.size(); i++) {
            Device d = list.get(i);
            FrameLayout t = HomeUi.tile(this, DEV_W, DEV_H);
            t.setFocusableInTouchMode(true);
            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            int pad = Ui.px(this, DEV_PAD);
            inner.setPadding(pad, pad, pad, 0);
            inner.addView(chip(d.primary ? Glyph.DRIVE : Glyph.USB, d.primary ? MediaUi.CHIP_FOLDER : CHIP_USB, 84, 46, 24),
                    new LinearLayout.LayoutParams(Ui.px(this, 84), Ui.px(this, 84)));
            TextView name = MediaUi.label(this, d.name, 34, 600, Ui.INK_ON);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            np.topMargin = Ui.px(this, 30);
            inner.addView(name, np);
            Bar bar = new Bar(this);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.px(this, 8));
            bp.topMargin = Ui.px(this, 22);
            inner.addView(bar, bp);
            LinearLayout ds = new LinearLayout(this);
            ds.setOrientation(LinearLayout.HORIZONTAL);
            TextView used = MediaUi.label(this, "", 22, 400, Ui.INK_DIM);
            TextView avail = MediaUi.label(this, "", 22, 400, Ui.INK_DIM);
            MediaUi.tabular(used);
            MediaUi.tabular(avail);
            avail.setGravity(Gravity.END);
            ds.addView(used, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ap.setMarginStart(Ui.px(this, 16));
            ds.addView(avail, ap);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dp.topMargin = Ui.px(this, 16);
            inner.addView(ds, dp);
            t.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) t.getLayoutParams();
            if (i > 0) lp.setMarginStart(Ui.px(this, DEV_GAP));
            final int index = i;
            t.setOnFocusChangeListener((v, f) -> {
                if (f) deviceFocus = index;
            });
            used.setText(usedText(d));
            avail.setText(getString(R.string.media_available) + " " + StorageText.size(d.free));
            bar.set(StorageText.usedPercent(d.free, d.total) / 100f);
            deviceRow.addView(t, lp);
            deviceTiles.add(t);
        }
        Log.i(TAG, "media files devices=" + list.size());
        if (browser == null) focusDevice(deviceFocus);
    }

    static String usedText(Device d) {
        long used = Math.max(0, d.total - Math.max(0, d.free));
        return StorageText.size(used) + " / " + StorageText.size(Math.max(0, d.total));
    }

    private void focusDevice(int i) {
        if (deviceTiles.isEmpty()) return;
        deviceFocus = Math.max(0, Math.min(deviceTiles.size() - 1, i));
        deviceTiles.get(deviceFocus).requestFocus();
    }

    private void openBrowser(int i) {
        if (i < 0 || i >= devices.size()) return;
        Device d = devices.get(i);
        Log.i(TAG, "media files open device " + d.root);
        devicesPage.setVisibility(View.GONE);
        browser = new FilesBrowser(this, d);
    }

    void closeBrowser() {
        if (browser == null) return;
        browser.close();
        browser = null;
        devicesPage.setVisibility(View.VISIBLE);
        Log.i(TAG, "media files browser closed");
        refreshDevices();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (card != null && card.showing()) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_HOME || k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN
                    || k == KeyEvent.KEYCODE_VOLUME_MUTE || k == KeyEvent.KEYCODE_POWER) {
                return super.dispatchKeyEvent(e);
            }
            return card.onKey(e);
        }
        if (browser != null) {
            if (browser.onKey(e)) return true;
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) closeBrowser();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        switch (k) {
            case KeyEvent.KEYCODE_BACK:
                if (first) finish();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (!down || deviceTiles.isEmpty()) return true;
                int to = k == KeyEvent.KEYCODE_DPAD_LEFT ? deviceFocus - 1
                        : k == KeyEvent.KEYCODE_DPAD_RIGHT ? deviceFocus + 1 : -1;
                if (to < 0 || to >= deviceTiles.size()) MediaUi.shake(deviceTiles.get(deviceFocus));
                else focusDevice(to);
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first) openBrowser(deviceFocus);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Opening a file
    // -----------------------------------------------------------------------------------------------------------

    // -----------------------------------------------------------------------------------------------------------
    // Copy, cut and paste (mockups 04 and 05), run by FileCopyService
    // -----------------------------------------------------------------------------------------------------------

    /** Shows a modal card; it gets every key until it is dismissed. */
    void showCard(FilesMenu.Card c) {
        card = c;
    }

    void toast(int text) {
        MediaUi.toast(root, getText(text), 2500);
    }

    void setClip(String path, boolean move) {
        clip = new String[] {path};
        clipMove = move;
        Log.i(TAG, "media files " + (move ? "cut " : "copy ") + path);
    }

    boolean hasClip() {
        return clip != null;
    }

    /** "/Local storage/Movies/x.mkv": the device's name in place of its root, as the copy card shows paths. */
    CharSequence shownPath(String path) {
        if (path == null) return "";
        for (Device d : devices) {
            if (path.equals(d.root) || path.startsWith(d.root + "/")) {
                return "/" + d.name + path.substring(d.root.length());
            }
        }
        return path;
    }

    /** One replace question: the destination that exists, its name as shown, and the top item it belongs to. */
    private static final class Clash {
        final String dst, shown, group;

        Clash(String dst, String shown, String group) {
            this.dst = dst;
            this.shown = shown;
            this.group = group;
        }
    }

    /**
     * Every clash under one top item, in copy order: the top folder itself (merge or skip), then each file below it
     * that exists at the destination. A file meeting a folder, or a link, asks nothing: the service skips and counts it.
     */
    private static void collectClashes(File src, File dst, String rel, String group, boolean top, List<Clash> out) {
        if (FileOps.isLink(src) || FileOps.isLink(dst) || !dst.exists()) return;
        boolean dir = src.isDirectory();
        if (dir != dst.isDirectory()) return;
        if (!dir) {
            if (src.isFile()) out.add(new Clash(dst.getPath(), rel, group));
            return;
        }
        if (top) out.add(new Clash(dst.getPath(), rel, group));
        File[] kids = src.listFiles();
        if (kids == null) return;
        java.util.Arrays.sort(kids);
        for (File k : kids) {
            collectClashes(k, new File(dst, k.getName()), rel + "/" + k.getName(), group, false, out);
        }
    }

    /**
     * Paste into {@code targetDir}: the checks on the worker (canonical paths, the target in a /storage volume,
     * the source still there, SAME_PATH, INSIDE_SOURCE, the space), then one replace question per clash (each
     * existing file, also inside a merged folder), then FileCopyService. {@code done} runs on the main thread when
     * the copy ends (or is refused).
     */
    void paste(final String targetDir, final Runnable done) {
        if (clip == null || pasting) return;
        if (FileCopyService.running) {
            // the running job's copy card again (its texts only; the next progress tick fills it in)
            Log.i(TAG, "media files paste: a copy is running, its card is shown");
            showCopyCard(FileCopyService.runningMove);
            return;
        }
        final String[] src = clip.clone();
        final boolean move = clipMove;
        pasting = true;
        worker.execute(() -> {
            int err = 0;
            String t = null;
            List<String> sources = new ArrayList<>();
            List<Clash> clashes = new ArrayList<>();
            try {
                File tf = new File(targetDir).getCanonicalFile();
                t = tf.getPath();
                if (!CopyCheck.sameVolume(t, t) || !tf.isDirectory()) err = R.string.media_err_write;
                Set<String> names = new HashSet<>();
                FileOps.names(tf, names);
                long bytes = 0;
                long files = 0;
                boolean sameVolumeMove = true;
                for (String s : src) {
                    if (err != 0) break;
                    File sf = new File(s).getCanonicalFile();
                    String sp = sf.getPath();
                    if (!CopyCheck.deletable(sp) || !sf.exists()) {
                        err = R.string.media_err_read;
                        break;
                    }
                    switch (CopyCheck.check(sp, sf.isDirectory(), t, names)) {
                        case SAME_PATH: err = R.string.media_err_same; break;
                        case INSIDE_SOURCE: err = R.string.media_err_inside; break;
                        case CLASH:
                            collectClashes(sf, new File(tf, sf.getName()), sf.getName(), sp, true, clashes);
                            break;
                        default: break;
                    }
                    sources.add(sp);
                    long[] m = FileOps.measure(sf);
                    bytes += m[0];
                    files += m[1];
                    if (!(move && CopyCheck.sameVolume(sp, t))) sameVolumeMove = false;
                }
                if (err == 0 && !sameVolumeMove
                        && !CopyCheck.fits(bytes, (int) Math.min(Integer.MAX_VALUE, files), tf.getUsableSpace())) {
                    err = R.string.media_err_full;
                }
                Log.i(TAG, "media files paste " + java.util.Arrays.toString(src) + " -> " + t + " move=" + move
                        + " bytes=" + bytes + " files=" + files + " clashes=" + clashes.size()
                        + (err != 0 ? " refused: " + getResources().getResourceEntryName(err) : ""));
            } catch (IOException e) {
                Log.w(TAG, "media files paste: " + e);
                err = R.string.media_err_read;
            }
            final int error = err;
            final String target = t;
            main.post(() -> {
                if (isDestroyed()) return;
                if (error != 0) {
                    pasting = false;
                    toast(error);
                    if (done != null) done.run();
                    return;
                }
                askClashes(sources, clashes, 0, new HashSet<>(), new HashSet<>(), new HashSet<>(), false, false, target,
                        move, done);
            });
        });
    }

    /**
     * One replace question per clash (mockup 05), unless "Always" was ticked with an earlier answer (it then answers
     * the rest of this paste). Skipping a top item skips its whole tree; Back cancels the paste.
     */
    private void askClashes(List<String> sources, List<Clash> clashes, int at, Set<String> replace,
                            Set<String> skip, Set<String> skipped, boolean always, boolean alwaysReplace,
                            String target, boolean move, Runnable done) {
        while (at < clashes.size() && skipped.contains(clashes.get(at).group)) at++;
        // Always with Replace answers the rest in one flag; Always with Skip leaves them out (skipped by default).
        if (always) at = clashes.size();
        if (at >= clashes.size()) {
            List<String> go = new ArrayList<>();
            for (String s : sources) if (!skipped.contains(s)) go.add(s);
            if (go.isEmpty()) {
                pasting = false;
                Log.i(TAG, "media files paste: everything skipped");
                if (done != null) done.run();
                return;
            }
            startCopy(go.toArray(new String[0]), target, move, replace.toArray(new String[0]),
                    skip.toArray(new String[0]), always && alwaysReplace, done);
            return;
        }
        final Clash c = clashes.get(at);
        final int next = at + 1;
        showCard(new FilesMenu.Question(root, getText(R.string.media_file_exists), c.shown, true,
                getText(R.string.media_replace), getText(R.string.media_skip), 0, (button, all) -> {
                    card = null;
                    if (button < 0) {
                        pasting = false;
                        Log.i(TAG, "media files paste cancelled");
                        if (done != null) done.run();
                        return;
                    }
                    Log.i(TAG, "media files clash " + c.dst + ": " + (button == 0 ? "replace" : "skip")
                            + (all ? " always" : ""));
                    answer(c, button == 0, replace, skip, skipped);
                    askClashes(sources, clashes, next, replace, skip, skipped, all, button == 0, target, move,
                            done);
                }));
    }

    /** Replace: the destination may be overwritten (merged, for the top folder). Skip on a top item drops it. */
    private static void answer(Clash c, boolean replaceIt, Set<String> replace, Set<String> skip,
                               Set<String> skipped) {
        if (replaceIt) replace.add(c.dst);
        else if (c.shown.indexOf('/') < 0) skipped.add(c.group); // the top item: its whole tree is skipped
        else skip.add(c.dst); // an inner file: kept out even if Always with Replace comes later
    }

    private Runnable copyDone;

    private void startCopy(String[] src, String target, boolean move, String[] replace, String[] skip,
                           boolean replaceAll, Runnable done) {
        copyDone = done;
        Intent in = new Intent(this, FileCopyService.class).setAction(FileCopyService.ACTION_COPY)
                .putExtra("src", src).putExtra("target", target).putExtra("move", move).putExtra("replace", replace)
                .putExtra("skip", skip).putExtra("replaceAll", replaceAll);
        try {
            startForegroundService(in);
        } catch (RuntimeException e) {
            Log.w(TAG, "media files copy start: " + e);
            pasting = false;
            toast(R.string.media_err_write);
            if (done != null) done.run();
            return;
        }
        showCopyCard(move);
        copyCard.update(shownPath(src[0]), shownPath(target), new File(src[0]).getName(), 0, 0, 1, 1, 0, 0);
    }

    private void showCopyCard(boolean move) {
        if (copyCard != null && copyCard.showing()) return;
        copyCard = new FilesMenu.CopyCard(root, move, () -> {
            Log.i(TAG, "media files stop copy");
            startService(new Intent(this, FileCopyService.class).setAction(FileCopyService.ACTION_STOP));
        }, () -> {
            Log.i(TAG, "media files copy card closed by Back running=" + FileCopyService.running);
            closeCopyCard();
        });
        copyCardClosed = false;
        showCard(copyCard);
    }

    /** True after Back closed the card of a copy still running: its progress ticks do not bring it back. */
    private boolean copyCardClosed;

    /** The copy card closed here, without the service's "end" (Back, or left over): the page and its tile again. */
    private void closeCopyCard() {
        if (copyCard != null) copyCard.dismiss();
        if (card == copyCard) card = null;
        copyCard = null;
        copyCardClosed = FileCopyService.running;
        if (FileCopyService.running) return;       // the end still comes and does the rest
        pasting = false;
        Runnable d = copyDone;
        copyDone = null;
        if (d != null) d.run();
        else if (browser != null) browser.refresh();
    }

    private void onProgress(Intent i) {
        boolean move = i.getBooleanExtra("move", false);
        if (i.getBooleanExtra("end", false)) {
            String err = i.getStringExtra("error");
            Log.i(TAG, "media files copy end " + err);
            if (copyCard != null) copyCard.dismiss();
            if (card == copyCard) card = null;
            copyCard = null;
            copyCardClosed = false;
            pasting = false;
            if ("FULL".equals(err)) toast(R.string.media_err_full);
            else if ("READ".equals(err)) toast(R.string.media_err_read);
            else if ("WRITE".equals(err)) toast(R.string.media_err_write);
            else if ("SAME".equals(err)) toast(R.string.media_err_same);
            if (move && "NONE".equals(err)) clip = null; // a cut is pasted once; a failed one can be tried again
            Runnable d = copyDone;
            copyDone = null;
            if (d != null) d.run();
            else if (browser != null) browser.refresh();
            return;
        }
        if (copyCardClosed) return;              // closed by Back: the copy goes on without its card
        showCopyCard(move);
        copyCard.update(shownPath(i.getStringExtra("path")), shownPath(i.getStringExtra("target")),
                i.getStringExtra("name"), i.getLongExtra("fileDone", 0), i.getLongExtra("fileSize", 0),
                i.getIntExtra("index", 1), i.getIntExtra("count", 1), i.getLongExtra("done", 0),
                i.getLongExtra("bytes", 0));
    }

    /** Opens {@code path} (canonical, on a storage volume) as VAVA's explorer did; {@code scope} is for players. */
    void open(String path, PlayScope scope) {
        if (browser == null || path == null || !path.startsWith(browser.device.root + "/")) {
            Log.w(TAG, "media files open refused: " + path + " is not on the open device");
            return;
        }
        File f = new File(path);
        String name = f.getName();
        MediaKinds.Kind kind = MediaKinds.of(name);
        Class<?> player = null;
        switch (kind) {
            case VIDEO: player = VideoPlayerActivity.class; break;
            case AUDIO: player = MusicPlayerActivity.class; break;
            case IMAGE: player = PhotoViewerActivity.class; break;
            case DOCUMENT:
                worker.execute(() -> openDocument(f));
                return;
            case APK:
                worker.execute(() -> openApk(f));
                return;
            default:
                Log.i(TAG, "media files open " + kind + ": nothing to open it with");
                return;
        }
        Intent in = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(f), MediaKinds.mime(name))
                .setClass(this, player)
                .putExtra(PlayScope.EXTRA, scope.encode());
        Log.i(TAG, "media files open " + kind + " -> " + player.getSimpleName() + " scope=" + scope);
        try {
            startActivity(in);
        } catch (RuntimeException e) {
            Log.w(TAG, "media files open: " + e);
        }
    }

    /** The provider's content:// URI for {@code f} (canonicalises it again; null outside /storage). Worker. */
    private Uri shareUri(File f) {
        try {
            return FileProvider.getUriForFile(this, AUTHORITY, f);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "media files share refused: " + e);
            return null;
        }
    }

    /**
     * A document: VIEW with a content:// URI of {@link MediaFileProvider} (worker: path and PackageManager work). The
     * read grant goes only to the resolved target: the default handler by component; with
     * several handlers and none preferred, the system chooser forwards the grant to the one the user picks. No
     * handler: nothing happens.
     */
    private void openDocument(File f) {
        Uri uri = shareUri(f);
        if (uri == null) return;
        String mime = MediaKinds.mime(f.getName());
        Intent in = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        PackageManager pm = getPackageManager();
        ComponentName target = null;
        ResolveInfo def = pm.resolveActivity(in, PackageManager.MATCH_DEFAULT_ONLY);
        List<ResolveInfo> all = pm.queryIntentActivities(in, PackageManager.MATCH_DEFAULT_ONLY);
        if (all.isEmpty()) {
            Log.i(TAG, "media files open DOCUMENT " + mime + ": no app, nothing done");
            main.post(() -> {
                if (!isDestroyed() && browser != null) toast(R.string.files_no_app);
            });
            return;
        }
        if (def != null && def.activityInfo != null && !"android".equals(def.activityInfo.packageName)) {
            target = new ComponentName(def.activityInfo.packageName, def.activityInfo.name);
        } else if (all.size() == 1) {
            target = new ComponentName(all.get(0).activityInfo.packageName, all.get(0).activityInfo.name);
        }
        Intent start = in;
        if (target != null) {
            in.setComponent(target);
        } else {
            start = Intent.createChooser(in, null);
        }
        Log.i(TAG, "media files open DOCUMENT " + mime + " -> "
                + (target != null ? target.flattenToShortString() : "chooser of " + all.size()));
        startOnMain(start, "DOCUMENT");
    }

    /**
     * An APK goes to the system package installer only: resolved among system apps (MATCH_SYSTEM_ONLY, and the
     * handler's app must carry FLAG_SYSTEM), started by component with no chooser, so the read grant reaches that
     * package alone. No system installer: nothing happens. Worker.
     */
    private void openApk(File f) {
        String mime = MediaKinds.mime(f.getName());
        Intent probe = new Intent(Intent.ACTION_VIEW).setDataAndType(
                Uri.parse("content://" + AUTHORITY + "/storage/x.apk"), mime);
        PackageManager pm = getPackageManager();
        ComponentName target = null;
        for (ResolveInfo r : pm.queryIntentActivities(probe,
                PackageManager.MATCH_SYSTEM_ONLY | PackageManager.MATCH_DEFAULT_ONLY)) {
            ActivityInfo ai = r.activityInfo;
            if (ai == null || ai.applicationInfo == null
                    || (ai.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) continue;
            target = new ComponentName(ai.packageName, ai.name);
            break;
        }
        if (target == null) {
            Log.i(TAG, "media files open APK: no system installer, nothing done");
            return;
        }
        Uri uri = shareUri(f);
        if (uri == null) return;
        Intent in = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).setComponent(target);
        Log.i(TAG, "media files open APK " + mime + " -> " + target.flattenToShortString());
        startOnMain(in, "APK");
    }

    private void startOnMain(Intent in, String what) {
        main.post(() -> {
            if (isDestroyed() || browser == null) return;
            try {
                startActivity(in);
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "media files open " + what + ": " + e);
            }
        });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Shared pieces: chip, bar, glyphs (the mockups' SVG paths)
    // -----------------------------------------------------------------------------------------------------------

    FrameLayout chip(int glyph, int color, int size, int glyphSize, int radius) {
        FrameLayout chip = new FrameLayout(this);
        chip.setBackground(Ui.chip(this, color, radius));
        chip.addView(new Glyph(this, glyph, 0xFFFFFFFF, 1.9f),
                MediaUi.at(Ui.px(this, glyphSize), Ui.px(this, glyphSize), Gravity.CENTER));
        return chip;
    }

    /** The used-space bar: 8 px track white 18 %, white fill. */
    static final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;

        Bar(android.content.Context c) {
            super(c);
        }

        void set(float f) {
            frac = Math.max(0, Math.min(1, f));
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float h = getHeight();
            r.set(0, 0, getWidth(), h);
            p.setColor(0x2EFFFFFF);
            cv.drawRoundRect(r, h / 2, h / 2, p);
            if (frac <= 0) return;
            r.set(0, 0, Math.max(h, getWidth() * frac), h);
            p.setColor(Ui.INK_ON);
            cv.drawRoundRect(r, h / 2, h / 2, p);
        }
    }

    /** File and device glyphs on a 24 grid, from the mockups' SVG (build/prism-media/make-mockups.py). */
    static final class Glyph extends View {
        static final int FOLDER = 1, VIDEO = 2, IMAGE = 3, AUDIO = 4, DOC = 5, APK = 6, USB = 7, DRIVE = 8, ALL = 9,
                SORT = 10, SAVER = 11, COPY = 12, CUT = 13, PASTE = 14, BIN = 15;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final int kind;
        private final int color;
        private final float stroke;

        Glyph(android.content.Context c, int kind, int color, float stroke) {
            super(c);
            this.kind = kind;
            this.color = color;
            this.stroke = stroke;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStyle(Paint.Style.STROKE);
            String d = data(kind);
            if (d != null) path.set(PathParser.createPathFromPathData(d));
        }

        private static String data(int kind) {
            switch (kind) {
                case FOLDER: return "M3 7.5a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z";
                case VIDEO: return "M10 9.2l5 2.8-5 2.8z";
                case IMAGE: return "M20.5 16l-5-5-8.5 8";
                case AUDIO: return "M9 17.5V6l10-2v11.5";
                case DOC: return "M7 3h7l5 5v13H7z M14 3v5h5M10 13h6M10 16.5h6";
                case APK: return "M4 8l8-4 8 4v8l-8 4-8-4z M4 8l8 4 8-4M12 12v8";
                case USB: return "M12 21V5 M8.5 8.5L12 5l3.5 3.5 M12 15l-4-2.5V10M12 13l4-2.5V9";
                case DRIVE: return "M7 14h4";
                case SORT: return "M7 4v16M3.5 16.5L7 20l3.5-3.5M14 6h7M14 11h5M14 16h3";
                case SAVER: return "M5 4h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z M9 20.5h6"
                        + "M12 7.3l1.2 2.4 2.6.4-1.9 1.8.5 2.6-2.4-1.3-2.4 1.3.5-2.6-1.9-1.8 2.6-.4z";
                case COPY: return "M10 9h9a1.5 1.5 0 0 1 1.5 1.5v9A1.5 1.5 0 0 1 19 21h-9a1.5 1.5 0 0 1-1.5-1.5v-9A1.5 1.5 0 0 1"
                        + " 10 9z M15.5 9V5A1.5 1.5 0 0 0 14 3.5H5A1.5 1.5 0 0 0 3.5 5v9A1.5 1.5 0 0 0 5 15.5h3.5";
                case CUT: return "M9 6a3 3 0 1 1-6 0a3 3 0 1 1 6 0z M9 18a3 3 0 1 1-6 0a3 3 0 1 1 6 0z"
                        + "M20 4L8.1 15.9 M14.5 14.5L20 20 M8.1 8.1L12 12";
                case PASTE: return "M9 3.5h6v3H9z M15 5h2a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h2"
                        + "M9 12h6M9 16h4";
                case BIN: return "M4 6.5h16 M9.5 6.5V4h5v2.5 M6 6.5L7 20h10l1-13.5";
                default: return null;
            }
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            cv.save();
            cv.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            cv.scale(s, s);
            p.setColor(color);
            p.setStrokeWidth(stroke);
            cv.drawPath(path, p);
            switch (kind) {
                case VIDEO:
                    r.set(3, 5, 21, 19);
                    cv.drawRoundRect(r, 2.5f, 2.5f, p);
                    break;
                case IMAGE:
                    r.set(3, 5, 21, 19);
                    cv.drawRoundRect(r, 2.5f, 2.5f, p);
                    cv.drawCircle(9, 10, 1.6f, p);
                    break;
                case AUDIO:
                    cv.drawCircle(6.5f, 17.5f, 2.5f, p);
                    cv.drawCircle(16.5f, 15.5f, 2.5f, p);
                    break;
                case USB:
                    cv.drawCircle(8, 9.3f, 1, p);
                    r.set(15, 7.6f, 17, 9.6f);
                    cv.drawRect(r, p);
                    cv.drawCircle(12, 19.5f, 1.6f, p);
                    break;
                case DRIVE:
                    r.set(3, 6, 21, 18);
                    cv.drawRoundRect(r, 2.5f, 2.5f, p);
                    cv.drawCircle(16.5f, 14, 1, p);
                    break;
                case ALL:
                    for (float[] q : new float[][] {{4, 4}, {13, 4}, {4, 13}, {13, 13}}) {
                        r.set(q[0], q[1], q[0] + 7, q[1] + 7);
                        cv.drawRoundRect(r, 1.5f, 1.5f, p);
                    }
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }
}
