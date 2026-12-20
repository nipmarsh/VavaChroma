package org.prism.projector;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.MediaStore;
import android.util.Log;
import android.util.LruCache;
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
import android.widget.TextClock;
import android.widget.TextView;

import org.prism.projector.core.Albums;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PlayScope;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Files > Image as albums (mockup 14): a full page with the glow, the wordmark and the clock, the title "Image" with
 * the volume's name and the focus counter, then one tile per folder (Albums.group over MediaStore.Images of the
 * volume): a 2x2 collage of its first four photos, its name (the volume root is "Local storage") and its count, 4
 * per row. OK opens the album's photo grid on the same screen (5 columns); OK there opens the viewer with the album
 * as its scope. Back goes from the grid to the albums, then leaves. Extra {@link #EXTRA_VOLUME} (default: internal
 * storage). Thumbnails come from MediaStore on a worker.
 */
public class PhotoAlbumsActivity extends Activity {
    private static final String TAG = PlayerEngine.TAG;
    static final String EXTRA_VOLUME = "volumeRoot";
    private static final int ALBUM_COLS = 4, PHOTO_COLS = 5;
    /** 1080p sizes (mockup 14 at half its 4K size). */
    private static final int M = 96, GAP = 36, ALBUM_W = 402, ALBUM_H = 340, CELL_GAP = 8, INNER = 18,
            PHOTO_W = 320, PHOTO_H = 250, THUMB_RADIUS = 14;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbs = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b.getAllocationByteCount();
        }
    };
    private final Map<String, Long> ids = new HashMap<>();

    private String volume;
    private TextView title, sub, counter;
    private ScrollView scroll;
    private LinearLayout grid;
    private TextView empty;
    private final List<View> tiles = new ArrayList<>();
    private List<Albums.Album> albums = new ArrayList<>();
    /** The album shown as a photo grid, or null for the albums. */
    private Albums.Album open;
    private List<String> photos = new ArrayList<>();
    private int albumFocus, photoFocus;
    /** The albums' scroll when an album was opened (put back on Back), and the scroll the next focusTile restores. */
    private int albumScrollY, pendingY = -1;
    private volatile int built;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        volume = getIntent().getStringExtra(EXTRA_VOLUME);
        if (volume == null || volume.isEmpty()) volume = Environment.getExternalStorageDirectory().getAbsolutePath();
        try {
            volume = new File(volume).getCanonicalPath();
        } catch (IOException ignored) {
            // keep it as given
        }
        build();
        load(null);
    }

    /**
     * Back from the viewer (or any screen above): photos may have been deleted there, so the albums are read again and
     * the same album (or the albums) is shown with the focus where it was, clamped to the new list.
     */
    @Override protected void onRestart() {
        super.onRestart();
        final String openDir = open == null ? null : open.dir;
        View f = getCurrentFocus();
        final int at = open == null ? Math.max(0, tiles.indexOf(f)) : photoFocus;
        final int y = scroll.getScrollY();      // the grid comes back where it was, not scrolled from the top
        load(() -> {
            if (openDir != null) {
                for (Albums.Album a : albums) {
                    if (a.dir.equals(openDir)) {
                        pendingY = y;
                        showPhotos(a, at);
                        return;
                    }
                }
                pendingY = albumScrollY;
                showAlbums(albumFocus);
            } else {
                pendingY = y;
                showAlbums(at);
            }
        });
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        thumbs.shutdownNow();
        cache.evictAll();
        super.onDestroy();
    }

    private void build() {
        FrameLayout root = new FrameLayout(this);
        Ui.noClip(root);
        // each part stays in its own bounds: rows scrolled up never draw over the title and the clock (as Files)
        root.setClipChildren(true);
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

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.BOTTOM);
        title = MediaUi.label(this, getText(R.string.media_image), 56, 700, Ui.INK_ON);
        head.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        sub = MediaUi.label(this, volumeName(), 26, 500, Ui.INK_DIM);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = Ui.px(this, 28);
        sp.bottomMargin = Ui.px(this, 8);
        head.addView(sub, sp);
        counter = MediaUi.label(this, "", 26, 500, Ui.INK_DIM);
        MediaUi.tabular(counter);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = Ui.px(this, 8);
        head.addView(counter, cp);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        hp.setMargins(m, Ui.px(this, 160), m, 0);
        root.addView(head, hp);

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setSmoothScrollingEnabled(true);
        scroll.setClipToPadding(false);
        Ui.noClip(scroll);
        // the rows that are cut fade out over 40 px (as Files)
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.px(this, 40));
        int pad = Ui.px(this, 24);
        scroll.setPadding(m, pad, m, pad);
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(grid);
        scroll.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        gp.topMargin = Ui.px(this, 290) - pad;
        root.addView(scroll, gp);

        empty = MediaUi.label(this, getText(R.string.media_empty_image), 30, 500, Ui.INK_DIM);
        empty.setVisibility(View.GONE);
        root.addView(empty, MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        setContentView(root);
    }

    /** The volume's name: "Local storage" for the internal one, else the system's description (the stick's label). */
    private CharSequence volumeName() {
        try {
            StorageVolume v = getSystemService(StorageManager.class).getStorageVolume(new File(volume));
            if (v != null && !v.isPrimary()) {
                String d = v.getDescription(this);
                if (d != null && !d.isEmpty()) return d;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "media albums volume " + volume + ": " + e);
        }
        return getText(R.string.media_local_storage);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Loading (MediaStore.Images of the volume, worker)
    // -----------------------------------------------------------------------------------------------------------

    /** Reads the albums; then {@code after} runs, or the albums are shown with the focus on the first. */
    private void load(Runnable after) {
        final String root = volume;
        worker.execute(() -> {
            List<String> paths = new ArrayList<>();
            Map<String, Long> found = new HashMap<>();
            String like = root.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%";
            Uri table = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
            try (Cursor c = getContentResolver().query(table,
                    new String[] {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA},
                    MediaStore.MediaColumns.DATA + " LIKE ? ESCAPE '\\'", new String[] {like}, null)) {
                while (c != null && c.moveToNext()) {
                    String p = c.getString(1);
                    if (p == null) continue;
                    String n = p.substring(p.lastIndexOf('/') + 1);
                    if (MediaKinds.hidden(n) || p.contains("/.")) continue;
                    if (MediaKinds.of(n) != MediaKinds.Kind.IMAGE) continue;
                    paths.add(p);
                    found.put(p, c.getLong(0));
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "media albums query: " + e);
            }
            List<Albums.Album> list = Albums.group(paths);
            main.post(() -> {
                if (isDestroyed()) return;
                ids.clear();
                ids.putAll(found);
                albums = list;
                Log.i(TAG, "media albums volume=" + root + " albums=" + list.size() + " photos=" + paths.size());
                if (after != null) after.run();
                else showAlbums(0);
            });
        });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Albums and the photo grid
    // -----------------------------------------------------------------------------------------------------------

    private String albumName(Albums.Album a) {
        if (a.dir.equals(volume)) return getString(R.string.media_local_storage);
        return a.dir.substring(a.dir.lastIndexOf('/') + 1);
    }

    private void showAlbums(int focus) {
        open = null;
        photos = new ArrayList<>();
        title.setText(R.string.media_image);
        sub.setText(volumeName());
        built++;
        Ui.parkFocus(grid);             // the focus waits on the grid while its tiles are rebuilt
        grid.removeAllViews();
        tiles.clear();
        empty.setVisibility(albums.isEmpty() ? View.VISIBLE : View.GONE);
        LinearLayout row = null;
        for (int i = 0; i < albums.size(); i++) {
            if (i % ALBUM_COLS == 0) row = newRow(i > 0);
            Albums.Album a = albums.get(i);
            FrameLayout t = HomeUi.tile(this, ALBUM_W, ALBUM_H);
            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            int in = Ui.px(this, INNER);
            inner.setPadding(in, in, in, 0);
            int cw = (Ui.px(this, ALBUM_W) - 2 * in - Ui.px(this, CELL_GAP)) / 2;
            int ch = Ui.px(this, 122);
            for (int r = 0; r < 2; r++) {
                LinearLayout cr = new LinearLayout(this);
                cr.setOrientation(LinearLayout.HORIZONTAL);
                for (int k = 0; k < 2; k++) {
                    int n = r * 2 + k;
                    ImageView iv = thumbView();
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cw, ch);
                    if (k > 0) lp.leftMargin = Ui.px(this, CELL_GAP);
                    cr.addView(iv, lp);
                    if (n < a.firstFour.size()) loadThumb(iv, a.firstFour.get(n), cw, ch);
                }
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rp.topMargin = Ui.px(this, CELL_GAP);
                inner.addView(cr, rp);
            }
            LinearLayout label = new LinearLayout(this);
            label.setOrientation(LinearLayout.HORIZONTAL);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.addView(MediaUi.label(this, albumName(a), 28, 600, Ui.INK_ON),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView count = MediaUi.label(this, String.valueOf(a.count), 24, 400, Ui.INK_DIM);
            MediaUi.tabular(count);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            np.leftMargin = Ui.px(this, 12);
            label.addView(count, np);
            inner.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            t.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            addTile(row, t, i, ALBUM_COLS);
        }
        focusTile(focus);
    }

    private void showPhotos(Albums.Album a, int focus) {
        open = a;
        title.setText(albumName(a));
        sub.setText(volumeName());
        built++;
        final int b = built;
        Ui.parkFocus(grid);             // the photos come from the worker: the focus waits on the grid meanwhile
        grid.removeAllViews();
        tiles.clear();
        empty.setVisibility(View.GONE);
        worker.execute(() -> {
            List<String> list = new ArrayList<>();
            for (String p : ids.keySet()) {
                int s = p.lastIndexOf('/');
                if (s > 0 && p.substring(0, s).equals(a.dir)) list.add(p);
            }
            List<String> ordered = PlayScope.order(list, MediaKinds.Kind.IMAGE);
            main.post(() -> {
                if (isDestroyed() || b != built) return;
                photos = ordered;
                Log.i(TAG, "media albums open " + a.dir + " photos=" + ordered.size());
                fillPhotos(focus);
            });
        });
    }

    private void fillPhotos(int focus) {
        LinearLayout row = null;
        int in = Ui.px(this, 12);
        int tw = Ui.px(this, PHOTO_W) - 2 * in, th = Ui.px(this, 180);
        for (int i = 0; i < photos.size(); i++) {
            if (i % PHOTO_COLS == 0) row = newRow(i > 0);
            String p = photos.get(i);
            FrameLayout t = HomeUi.tile(this, PHOTO_W, PHOTO_H);
            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding(in, in, in, 0);
            ImageView iv = thumbView();
            inner.addView(iv, new LinearLayout.LayoutParams(tw, th));
            TextView name = MediaUi.label(this, p.substring(p.lastIndexOf('/') + 1), 24, 500, Ui.INK_ON);
            name.setGravity(Gravity.CENTER);
            inner.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            loadThumb(iv, p, tw, th);
            t.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            addTile(row, t, i, PHOTO_COLS);
        }
        focusTile(focus);
    }

    private LinearLayout newRow(boolean gapAbove) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(row);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        if (gapAbove) rp.topMargin = Ui.px(this, GAP);
        grid.addView(row, rp);
        return row;
    }

    private void addTile(LinearLayout row, FrameLayout t, int i, int cols) {
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) t.getLayoutParams();
        if (i % cols > 0) p.setMarginStart(Ui.px(this, open == null ? GAP : 28));
        t.setFocusableInTouchMode(true); // started by an intent the window is in touch mode: the ring shows at once
        final int index = i;
        t.setOnFocusChangeListener((v, focused) -> {
            if (focused) updateCounter(index);
        });
        row.addView(t, p);
        tiles.add(t);
    }

    private void focusTile(int i) {
        int y = pendingY;
        pendingY = -1;
        if (tiles.isEmpty()) {
            Ui.unpark(grid);
            counter.setText("");
            return;
        }
        int f = Math.max(0, Math.min(tiles.size() - 1, i));
        // after the layout, the scroll first put back (Back to the albums, back from the viewer): no jump from the top
        Ui.focusAfterLayout(scroll, y, tiles.get(f), grid);
        updateCounter(f);
    }

    private void updateCounter(int i) {
        counter.setText((i + 1) + "/" + tiles.size());
    }

    private ImageView thumbView() {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(Ui.shape(Ui.FILL, Ui.fx(this, THUMB_RADIUS), 0, 0));
        final float r = Ui.fx(this, THUMB_RADIUS);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    /** MediaStore's thumbnail (cached by MediaProvider), at about the cell size; kept in a small LRU. */
    private void loadThumb(final ImageView iv, final String path, final int w, final int h) {
        Bitmap hit = cache.get(path);
        if (hit != null) {
            iv.setImageBitmap(hit);
            return;
        }
        final Long id = ids.get(path);
        final int b = built;
        final Context c = getApplicationContext();
        thumbs.execute(() -> {
            if (b != built) return;
            Bitmap bm = null;
            try {
                if (id != null) {
                    Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id);
                    bm = c.getContentResolver().loadThumbnail(u, new Size(Math.max(1, w), Math.max(1, h)), null);
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "media albums thumb " + path + ": " + e);
            }
            final Bitmap done = bm;
            if (done == null) return;
            main.post(() -> {
                if (isDestroyed()) return;
                cache.put(path, done);
                if (b == built) iv.setImageBitmap(done);
            });
        });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        View f = getCurrentFocus();
        int i = f == null ? -1 : tiles.indexOf(f);
        int cols = open == null ? ALBUM_COLS : PHOTO_COLS;
        switch (k) {
            case KeyEvent.KEYCODE_BACK:
                if (!first) return true;
                if (open != null) {
                    pendingY = albumScrollY;
                    showAlbums(albumFocus);
                } else {
                    finish();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (!down) return true;
                if (tiles.isEmpty()) return true;
                if (i < 0) {
                    if (grid.isFocused()) return true;     // parked while the grid is rebuilt: its focus comes next
                    focusTile(0);
                    return true;
                }
                int to;
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) to = i - 1;
                else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) to = i + 1;
                else if (k == KeyEvent.KEYCODE_DPAD_UP) to = i - cols;
                else to = i + cols < tiles.size() ? i + cols
                        : (i / cols < (tiles.size() - 1) / cols ? tiles.size() - 1 : -1);
                if (to < 0 || to >= tiles.size()) {
                    MediaUi.shake(tiles.get(i));
                } else {
                    tiles.get(to).requestFocus();
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && i >= 0) ok(i);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private void ok(int i) {
        if (open == null) {
            if (i >= albums.size()) return;
            albumFocus = i;
            albumScrollY = scroll.getScrollY();
            showPhotos(albums.get(i), 0);
            return;
        }
        if (i >= photos.size()) return;
        String p = photos.get(i);
        photoFocus = i;
        Intent in = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(new File(p)), MediaKinds.mime(p.substring(p.lastIndexOf('/') + 1)))
                .setClass(this, PhotoViewerActivity.class)
                .putExtra(PlayScope.EXTRA, PlayScope.folder(open.dir).encode());
        Log.i(TAG, "media albums view " + (i + 1) + "/" + photos.size() + " " + open.dir);
        try {
            startActivity(in);
        } catch (RuntimeException e) {
            Log.w(TAG, "media albums view: " + e);
        }
    }
}
