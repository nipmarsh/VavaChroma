package org.prism.projector;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PlayScope;

/**
 * The list a player steps through, built on a worker thread from the play scope (PlayScope.EXTRA, or from the URI
 * as VAVA's players did: the file's folder for file:// and content://media (or the diskPath extra folder), else the one
 * item). Items are sorted by name (PlayScope.order). Videos under 10240 bytes are left out, as VAVA's
 * {@code _size >= 10240}.
 */
final class PlaylistLoader {
    static final long MIN_VIDEO_BYTES = 10240;
    private static final String TAG = PlayerEngine.TAG;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    /** The loaded list: items to play, the index of the opened one, and the scope it came from. */
    static final class Playlist {
        final List<Uri> items;
        final int index;
        final PlayScope scope;

        Playlist(List<Uri> items, int index, PlayScope scope) {
            this.items = items;
            this.index = index;
            this.scope = scope;
        }
    }

    interface Callback {
        void loaded(Playlist p);
    }

    private PlaylistLoader() {}

    /** Builds the list on the worker, then calls {@code cb} on the main thread. */
    static void load(Context context, Uri uri, String scopeExtra, String diskPath, MediaKinds.Kind kind, Callback cb) {
        final Context c = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        WORKER.execute(() -> {
            Playlist p;
            try {
                p = build(c, uri, scopeExtra, diskPath, kind);
            } catch (RuntimeException e) {
                Log.w(TAG, "media playlist: " + e);
                p = new Playlist(Collections.singletonList(uri), 0, PlayScope.single());
            }
            final Playlist done = p;
            main.post(() -> cb.loaded(done));
        });
    }

    private static Playlist build(Context c, Uri uri, String scopeExtra, String diskPath, MediaKinds.Kind kind) {
        String path = pathOf(c, uri);
        PlayScope scope;
        if (scopeExtra != null) {
            scope = canonical(PlayScope.decode(scopeExtra));
        } else if (path == null) {
            scope = PlayScope.single();
        } else if ("file".equals(uri.getScheme())) {
            scope = PlayScope.folder(new File(path).getParent());
        } else {
            // content://media (VAVA's explorer): the file's folder, as VAVA's player; a diskPath folder wins
            String dir = diskPath != null && new File(diskPath).isDirectory() ? diskPath : new File(path).getParent();
            scope = canonical(PlayScope.folder(dir));
        }
        if (scope.type != PlayScope.Type.SINGLE && !onStorage(scope.path)) {
            // players are exported: a folder or category outside the storage volumes (app data...) is never listed
            Log.w(TAG, "media playlist scope " + scope + " is not under /storage: the file alone");
            scope = PlayScope.single();
        }
        if (path == null || scope.type == PlayScope.Type.SINGLE) {
            return new Playlist(Collections.singletonList(uri), 0, scope);
        }
        List<String> paths = scope.type == PlayScope.Type.FOLDER ? folder(scope.path, kind)
                : category(c, scope.path, scope.kind != null ? scope.kind : kind);
        if (!paths.contains(path)) paths.add(path);
        List<String> ordered = PlayScope.order(paths, kind);
        int index = PlayScope.indexOf(ordered, path);
        if (index < 0) {
            // not a file of this kind by its name (e.g. no extension): play it alone
            return new Playlist(Collections.singletonList(uri), 0, PlayScope.single());
        }
        List<Uri> items = new ArrayList<>(ordered.size());
        for (String p : ordered) items.add(Uri.fromFile(new File(p)));
        Log.i(TAG, "media playlist scope=" + scope + " items=" + items.size() + " index=" + index);
        return new Playlist(items, index, scope);
    }

    /** True for a canonical path on a storage volume (/sdcard is canonicalised to /storage/emulated/0 first). */
    static boolean onStorage(String path) {
        if (path == null) return false;
        try {
            path = new File(path).getCanonicalPath();
        } catch (IOException e) {
            return false;
        }
        return path.startsWith("/storage/");
    }

    /** The scope with a canonical path, so a /sdcard/... scope matches the /storage/emulated/0/... rows. */
    private static PlayScope canonical(PlayScope s) {
        if (s.path == null || s.type == PlayScope.Type.SINGLE) return s;
        String p;
        try {
            p = new File(s.path).getCanonicalPath();
        } catch (IOException e) {
            return s;
        }
        if (p.equals(s.path)) return s;
        return s.type == PlayScope.Type.FOLDER ? PlayScope.folder(p) : PlayScope.category(p, s.kind);
    }

    /** The file path behind a file:// or content://media URI (canonical, so /sdcard and /storage/emulated/0 match). */
    static String pathOf(Context c, Uri uri) {
        if (uri == null) return null;
        String path = null;
        if ("file".equals(uri.getScheme())) {
            path = uri.getPath();
        } else if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) && MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            try (Cursor cur = c.getContentResolver().query(uri, new String[] {MediaStore.MediaColumns.DATA}, null, null, null)) {
                if (cur != null && cur.moveToFirst()) path = cur.getString(0);
            } catch (RuntimeException e) {
                Log.w(TAG, "media path of " + uri + ": " + e);
            }
        }
        if (path == null || path.isEmpty()) return null;
        try {
            return new File(path).getCanonicalPath();
        } catch (IOException e) {
            return path;
        }
    }

    /** The root of the storage volume holding {@code path} (/storage/emulated/0, /storage/XXXX-XXXX). */
    static String volumeRoot(Context c, String path) {
        try {
            StorageVolume v = c.getSystemService(StorageManager.class).getStorageVolume(new File(path));
            if (v != null && v.getDirectory() != null) return v.getDirectory().getAbsolutePath();
        } catch (RuntimeException e) {
            Log.w(TAG, "media volume of " + path + ": " + e);
        }
        return null;
    }

    private static List<String> folder(String dir, MediaKinds.Kind kind) {
        List<String> out = new ArrayList<>();
        File[] files = dir == null ? null : new File(dir).listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile() || MediaKinds.hidden(f.getName()) || MediaKinds.of(f.getName()) != kind) continue;
            if (kind == MediaKinds.Kind.VIDEO && f.length() < MIN_VIDEO_BYTES) continue;
            out.add(f.getAbsolutePath());
        }
        return out;
    }

    private static List<String> category(Context c, String root, MediaKinds.Kind kind) {
        List<String> out = new ArrayList<>();
        Uri table;
        // ESCAPE belongs to the LIKE term: after "AND _size >= ..." it is a syntax error (Task 19)
        String where = MediaStore.MediaColumns.DATA + " LIKE ? ESCAPE '\\'";
        switch (kind) {
            case AUDIO:
                // music only, as Files' Audio list (no ringtones, notifications or alarms)
                table = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
                where += " AND " + MediaStore.Audio.AudioColumns.IS_MUSIC + " = 1";
                break;
            case IMAGE: table = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL); break;
            default:
                table = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
                where += " AND " + MediaStore.MediaColumns.SIZE + " >= " + MIN_VIDEO_BYTES;
        }
        String like = root.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%";
        try (Cursor cur = c.getContentResolver().query(table, new String[] {MediaStore.MediaColumns.DATA},
                where, new String[] {like}, null)) {
            while (cur != null && cur.moveToNext()) {
                String p = cur.getString(0);
                // hidden files and files in hidden folders are left out, as in Files' lists
                if (p != null && !MediaKinds.hidden(new File(p).getName()) && !p.contains("/.")) out.add(p);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "media category " + kind + " in " + root + ": " + e);
        }
        return out;
    }
}
