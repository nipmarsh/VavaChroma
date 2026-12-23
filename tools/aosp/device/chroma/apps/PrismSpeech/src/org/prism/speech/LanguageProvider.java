package org.prism.speech;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Where Prism puts a downloaded language (this app has no internet permission, so what the microphone hears stays
 * here). Prism writes the archive to {@code content://org.prism.speech.languages/LANG}, checks it, then calls
 * {@code install}. Only apps signed with the platform key get in (signature permission in the manifest).
 */
public final class LanguageProvider extends ContentProvider {
    private static final String TAG = "PrismSpeech";

    @Override
    public boolean onCreate() {
        return true;
    }

    /** Write only, one archive at a time: it replaces what an earlier, broken-off download left. */
    @Override
    public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String l = uri.getLastPathSegment();
        if (!Models.valid(l) || !"w".equals(mode)) throw new FileNotFoundException();
        discard();
        Models.incoming(getContext()).mkdirs();
        return ParcelFileDescriptor.open(archive(), ParcelFileDescriptor.MODE_WRITE_ONLY
                | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
    }

    /** installed: is {@code language} there; install: unpack the archive (takes seconds); discard: drop it. */
    @Override
    public Bundle call(String method, String language, Bundle extras) {
        getContext().enforceCallingPermission("org.prism.speech.permission.LANGUAGES", null);
        if (!Models.valid(language)) return null;
        boolean ok;
        switch (method) {
            case "installed": ok = Models.dir(getContext(), language) != null; break;
            case "install": ok = install(language); break;
            case "discard": synchronized (this) { discard(); } ok = true; break;
            default: return null;
        }
        Bundle b = new Bundle();
        b.putBoolean("ok", ok);
        return b;
    }

    private synchronized boolean install(String language) {
        File in = new File(Models.incoming(getContext()), language);
        try {
            if (!in.mkdirs()) throw new IOException("no folder");
            unpack(in);
            if (!LanguageFiles.complete(in)) throw new IOException("files missing");
            File to = new File(getContext().getFilesDir(), language);
            Models.delete(to);
            if (!in.renameTo(to)) throw new IOException("not moved");
            Log.i(TAG, "language " + language + " installed");
            getContext().sendBroadcast(new Intent(SpeechApp.MODELS_CHANGED).setPackage(getContext().getPackageName()));
            return true;
        } catch (IOException e) {
            Log.e(TAG, "language " + language + " not installed", e);
            return false;
        } finally {
            discard();
        }
    }

    private void unpack(File to) throws IOException {
        // errors to nowhere: a full error pipe that nobody reads would stop bzcat
        Process p = new ProcessBuilder("/system/bin/bzcat", archive().getPath())
                .redirectError(new File("/dev/null")).start();
        try (InputStream in = p.getInputStream()) {
            TarFiles.read(in, name -> LanguageFiles.file(name) == null ? null
                    : new FileOutputStream(new File(to, LanguageFiles.file(name))));
        } finally {
            p.destroy();
        }
    }

    private File archive() {
        return new File(Models.incoming(getContext()), "archive");
    }

    private void discard() {
        Models.delete(Models.incoming(getContext()));
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
