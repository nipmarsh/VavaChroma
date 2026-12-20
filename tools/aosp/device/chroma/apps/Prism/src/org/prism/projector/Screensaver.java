package org.prism.projector;

import android.content.Context;
import android.util.Log;

import org.prism.projector.core.CopyCheck;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PersonalizationScreensaverSession;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * "Set as screensaver" (VAVA's QuickSetting.setScreenSaver): the picture is copied under its own name into
 * /sdcard/ScreenSaver (created when missing; VAVA failed there), then Settings.Global {@code gf_screen_saver} is
 * written with the file name without its last extension, the value VAVA's screensaver picker (GFSettings
 * ScreenSaverFragment, Prism's {@link PersonalizationScreensaverSession}) matches against that folder's files.
 * A file of the same name in the folder is replaced, as VAVA's copy did. Worker thread only (file I/O).
 */
final class Screensaver {
    private Screensaver() {}

    private static final String TAG = PlayerEngine.TAG;

    /** True when the picture is in the folder and the setting is stored. */
    static boolean set(Context c, File picture) {
        try {
            String path = picture.getCanonicalPath();
            if (!CopyCheck.deletable(path) || MediaKinds.of(picture.getName()) != MediaKinds.Kind.IMAGE
                    || !new File(path).isFile()) {
                Log.w(TAG, "media screensaver refused: " + path);
                return false;
            }
            File dir = new File(PersonalizationSettings.SCREEN_SAVER_DIR).getCanonicalFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Log.w(TAG, "media screensaver: cannot create " + dir);
                return false;
            }
            File dst = new File(dir, new File(path).getName());
            List<String> changed = new ArrayList<>();
            if (!dst.getCanonicalPath().equals(path)) {
                FileOps.copyFile(new File(path), dst, new FileOps.Progress() {
                    @Override public boolean stopped() {
                        return false;
                    }

                    @Override public void file(String source, long size) {}

                    @Override public void bytes(long n) {}
                }, FileOps.newToken());
                changed.add(dst.getPath());
            }
            String value = PersonalizationScreensaverSession.baseName(dst.getName());
            boolean ok = PersonalizationSettings.putGlobalString(c.getContentResolver(),
                    PersonalizationScreensaverSession.KEY, value);
            FileOps.scan(c, changed);
            Log.i(TAG, "media screensaver " + path + " -> " + dst + " value=" + value + " ok=" + ok);
            return ok;
        } catch (IOException | FileOps.Failure | RuntimeException e) {
            Log.w(TAG, "media screensaver failed: " + e);
            return false;
        }
    }
}
