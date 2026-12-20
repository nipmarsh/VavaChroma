package org.prism.projector;

import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.prism.projector.core.CopyCheck;
import org.prism.projector.core.FileEntry;
import org.prism.projector.core.FileSort;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PlayScope;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The browser of one device inside {@link FilesActivity} (mockup 02), with its own Back stack. Left: the device name,
 * used/total and the category list All / Video / Image / Audio with counts (VAVA's queries: images with a name, music
 * only, videos of 10240 bytes or more; All is their sum). Right: the header (folder name and VAVA's Menu hint) and a
 * 5-column grid.
 * <ul>
 * <li>All: the real folder, sorted by {@link FileSort} (prefs "media" {@code files_sort}; the Menu panel's Sort by).
 * Hidden and unreadable entries are left out. OK enters a folder; Back goes to the parent folder.</li>
 * <li>Video, Audio: flat lists from MediaStore under the device's root.</li>
 * <li>Image: OK (or Right) opens {@link PhotoAlbumsActivity} for the device.</li>
 * </ul>
 * Thumbnails of videos and photos in every view, loaded on a worker into the activity's LruCache. Empty views show
 * VAVA's texts. Keys: Up/Down in the list switch the category, Right enters the grid, Left from the first column
 * returns to the list; Back walks up the folders, then leaves the device.
 */
final class FilesBrowser {
    private static final String TAG = PlayerEngine.TAG;
    static final String PREF_SORT = "files_sort";
    static final int ALL = 0, VIDEO = 1, IMAGE = 2, AUDIO = 3;
    private static final int COLS = 5;
    /** 1080p sizes (mockup 02). */
    private static final int M = 96, LEFT_W = 420, GRID_X = 580, GRID_Y = 250, CELL = 236, GAP = 26, CELL_PAD = 18,
            THUMB_H = 146, ROW_H = 68;
    /**
     * Windowed grid: tiles are built CHUNK_ROWS rows at a time (one chunk per frame up to the wanted row, then more
     * when the focus comes within AHEAD_ROWS of the last built row), so a folder of thousands of files never builds
     * all its views at once. Thumbnails are asked only for the rows on screen plus THUMB_MARGIN rows; a bitmap more
     * than RELEASE_ROWS rows away is dropped from its view (the LruCache may still hold it).
     */
    private static final int CHUNK_ROWS = 4, FIRST_ROWS = 4, AHEAD_ROWS = 2, THUMB_MARGIN = 2, RELEASE_ROWS = 8;

    /** One grid entry. */
    private static final class Item {
        final String path;
        final String name;
        final boolean dir;
        final MediaKinds.Kind kind;
        final long mediaId;
        final Uri table;

        Item(String path, String name, boolean dir, long mediaId, Uri table) {
            this.path = path;
            this.name = name;
            this.dir = dir;
            this.kind = dir ? MediaKinds.Kind.FOLDER : MediaKinds.of(name);
            this.mediaId = mediaId;
            this.table = table;
        }
    }

    /** Same entries in the same order (path and folder flag): the grid on screen is still right. */
    private static boolean same(List<Item> x, List<Item> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) {
            if (x.get(i).dir != y.get(i).dir || !x.get(i).path.equals(y.get(i).path)) return false;
        }
        return true;
    }

    /** A folder left behind in All: where it was and which item had the focus. */
    private static final class Frame {
        final String dir;
        final int focus;
        int scrollY = -1;           // the grid's scroll when the folder was left, restored on Back

        Frame(String dir, int focus) {
            this.dir = dir;
            this.focus = focus;
        }
    }

    final FilesActivity a;
    final FilesActivity.Device device;
    private final SharedPreferences prefs;
    private final FrameLayout page;
    private final TextView sub, header, empty;
    private final LinearLayout grid;
    private final ScrollView scroll;
    private final View[] rows = new View[4];
    private final TextView[] counts = new TextView[4];
    /** Built tiles: tiles.get(i) shows items.get(i); only the first tiles.size() items have views. */
    private final List<View> tiles = new ArrayList<>();
    /** Per built tile: its thumbnail view (null when it has none) and 0 not asked, 1 asked, 2 shown. */
    private final List<ImageView> thumbViews = new ArrayList<>();
    private final List<Integer> thumbState = new ArrayList<>();
    private LinearLayout lastRow;
    /** Rows of thumbnails wanted now (worker check): tasks for tiles outside are skipped. */
    private volatile int wantFrom, wantTo = -1;
    /** Bumped by every fill(): pending chunk posts of an older grid stop. */
    private int fillGen;
    private List<Item> items = new ArrayList<>();
    private List<FileEntry> entries = new ArrayList<>();
    private final Deque<Frame> stack = new ArrayDeque<>();
    private String dir;
    private int shown = ALL, listFocus = ALL, gridFocus;
    /** The scroll the next fill() puts back (Back to a folder, a refresh); -1: a new list starts at the top. */
    private int restoreScrollY = -1;
    private boolean inGrid;
    private volatile int gen;
    private boolean closed;
    private FilesMenu menu;

    FilesBrowser(FilesActivity a, FilesActivity.Device device) {
        this.a = a;
        this.device = device;
        this.dir = device.root;
        prefs = a.getSharedPreferences(VideoPlayerActivity.PREFS, Context.MODE_PRIVATE);
        page = new FrameLayout(a);
        Ui.noClip(page);
        // each part stays in its own bounds: grid rows scrolled up never draw over the header and the clock (the
        // scroll's padding leaves room for the focus ring and scale-up)
        page.setClipChildren(true);
        int m = Ui.px(a, M);

        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(left);
        left.addView(MediaUi.label(a, device.name, 40, 700, Ui.INK_ON));
        sub = MediaUi.label(a, device.total >= 0 ? FilesActivity.usedText(device) : "", 26, 500, Ui.INK_DIM);
        MediaUi.tabular(sub);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.px(a, 8);
        left.addView(sub, sp);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(panel);
        int pp = Ui.px(a, 10);
        panel.setPadding(pp, pp, pp, pp);
        panel.setBackground(Ui.shape(0x0DFFFFFF, Ui.fx(a, 28), Math.max(1, Math.round(Ui.fx(a, 1.5f))), 0x14FFFFFF));
        int[] glyphs = {FilesActivity.Glyph.ALL, FilesActivity.Glyph.VIDEO, FilesActivity.Glyph.IMAGE,
                FilesActivity.Glyph.AUDIO};
        int[] labels = {R.string.media_all, R.string.media_video, R.string.media_image, R.string.media_audio};
        for (int i = 0; i < 4; i++) {
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setFocusable(true);
            r.setFocusableInTouchMode(true);
            r.setDefaultFocusHighlightEnabled(false);
            r.setBackground(rowBg(a));
            r.setPadding(Ui.px(a, 26), 0, Ui.px(a, 26), 0);
            r.addView(new FilesActivity.Glyph(a, glyphs[i], Ui.INK_ON, 1.8f),
                    new LinearLayout.LayoutParams(Ui.px(a, 32), Ui.px(a, 32)));
            TextView l = MediaUi.label(a, a.getText(labels[i]), 27, 500, Ui.INK_ON);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = Ui.px(a, 20);
            r.addView(l, lp);
            counts[i] = MediaUi.label(a, "", 24, 400, Ui.INK_DIM);
            MediaUi.tabular(counts[i]);
            r.addView(counts[i], new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.px(a, ROW_H));
            if (i > 0) rp.topMargin = Ui.px(a, 6);
            panel.addView(r, rp);
            rows[i] = r;
        }
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.topMargin = Ui.px(a, 36);
        left.addView(panel, pl);
        FrameLayout.LayoutParams lpl = MediaUi.at(Ui.px(a, LEFT_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lpl.setMargins(m, Ui.px(a, 170), 0, 0);
        page.addView(left, lpl);

        // header: the folder's name, VAVA's Menu hint at the right
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        header = MediaUi.label(a, device.name, 28, 500, Ui.INK_ON);
        head.addView(header, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout key = new FrameLayout(a);
        key.setBackground(Ui.shape(Color.TRANSPARENT, Ui.fx(a, 8), Math.max(1, Math.round(Ui.fx(a, 1.5f))), 0x73FFFFFF));
        key.addView(new MediaUi.Glyph(a, MediaUi.G_MENU, Ui.INK), MediaUi.at(Ui.px(a, 22), Ui.px(a, 22), Gravity.CENTER));
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(Ui.px(a, 48), Ui.px(a, 30));
        kp.leftMargin = Ui.px(a, 40);
        kp.rightMargin = Ui.px(a, 14);
        head.addView(key, kp);
        head.addView(MediaUi.label(a, a.getText(R.string.media_menu_hint), 22, 400, Ui.INK),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams hp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(a, 48),
                Gravity.TOP | Gravity.START);
        hp.setMargins(Ui.px(a, GRID_X), Ui.px(a, 170), m, 0);
        page.addView(head, hp);

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setSmoothScrollingEnabled(true);
        scroll.setClipToPadding(false);
        scroll.setFocusable(false);
        Ui.noClip(scroll);
        // a 40 px fading edge keeps the focused row clear of the cut, and fades the rows that are cut (the page clips
        // the scroll to its bounds: see below)
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.px(a, 40));
        int pad = Ui.px(a, 24);
        scroll.setPadding(Ui.px(a, 20), pad, Ui.px(a, 20), pad);
        grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(grid);
        scroll.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> updateThumbs());
        FrameLayout.LayoutParams gp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START);
        gp.leftMargin = Ui.px(a, GRID_X) - Ui.px(a, 20);
        gp.topMargin = Ui.px(a, GRID_Y) - pad;
        page.addView(scroll, gp);

        empty = MediaUi.label(a, "", 30, 500, Ui.INK_DIM);
        empty.setVisibility(View.GONE);
        empty.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams ep = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START);
        ep.leftMargin = Ui.px(a, GRID_X);
        ep.topMargin = Ui.px(a, GRID_Y);
        ep.rightMargin = m;
        ep.bottomMargin = Ui.px(a, 120);
        page.addView(empty, ep);

        a.root.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (device.total < 0) {
            a.worker.execute(() -> {
                File f = new File(device.root);
                device.total = f.getTotalSpace();
                device.free = f.getUsableSpace();
                a.main.post(() -> {
                    if (!closed) sub.setText(FilesActivity.usedText(device));
                });
            });
        }
        loadCounts();
        show(ALL, 0);
        focusList(ALL);
    }

    /** Fill white 12 % when its category is shown, the focus ring (white 22 %, 3 px) when focused. */
    private static StateListDrawable rowBg(Context c) {
        float r = Ui.fx(c, 20);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.shape(HomeUi.FILL_FOCUS, r, Ui.px(c, 3), 0xE6FFFFFF));
        s.addState(new int[] {android.R.attr.state_selected}, Ui.shape(0x1FFFFFFF, r, 0, 0));
        s.addState(new int[] {}, new ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    void close() {
        closed = true;
        gen++;
        fillGen++;
        if (menu != null) menu.close();
        a.root.removeView(page);
    }

    /** Back from another screen: counts and the shown view again, the focus kept on the same file. */
    void refresh() {
        loadCounts();
        String keep = gridFocus < items.size() ? items.get(gridFocus).path : null;
        restoreScrollY = scroll.getScrollY();      // used only if the list changed and the grid is filled again
        reload(keep, gridFocus, true);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Data (worker)
    // -----------------------------------------------------------------------------------------------------------

    private String like() {
        return device.root.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%";
    }

    private static Uri table(int category) {
        switch (category) {
            case IMAGE: return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
            case AUDIO: return MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
            default: return MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        }
    }

    /** VAVA's category queries: images with a name, music only, videos of 10240 bytes or more. */
    private static String where(int category) {
        String w = MediaStore.MediaColumns.DATA + " LIKE ? ESCAPE '\\'";
        switch (category) {
            case IMAGE: return w + " AND " + MediaStore.MediaColumns.DISPLAY_NAME + " != ''";
            case AUDIO: return w + " AND " + MediaStore.Audio.AudioColumns.IS_MUSIC + " = 1";
            default: return w + " AND " + MediaStore.MediaColumns.SIZE + " >= " + PlaylistLoader.MIN_VIDEO_BYTES;
        }
    }

    private void loadCounts() {
        final String like = like();
        a.worker.execute(() -> {
            final int[] n = new int[4];
            for (int c : new int[] {VIDEO, IMAGE, AUDIO}) {
                try (Cursor cur = a.getContentResolver().query(table(c), new String[] {MediaStore.MediaColumns._ID},
                        where(c), new String[] {like}, null)) {
                    n[c] = cur == null ? 0 : cur.getCount();
                } catch (RuntimeException e) {
                    Log.w(TAG, "media files count " + c + ": " + e);
                }
            }
            n[ALL] = n[VIDEO] + n[IMAGE] + n[AUDIO];
            a.main.post(() -> {
                if (closed) return;
                for (int i = 0; i < 4; i++) counts[i].setText(String.valueOf(n[i]));
                Log.i(TAG, "media files counts all=" + n[ALL] + " video=" + n[VIDEO] + " image=" + n[IMAGE]
                        + " audio=" + n[AUDIO]);
            });
        });
    }

    private FileSort.By sortBy() {
        try {
            return FileSort.By.valueOf(prefs.getString(PREF_SORT, FileSort.By.NAME.name()));
        } catch (IllegalArgumentException e) {
            return FileSort.By.NAME;
        }
    }

    /** Shows {@code category} (All: the current folder), with the focus on {@code focus} once loaded. */
    private void show(int category, int focus) {
        shown = category;
        for (int i = 0; i < 4; i++) rows[i].setSelected(i == category);
        reload(null, focus);
    }

    private void reload(String keepPath, int focus) {
        reload(keepPath, focus, false);
    }

    /**
     * Lists the shown view on the worker, then fills the grid. {@code soft} (back from another screen): when the list
     * is unchanged (same entries, same order), the grid on screen stays as it is, thumbnails and focus included.
     */
    private void reload(final String keepPath, final int focus, final boolean soft) {
        final int g = ++gen;
        final int category = shown;
        final String folder = dir;
        final FileSort.By by = sortBy();
        final String like = like();
        header.setText(category == VIDEO ? a.getText(R.string.media_video)
                : category == AUDIO ? a.getText(R.string.media_audio)
                : folder.equals(device.root) ? device.name : new File(folder).getName());
        a.worker.execute(() -> {
            List<FileEntry> list = new ArrayList<>();
            List<Item> out = new ArrayList<>();
            if (category == ALL) {
                // confined to the device: a folder that resolves outside its root (a link) goes back to the root
                String canon;
                try {
                    canon = new File(folder).getCanonicalPath();
                } catch (IOException e) {
                    canon = null;
                }
                if ((canon == null || !(canon.equals(device.root) || canon.startsWith(device.root + "/")))
                        && folder.equals(device.root)) {
                    // the root itself cannot be read (a stick going away): an empty grid, not a reload loop (N2)
                    Log.w(TAG, "media files root " + folder + " unreadable");
                    a.main.post(() -> {
                        if (closed || g != gen) return;
                        entries = new ArrayList<>();
                        items = new ArrayList<>();
                        fill(0);
                    });
                    return;
                }
                if (canon == null || !(canon.equals(device.root) || canon.startsWith(device.root + "/"))) {
                    Log.w(TAG, "media files folder " + folder + " is outside " + device.root + ": back to the root");
                    a.main.post(() -> {
                        if (closed || g != gen) return;
                        stack.clear();
                        dir = device.root;
                        reload(null, 0);
                    });
                    return;
                }
                File[] files = new File(folder).listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (MediaKinds.hidden(f.getName()) || !f.canRead()) continue;
                        list.add(new FileEntry(f.getAbsolutePath(), f.getName(), f.isDirectory(),
                                f.isDirectory() ? 0 : f.length(), f.lastModified()));
                    }
                }
                list = FileSort.sort(list, by);
                for (FileEntry e : list) out.add(new Item(e.path, e.name, e.dir, -1, null));
            } else {
                Uri t = table(category);
                Map<String, Long> ids = new HashMap<>();
                try (Cursor cur = a.getContentResolver().query(t,
                        new String[] {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA},
                        where(category), new String[] {like}, null)) {
                    while (cur != null && cur.moveToNext()) {
                        String p = cur.getString(1);
                        if (p == null || MediaKinds.hidden(new File(p).getName()) || p.contains("/.")) continue;
                        ids.put(p, cur.getLong(0));
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "media files list " + category + ": " + e);
                }
                MediaKinds.Kind kind = category == AUDIO ? MediaKinds.Kind.AUDIO : MediaKinds.Kind.VIDEO;
                for (String p : PlayScope.order(new ArrayList<>(ids.keySet()), kind)) {
                    out.add(new Item(p, new File(p).getName(), false, ids.get(p), t));
                }
            }
            final List<FileEntry> doneEntries = list;
            a.main.post(() -> {
                if (closed || g != gen) return;
                if (soft && same(out, items)) {
                    Log.i(TAG, "media files show " + name(category) + ": unchanged, grid kept");
                    return;
                }
                entries = doneEntries;
                items = out;
                int f = focus;
                if (keepPath != null) {
                    for (int i = 0; i < out.size(); i++) {
                        if (out.get(i).path.equals(keepPath)) f = i;
                    }
                }
                Log.i(TAG, "media files show " + name(category) + " " + (category == ALL ? folder : device.root)
                        + " items=" + out.size() + " sort=" + by);
                fill(f);
            });
        });
    }

    private static String name(int category) {
        return category == ALL ? "all" : category == VIDEO ? "video" : category == IMAGE ? "image" : "audio";
    }

    // -----------------------------------------------------------------------------------------------------------
    // Grid
    // -----------------------------------------------------------------------------------------------------------

    private void fill(int focus) {
        boolean hadGridFocus = inGrid;
        final int fg = ++fillGen;
        final int keepY = restoreScrollY;
        restoreScrollY = -1;
        // the focused tile goes with the old grid: the focus waits on the grid, not on the All row of the side list
        Ui.parkFocus(grid);
        grid.removeAllViews();
        tiles.clear();
        thumbViews.clear();
        thumbState.clear();
        lastRow = null;
        wantFrom = 0;
        wantTo = -1;
        scroll.scrollTo(0, Math.max(0, keepY));       // final once laid out (focusAfterLayout)
        if (items.isEmpty()) {
            empty.setText(shown == VIDEO ? R.string.media_empty_video : shown == AUDIO ? R.string.media_empty_audio
                    : R.string.media_empty);
            empty.setVisibility(View.VISIBLE);
        } else {
            empty.setVisibility(View.GONE);
        }
        gridFocus = Math.max(0, Math.min(Math.max(0, items.size() - 1), focus));
        // the focus wanted now: a tile listener may rewrite gridFocus while tiles are added (Task 19 N1)
        final int want = gridFocus;
        final int target = Math.max(FIRST_ROWS, gridFocus / COLS + 1 + AHEAD_ROWS);
        // the first chunk now (the first screen is there at once), the rest one chunk per frame up to the focus row
        buildRows(CHUNK_ROWS);
        Runnable focusNow = () -> {
            if (menu != null && menu.isOpen()) {
                // A new sort under the open panel: the panel keeps the focus; closing it puts it back on gridFocus.
                Ui.unpark(grid);
            } else if (hadGridFocus) {
                gridFocus = want;
                if (tiles.isEmpty()) {
                    Ui.unpark(grid);
                    focusList(shown);
                } else {
                    // after the layout, with the scroll put back where the folder was (Back) or kept (a refresh)
                    Ui.focusAfterLayout(scroll, keepY, tiles.get(Math.min(gridFocus, tiles.size() - 1)), grid);
                }
                Log.i(TAG, "media files focus " + gridFocus);
            } else {
                Ui.unpark(grid);
                if (!inGrid) gridFocus = want;
                if (keepY >= 0) Ui.focusAfterLayout(scroll, keepY, grid, null);   // scroll only: grid is not focusable
            }
            scroll.post(this::updateThumbs);
        };
        if (tiles.size() >= Math.min(items.size(), target * COLS)) {
            focusNow.run();
        } else {
            a.main.post(new Runnable() {
                @Override public void run() {
                    if (closed || fg != fillGen) return;
                    buildRows(CHUNK_ROWS);
                    if (tiles.size() >= Math.min(items.size(), target * COLS)) focusNow.run();
                    else a.main.post(this);
                }
            });
        }
    }

    /** Appends up to {@code n} rows of tiles after the built ones. */
    private void buildRows(int n) {
        int end = Math.min(items.size(), (tiles.size() / COLS + n) * COLS);
        for (int i = tiles.size(); i < end; i++) {
            if (i % COLS == 0) {
                lastRow = new LinearLayout(a);
                lastRow.setOrientation(LinearLayout.HORIZONTAL);
                Ui.noClip(lastRow);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rp.topMargin = Ui.px(a, GAP);
                grid.addView(lastRow, rp);
            }
            FrameLayout t = tile(items.get(i));
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) t.getLayoutParams();
            if (i % COLS > 0) p.setMarginStart(Ui.px(a, GAP));
            final int index = i;
            t.setOnFocusChangeListener((v, f) -> {
                if (f) gridFocus = index;
            });
            lastRow.addView(t, p);
            tiles.add(t);
        }
    }

    /** More rows when the focus nears the last built row (and for a move past it). */
    private void ensureBuilt(int index) {
        int needRows = index / COLS + 1 + AHEAD_ROWS;
        if (tiles.size() >= items.size() || tiles.size() >= needRows * COLS) return;
        buildRows(Math.max(CHUNK_ROWS, needRows - tiles.size() / COLS));
        scroll.post(this::updateThumbs);
    }

    /**
     * Thumbnails for the rows on screen (plus a margin) only: asked once per tile; tiles far from the view drop their
     * bitmap so a long folder does not keep hundreds in memory (asked again when they come back).
     */
    private void updateThumbs() {
        if (closed || tiles.isEmpty()) return;
        int rowPx = Ui.px(a, CELL) + Ui.px(a, GAP);
        int y = scroll.getScrollY(), h = Math.max(rowPx, scroll.getHeight());
        int firstRow = Math.max(0, y / rowPx - THUMB_MARGIN);
        int endRow = (y + h) / rowPx + THUMB_MARGIN;
        wantFrom = firstRow * COLS;
        wantTo = Math.min(tiles.size() - 1, (endRow + 1) * COLS - 1);
        int keepFrom = Math.max(0, (firstRow - RELEASE_ROWS) * COLS), keepTo = (endRow + 1 + RELEASE_ROWS) * COLS - 1;
        for (int i = 0; i < thumbViews.size(); i++) {
            ImageView iv = thumbViews.get(i);
            if (iv == null) continue;
            int st = thumbState.get(i);
            if (i >= wantFrom && i <= wantTo) {
                if (st == 0) {
                    thumbState.set(i, 1);
                    loadThumb(i, iv, items.get(i));
                }
            } else if (st == 2 && (i < keepFrom || i > keepTo)) {
                iv.setImageDrawable(null);
                thumbState.set(i, 0);
            }
        }
    }

    private FrameLayout tile(Item it) {
        FrameLayout t = HomeUi.tile(a, CELL, CELL);
        t.setFocusableInTouchMode(true);
        LinearLayout inner = new LinearLayout(a);
        inner.setOrientation(LinearLayout.VERTICAL);
        int in = Ui.px(a, CELL_PAD);
        inner.setPadding(in, in, in, 0);
        int tw = Ui.px(a, CELL) - 2 * in, th = Ui.px(a, THUMB_H);
        FrameLayout top = new FrameLayout(a);
        boolean thumb = it.kind == MediaKinds.Kind.VIDEO || it.kind == MediaKinds.Kind.IMAGE;
        if (thumb) {
            top.setBackground(Ui.shape(Ui.FILL, Ui.fx(a, 18), 0, 0));
            top.addView(new FilesActivity.Glyph(a, glyph(it.kind), 0xE6FFFFFF, 1.8f),
                    MediaUi.at(Ui.px(a, 40), Ui.px(a, 40), Gravity.CENTER));
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final float r = Ui.fx(a, 18);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
                }
            });
            iv.setClipToOutline(true);
            top.addView(iv, MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER));
            Bitmap hit = a.cache.get(thumbKey(it));
            if (hit != null) iv.setImageBitmap(hit);
            thumbViews.add(iv);
            thumbState.add(hit != null ? 2 : 0);
        } else {
            thumbViews.add(null);
            thumbState.add(0);
            top.addView(a.chip(glyph(it.kind), chipColor(it.kind), 92, 52, 26),
                    MediaUi.at(Ui.px(a, 92), Ui.px(a, 92), Gravity.CENTER));
        }
        inner.addView(top, new LinearLayout.LayoutParams(tw, th));
        TextView name = MediaUi.label(a, it.name, 22, 500, Ui.INK_ON);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = Ui.px(a, 14);
        inner.addView(name, np);
        t.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        return t;
    }

    private static int glyph(MediaKinds.Kind k) {
        switch (k) {
            case FOLDER: return FilesActivity.Glyph.FOLDER;
            case VIDEO: return FilesActivity.Glyph.VIDEO;
            case IMAGE: return FilesActivity.Glyph.IMAGE;
            case AUDIO: return FilesActivity.Glyph.AUDIO;
            case APK: return FilesActivity.Glyph.APK;
            default: return FilesActivity.Glyph.DOC;
        }
    }

    private static int chipColor(MediaKinds.Kind k) {
        switch (k) {
            case FOLDER: return MediaUi.CHIP_FOLDER;
            case VIDEO: return MediaUi.CHIP_VIDEO;
            case IMAGE: return MediaUi.CHIP_IMAGE;
            case AUDIO: return MediaUi.CHIP_AUDIO;
            case APK: return MediaUi.CHIP_APK;
            default: return MediaUi.CHIP_DOCUMENT;
        }
    }

    private String thumbKey(Item it) {
        return it.path + "@" + thumbW() + "x" + Ui.px(a, THUMB_H);
    }

    private int thumbW() {
        return Ui.px(a, CELL) - 2 * Ui.px(a, CELL_PAD);
    }

    /**
     * MediaStore's thumbnail when the row is known (categories), else one made from the file (All). Skipped on the
     * worker when the tile has left the wanted rows meanwhile (asked again when it comes back).
     */
    private void loadThumb(final int index, final ImageView iv, final Item it) {
        final String key = thumbKey(it);
        final int w = thumbW(), h = Ui.px(a, THUMB_H);
        final int g = gen, fg = fillGen;
        a.thumbs.execute(() -> {
            if (g != gen || closed) return;
            if (index < wantFrom || index > wantTo) {
                a.main.post(() -> {
                    if (fg == fillGen && index < thumbState.size() && thumbState.get(index) == 1) {
                        thumbState.set(index, 0);
                    }
                });
                return;
            }
            Bitmap bm = null;
            Size size = new Size(Math.max(1, w), Math.max(1, h));
            try {
                if (it.mediaId >= 0 && it.table != null) {
                    bm = a.getContentResolver().loadThumbnail(ContentUris.withAppendedId(it.table, it.mediaId), size, null);
                } else if (it.kind == MediaKinds.Kind.VIDEO) {
                    bm = ThumbnailUtils.createVideoThumbnail(new File(it.path), size, null);
                } else {
                    bm = ThumbnailUtils.createImageThumbnail(new File(it.path), size, null);
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "media files thumb " + it.name + ": " + e);
            }
            final Bitmap done = bm;
            a.main.post(() -> {
                if (a.isDestroyed()) return;
                if (done != null) a.cache.put(key, done);
                if (g != gen || fg != fillGen || index >= thumbState.size()) return;
                // a failed thumbnail stays "shown" (the placeholder): it is not asked again on every scroll
                thumbState.set(index, 2);
                if (done != null) iv.setImageBitmap(done);
            });
        });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    private void focusList(int i) {
        inGrid = false;
        listFocus = Math.max(0, Math.min(3, i));
        rows[listFocus].requestFocus();
    }

    private void focusGrid(int i) {
        if (tiles.isEmpty()) return;
        ensureBuilt(Math.min(i, items.size() - 1));
        inGrid = true;
        gridFocus = Math.max(0, Math.min(tiles.size() - 1, i));
        tiles.get(gridFocus).requestFocus();
    }

    /** Keys while the browser is open; false lets the activity close it (Back at the top). */
    boolean onKey(KeyEvent e) {
        if (menu != null && menu.isOpen()) return menu.onKey(e);
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        switch (k) {
            case KeyEvent.KEYCODE_BACK:
                if (!first) return true;
                if (shown == ALL && !stack.isEmpty()) {
                    up();
                    return true;
                }
                return false; // the activity leaves the device
            case KeyEvent.KEYCODE_MENU:
                if (first && shown != IMAGE && (inGrid || listFocus == shown)) openMenu();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) move(k, first);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first) ok();
                return true;
            default:
                return false;
        }
    }

    private void move(int k, boolean first) {
        if (!inGrid) {
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                int to = listFocus + (k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                if (to < 0 || to > 3) {
                    MediaUi.shake(rows[listFocus]);
                    return;
                }
                focusList(to);
                // as VAVA's list: moving onto a category shows it; Image opens its albums only on OK or Right
                if (to != IMAGE && to != shown) {
                    if (to == ALL) {
                        stack.clear();
                        dir = device.root;
                    }
                    show(to, 0);
                }
            } else if (k == KeyEvent.KEYCODE_DPAD_RIGHT && first) {
                if (listFocus == IMAGE) openAlbums();
                else if (listFocus == shown) focusGrid(gridFocus);
            }
            return;
        }
        int i = gridFocus;
        int to;
        if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (i % COLS == 0) {
                focusList(shown);
                return;
            }
            to = i - 1;
        } else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
            to = (i % COLS == COLS - 1) ? -1 : i + 1;
        } else if (k == KeyEvent.KEYCODE_DPAD_UP) {
            to = i - COLS;
        } else {
            int n = items.size();
            to = i + COLS < n ? i + COLS : (i / COLS < (n - 1) / COLS ? n - 1 : -1);
        }
        if (to < 0 || to >= items.size()) MediaUi.shake(tiles.get(i));
        else focusGrid(to);
    }

    private void ok() {
        if (!inGrid) {
            if (listFocus == IMAGE) openAlbums();
            else if (listFocus == shown) focusGrid(gridFocus);
            return;
        }
        if (gridFocus >= items.size()) return;
        Item it = items.get(gridFocus);
        if (it.dir) {
            Frame left = new Frame(dir, gridFocus);
            left.scrollY = scroll.getScrollY();
            stack.push(left);
            dir = it.path;
            Log.i(TAG, "media files enter " + dir);
            reload(null, 0);
            return;
        }
        final PlayScope scope;
        if (shown == ALL) {
            scope = PlayScope.folder(dir);
        } else {
            scope = PlayScope.category(device.root, shown == AUDIO ? MediaKinds.Kind.AUDIO : MediaKinds.Kind.VIDEO);
        }
        final int g = gen;
        a.worker.execute(() -> {
            // the real path, on the worker (one stat on a possibly sleeping stick); it must stay on this device
            String path;
            try {
                path = new File(it.path).getCanonicalPath();
            } catch (IOException e) {
                Log.w(TAG, "media files open " + it.path + ": " + e);
                return;
            }
            if (!path.startsWith(device.root + "/")) {
                Log.w(TAG, "media files open refused: " + path + " is outside " + device.root);
                return;
            }
            final String real = path;
            a.main.post(() -> {
                if (!closed && g == gen) a.open(real, scope);
            });
        });
    }

    private void up() {
        Frame f = stack.pop();
        String from = dir;                  // the folder we leave: its tile gets the focus back (by path, then index)
        dir = f.dir;
        Log.i(TAG, "media files up " + dir);
        restoreScrollY = f.scrollY;
        reload(from, f.focus);
    }

    private void openAlbums() {
        Log.i(TAG, "media files albums " + device.root);
        try {
            a.startActivity(new Intent(a, PhotoAlbumsActivity.class).putExtra(PhotoAlbumsActivity.EXTRA_VOLUME, device.root));
        } catch (RuntimeException e) {
            Log.w(TAG, "media files albums: " + e);
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Menu panel (mockup 03) and the file operations
    // -----------------------------------------------------------------------------------------------------------

    private Item focusedItem() {
        return inGrid && gridFocus < items.size() && gridFocus < tiles.size() ? items.get(gridFocus) : null;
    }

    private final FilesMenu.Host host = new FilesMenu.Host() {
        @Override public FrameLayout menuRoot() {
            return a.root;
        }

        @Override public CharSequence menuTitle() {
            Item it = focusedItem();
            return it != null ? it.name : header.getText();
        }

        @Override public boolean hasItem() {
            return focusedItem() != null;
        }

        @Override public boolean itemIsImage() {
            Item it = focusedItem();
            return it != null && !it.dir && it.kind == MediaKinds.Kind.IMAGE;
        }

        @Override public boolean inAll() {
            return shown == ALL;
        }

        @Override public boolean canPaste() {
            return a.hasClip();
        }

        @Override public FileSort.By sortBy() {
            return FilesBrowser.this.sortBy();
        }

        @Override public void applySort(FileSort.By by) {
            FilesBrowser.this.applySort(by);
        }

        @Override public void setScreensaver() {
            Item it = focusedItem();
            if (it == null) return;
            final File f = new File(it.path);
            a.worker.execute(() -> {
                boolean ok = Screensaver.set(a, f);
                a.main.post(() -> {
                    if (!a.isDestroyed()) a.toast(ok ? R.string.media_screensaver_ok : R.string.media_screensaver_failed);
                });
            });
        }

        @Override public void copy(boolean cut) {
            Item it = focusedItem();
            if (it != null) a.setClip(it.path, cut);
        }

        @Override public void paste() {
            if (shown != ALL) return;
            a.paste(dir, () -> {
                if (closed) return;
                loadCounts();
                String keep = gridFocus < items.size() ? items.get(gridFocus).path : null;
                reload(keep, gridFocus);
            });
        }

        @Override public void askDelete() {
            Item it = focusedItem();
            if (it != null) FilesBrowser.this.askDelete(it);
        }

        @Override public void menuClosed() {
            menu = null;
            if (inGrid && gridFocus < tiles.size()) tiles.get(gridFocus).requestFocus();
            else rows[listFocus].requestFocus();
        }
    };

    private void openMenu() {
        if (!FilesMenu.hasRows(host)) return;
        menu = new FilesMenu(a, host);
        menu.open();
    }

    /**
     * Delete (VAVA's question; Cancel has the focus): the canonical path must pass {@link CopyCheck#deletable} (never
     * a volume root or internal storage's Android folder), then a recursive delete that never follows a link, the
     * scan, and the grid again. "Failed to delete" when anything is left.
     */
    private void askDelete(final Item it) {
        final int g = gen;
        a.worker.execute(() -> {
            String path;
            try {
                path = new File(it.path).getCanonicalPath();
            } catch (IOException e) {
                path = null;
            }
            final String real = path;
            final boolean ok = real != null && CopyCheck.deletable(real)
                    && (real.equals(device.root) || real.startsWith(device.root + "/"));
            a.main.post(() -> {
                if (closed || g != gen) return;
                if (!ok) {
                    Log.w(TAG, "media files delete refused: " + it.path + " (" + real + ")");
                    a.toast(R.string.media_delete_failed);
                    return;
                }
                Log.i(TAG, "media files delete asked " + real + (it.dir ? " (folder)" : ""));
                a.showCard(new FilesMenu.Question(a.root, a.getText(it.dir ? R.string.media_delete_folder
                        : R.string.media_delete_file), it.name, false, a.getText(R.string.media_delete),
                        a.getText(R.string.media_cancel), 1, (button, always) -> {
                            a.showCard(null);
                            if (button == 0) {
                                delete(real);
                            } else {
                                // Cancel or Back: the Menu panel again with Delete focused (the tile is focused
                                // again first, so the panel names the same file)
                                Log.i(TAG, "media files delete cancelled");
                                if (!closed && inGrid && FilesMenu.hasRows(host)) {
                                    menu = new FilesMenu(a, host);
                                    menu.openAtDelete();
                                }
                            }
                        }));
            });
        });
    }

    private void delete(final String real) {
        final FilesMenu.Busy[] holder = new FilesMenu.Busy[1];
        final FilesMenu.Busy busy = new FilesMenu.Busy(a.root, a.getText(R.string.media_deleting), () -> {
            if (a.card == holder[0]) a.showCard(null);
            Log.i(TAG, "media files deleting card closed by Back (the delete goes on)");
        });
        holder[0] = busy;
        a.showCard(busy);
        a.worker.execute(() -> {
            List<String> changed = new ArrayList<>();
            boolean ok = FileOps.delete(new File(real), changed);
            Log.i(TAG, "media files deleted " + real + " ok=" + ok + " files=" + changed.size());
            FileOps.scan(a, changed);
            a.main.post(() -> {
                busy.dismiss();
                if (a.card == busy) a.showCard(null);
                if (a.isDestroyed()) return;
                if (!ok) a.toast(R.string.media_delete_failed);
                if (closed) return;
                loadCounts();
                reload(null, gridFocus);
            });
        });
    }

    private void applySort(FileSort.By by) {
        if (by == sortBy()) return;
        prefs.edit().putString(PREF_SORT, by.name()).apply();
        Log.i(TAG, "media files sort " + by);
        String keep = gridFocus < items.size() ? items.get(gridFocus).path : null;
        reload(keep, gridFocus);
    }
}
