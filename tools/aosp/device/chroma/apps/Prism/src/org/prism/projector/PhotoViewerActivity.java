package org.prism.projector;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.PhotoFit;
import org.prism.projector.core.PlayScope;
import org.prism.projector.core.Slideshow;

import java.io.File;
import java.io.InputStream;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prism Photos' viewer (mockup 15): one photo full screen, decoded on a worker with {@link ImageDecoder} at the
 * screen size ({@link PhotoFit#decodeSize}); the decoder applies the EXIF orientation. Animated GIF/WebP play as
 * {@link AnimatedImageDrawable}. Left/Right step through the scope (PlayScope.EXTRA, else the file's folder), with
 * VAVA's first/last toast and the shake at the ends. VAVA's Menu hint shows for 2 s on open. The Menu (PhotoMenu)
 * has the slideshow, rotate (view only), zoom with D-pad pan, Photo info and Delete. Back: zoom back to 1x first,
 * then stop the slideshow, then leave.
 */
public class PhotoViewerActivity extends Activity implements PhotoMenu.Host {
    private static final String TAG = PlayerEngine.TAG;
    static final String KEY_INTERVAL = "photo_interval", KEY_EFFECT = "photo_effect", KEY_REPEAT = "photo_repeat";
    private static final long HINT_MS = 2000, TOAST_MS = 2000, EFFECT_MS = 700;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private FrameLayout root;
    private PhotoView cur;
    /** The running transition, cancelled when a new photo comes or the activity goes. */
    private ValueAnimator anim;
    private View hint;
    private View pauseMark;
    private final org.prism.projector.core.MediaDeleteGate deleteGate = new org.prism.projector.core.MediaDeleteGate();
    private LinearLayout deleteCard;
    private TextView deleteYes, deleteNo;
    private PhotoMenu menu;

    private List<Uri> items = new ArrayList<>();
    private int index;
    /** Bumped for every decode: a result of an older one is dropped. */
    private int gen;
    private boolean loading;
    private int screenW, screenH;

    private boolean slideshow, userPaused, stopped;
    private final Runnable slideTick = this::slideNext;

    // -----------------------------------------------------------------------------------------------------------
    // Life cycle
    // -----------------------------------------------------------------------------------------------------------

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences(VideoPlayerActivity.PREFS, MODE_PRIVATE);
        DisplayMetrics m = getResources().getDisplayMetrics();
        screenW = Math.max(m.widthPixels, m.heightPixels);
        screenH = Math.min(m.widthPixels, m.heightPixels);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        Ui.noClip(root);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        menu = new PhotoMenu(this, this);
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        menu.close();
        closeDelete();
        stopSlideshow();
        handle(intent);
    }

    @Override protected void onStart() {
        super.onStart();
        if (cur != null) cur.startAnimation();
    }

    /** Covered (even by a translucent window): the slideshow waits. */
    @Override protected void onPause() {
        stopped = true;
        handler.removeCallbacks(slideTick);
        if (slideshow) Log.i(TAG, "media photo slideshow held (paused)");
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        stopped = false;
        if (cur != null) cur.startAnimation();
        if (slideshow && !userPaused) scheduleSlide();
    }

    @Override protected void onStop() {
        if (cur != null) cur.stopAnimation();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (anim != null) anim.cancel();
        anim = null;
        handler.removeCallbacksAndMessages(null);
        gen++;
        worker.shutdownNow();
        if (cur != null) cur.release();
        cur = null;
        super.onDestroy();
    }

    private void handle(Intent in) {
        Uri uri = in.getData();
        if (uri == null) {
            Log.w(TAG, "media photo: no data");
            finish();
            return;
        }
        showHint();
        final int g = ++gen;
        PlaylistLoader.load(this, uri, in.getStringExtra(PlayScope.EXTRA), in.getStringExtra("diskPath"),
                MediaKinds.Kind.IMAGE, p -> {
                    if (g != gen || isDestroyed()) return;
                    items = new ArrayList<>(p.items);
                    index = Math.max(0, Math.min(p.index, items.size() - 1));
                    Log.i(TAG, "media photo open " + (index + 1) + "/" + items.size() + " scope=" + p.scope);
                    load(Slideshow.Effect.NONE, 0);
                });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Decoding (worker) and showing
    // -----------------------------------------------------------------------------------------------------------

    private static final class Decoded {
        Uri uri;
        Drawable d;
        Bitmap bmp;
        int w, h, origW, origH, rot;
        String error;
        /** pathIfDeletable of a decoded photo, worked out on the worker with the decode (null: refused). */
        String deletable;
    }

    /** {@link Decoded#deletable} of the photo on screen (set in show, on the main thread). */
    private String curDeletable;

    /** Decodes items[index] at the screen size for the view rotation {@code rot}, then shows it with {@code effect}. */
    private void load(Slideshow.Effect effect, int rot) {
        if (items.isEmpty()) return;
        final Uri u = items.get(index);
        final int g = ++gen;
        final int sw = screenW, sh = screenH;
        loading = true;
        worker.execute(() -> {
            Decoded r = decode(u, rot, sw, sh);
            if (r.d != null) {
                try {
                    r.deletable = pathIfDeletable(this, u);
                } catch (RuntimeException e) {
                    Log.w(TAG, "media photo deletable " + name(u) + ": " + e);
                }
            }
            handler.post(() -> {
                if (g != gen || isDestroyed()) {
                    releaseDecoded(r);
                    return;
                }
                loading = false;
                show(r, effect);
            });
        });
    }

    private Decoded decode(Uri u, int rot, int sw, int sh) {
        Decoded r = new Decoded();
        r.uri = u;
        r.rot = rot;
        try {
            ImageDecoder.Source src = "file".equals(u.getScheme())
                    ? ImageDecoder.createSource(new File(u.getPath()))
                    : ImageDecoder.createSource(getContentResolver(), u);
            Drawable d = ImageDecoder.decodeDrawable(src, (dec, info, s) -> {
                Size size = info.getSize();
                r.origW = size.getWidth();
                r.origH = size.getHeight();
                int[] fit = PhotoFit.decodeSize(r.origW, r.origH, rot, sw, sh);
                boolean turned = rot % 180 != 0;
                int tw = turned ? fit[1] : fit[0], th = turned ? fit[0] : fit[1];
                if (tw > 0 && th > 0) dec.setTargetSize(tw, th);
                r.w = tw > 0 ? tw : r.origW;
                r.h = th > 0 ? th : r.origH;
            });
            r.d = d;
            if (d instanceof BitmapDrawable) r.bmp = ((BitmapDrawable) d).getBitmap();
            Log.i(TAG, "media photo decoded " + name(u) + " header=" + r.origW + "x" + r.origH + " rot=" + rot
                    + " at=" + r.w + "x" + r.h + (d instanceof AnimatedImageDrawable ? " animated" : ""));
        } catch (Throwable e) { // IOException, DecodeException, OutOfMemoryError
            r.error = e.toString();
            Log.w(TAG, "media photo decode " + name(u) + ": " + e);
        }
        return r;
    }

    private static void releaseDecoded(Decoded r) {
        if (r.d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) r.d).stop();
        if (r.bmp != null && !r.bmp.isRecycled()) r.bmp.recycle();
        r.d = null;
        r.bmp = null;
    }

    private void show(Decoded r, Slideshow.Effect effect) {
        if (r.d == null) {
            MediaUi.toast(root, getText(R.string.media_play_error), TOAST_MS);
        }
        if (anim != null) anim.end(); // finishes the running transition: its old view is dropped
        anim = null;
        final PhotoView old = cur;
        PhotoView nv = new PhotoView(this, r, screenW, screenH);
        int at = old != null ? root.indexOfChild(old) + 1 : 0;
        root.addView(nv, at, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        cur = nv;
        curDeletable = r.d != null ? r.deletable : null;
        if (!stopped) nv.startAnimation();
        Slideshow.Effect e = old == null ? Slideshow.Effect.NONE : Slideshow.resolve(effect, null);
        Log.i(TAG, "media photo show " + (index + 1) + "/" + items.size() + " " + name(items.get(index))
                + " effect=" + e);
        if (e == Slideshow.Effect.NONE) {
            drop(old);
        } else {
            transition(nv, old, e);
        }
        if (slideshow && !userPaused) scheduleSlide();
    }

    private void drop(PhotoView v) {
        if (v == null) return;
        root.removeView(v);
        v.release();
    }

    /** Dissolve: fade in. Wipe: revealed left to right. Box: revealed from the centre outwards. */
    private void transition(final PhotoView nv, final PhotoView old, Slideshow.Effect e) {
        final int w = root.getWidth() > 0 ? root.getWidth() : screenW;
        final int h = root.getHeight() > 0 ? root.getHeight() : screenH;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        anim = a;
        a.setDuration(EFFECT_MS);
        final Rect clip = new Rect();
        if (e == Slideshow.Effect.DISSOLVE) {
            nv.setAlpha(0f);
        } else {
            nv.setClipBounds(new Rect(0, 0, 0, 0));
        }
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            if (e == Slideshow.Effect.DISSOLVE) {
                nv.setAlpha(t);
            } else if (e == Slideshow.Effect.WIPE) {
                clip.set(0, 0, Math.round(w * t), h);
                nv.setClipBounds(clip);
            } else {
                int hw = Math.round(w * t / 2f), hh = Math.round(h * t / 2f);
                clip.set(w / 2 - hw, h / 2 - hh, w / 2 + hw, h / 2 + hh);
                nv.setClipBounds(clip);
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator an) {
                if (anim == an) anim = null;
                nv.setAlpha(1f);
                nv.setClipBounds(null);
                drop(old);
            }
        });
        a.start();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (deleteCard != null) return deleteKey(e);
        if (menu.isOpen()) return menu.onKey(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        int zoom = cur != null ? cur.zoom : 1;
        switch (code) {
            case KeyEvent.KEYCODE_MENU:
                if (first) {
                    hideHint();
                    handler.removeCallbacks(slideTick);
                    menu.open();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (!first) return true;
                if (zoom > 1) {
                    setZoom(1);
                } else if (slideshow) {
                    stopSlideshow();
                } else {
                    finish();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!down) return true;
                if (zoom > 1) {
                    pan(code == KeyEvent.KEYCODE_DPAD_RIGHT ? -1 : 1, 0); // Right shows more of the right side
                } else if (first) {
                    step(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && zoom > 1) pan(0, code == KeyEvent.KEYCODE_DPAD_DOWN ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && slideshow) togglePause();
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    /** Left/Right: the previous/next photo; at the ends VAVA's toast and the shake. */
    private void step(int d) {
        if (items.isEmpty()) return;
        int to = index + d;
        if (to < 0 || to >= items.size()) {
            MediaUi.toast(root, getText(d < 0 ? R.string.media_first_image : R.string.media_last_image), TOAST_MS);
            if (cur != null) MediaUi.shake(cur);
            Log.i(TAG, "media photo end " + (d < 0 ? "first" : "last"));
            return;
        }
        index = to;
        handler.removeCallbacks(slideTick);
        load(Slideshow.Effect.NONE, 0);
    }

    /** One D-pad step while zoomed: PhotoFit's step and clamp on the fitted size, then kept inside the screen. */
    private void pan(int dx, int dy) {
        if (cur == null) return;
        int[] p = PhotoFit.pan(cur.zoom, cur.panX, cur.panY, dx, dy, cur.fitW(), cur.fitH());
        cur.panX = clampToScreen(p[0], cur.zoom, cur.fitW(), cur.getWidth() > 0 ? cur.getWidth() : screenW);
        cur.panY = clampToScreen(p[1], cur.zoom, cur.fitH(), cur.getHeight() > 0 ? cur.getHeight() : screenH);
        cur.invalidate();
        Log.i(TAG, "media photo pan " + cur.panX + "," + cur.panY + " zoom=" + cur.zoom);
    }

    /** A letterboxed side never pans past the screen edge: the zoomed photo always covers the screen it can. */
    private static int clampToScreen(int pan, int zoom, int fit, int screen) {
        int over = Math.max(0, (zoom * fit - screen) / 2);
        return Math.max(-over, Math.min(over, pan));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Slideshow
    // -----------------------------------------------------------------------------------------------------------

    private void scheduleSlide() {
        handler.removeCallbacks(slideTick);
        if (!stopped && !menu.isOpen() && deleteCard == null) handler.postDelayed(slideTick, interval() * 1000L);
    }

    private void slideNext() {
        if (!slideshow || userPaused || loading) return;
        int n = Slideshow.next(index, items.size(), repeat());
        if (n < 0) {
            Log.i(TAG, "media photo slideshow end");
            stopSlideshow();
            return;
        }
        index = n;
        load(effect(), 0);
    }

    private void stopSlideshow() {
        if (!slideshow) return;
        slideshow = false;
        userPaused = false;
        handler.removeCallbacks(slideTick);
        hidePauseMark();
        Log.i(TAG, "media photo slideshow stop");
    }

    private void togglePause() {
        userPaused = !userPaused;
        if (userPaused) handler.removeCallbacks(slideTick);
        else scheduleSlide();
        showPauseMark(userPaused);
        Log.i(TAG, "media photo slideshow " + (userPaused ? "paused" : "resumed"));
    }

    /** A glass circle with the pause (or play) glyph in the middle: no text. Pause stays; play goes after 1 s. */
    private void showPauseMark(boolean paused) {
        hidePauseMark();
        FrameLayout f = new FrameLayout(this);
        f.setBackground(Ui.shape(MediaUi.OVER_GLASS, Ui.fx(this, 60), Math.max(1, Math.round(Ui.fx(this, 1.5f))),
                MediaUi.OVER_EDGE));
        f.addView(new MediaUi.Glyph(this, paused ? MediaUi.G_PAUSE : MediaUi.G_PLAY, Ui.INK_ON),
                MediaUi.at(Ui.px(this, 52), Ui.px(this, 52), Gravity.CENTER));
        root.addView(f, MediaUi.at(Ui.px(this, 120), Ui.px(this, 120), Gravity.CENTER));
        pauseMark = f;
        if (!paused) {
            final View v = f;
            handler.postDelayed(() -> {
                if (pauseMark == v) hidePauseMark();
            }, 1000);
        }
    }

    private void hidePauseMark() {
        if (pauseMark != null) root.removeView(pauseMark);
        pauseMark = null;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Hint (VAVA's "Press Menu button to manage", 2 s, top left as mockup 15)
    // -----------------------------------------------------------------------------------------------------------

    private void showHint() {
        hideHint();
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout key = new FrameLayout(this);
        key.setBackground(Ui.shape(Color.TRANSPARENT, Ui.fx(this, 8), Math.max(1, Math.round(Ui.fx(this, 1.5f))),
                0x73FFFFFF));
        key.addView(new MediaUi.Glyph(this, MediaUi.G_MENU, Ui.INK), MediaUi.at(Ui.px(this, 22), Ui.px(this, 22),
                Gravity.CENTER));
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(Ui.px(this, 48), Ui.px(this, 30));
        kp.rightMargin = Ui.px(this, 14);
        l.addView(key, kp);
        TextView h = MediaUi.label(this, getText(R.string.media_menu_hint), 22, 400, Ui.INK);
        h.setShadowLayer(Ui.fx(this, 12), 0, Ui.fx(this, 2), 0x80000000);
        l.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(this, 64),
                Gravity.TOP | Gravity.START);
        lp.setMargins(Ui.px(this, 54), Ui.px(this, 32), 0, 0);
        root.addView(l, lp);
        hint = l;
        final View v = l;
        handler.postDelayed(() -> {
            if (hint == v) hideHint();
        }, HINT_MS);
        Log.i(TAG, "media photo hint");
    }

    private void hideHint() {
        if (hint != null) root.removeView(hint);
        hint = null;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Delete (VAVA's question, Delete / Cancel; Cancel has the focus)
    // -----------------------------------------------------------------------------------------------------------

    @Override public void askDelete() {
        if (items.isEmpty()) return;
        handler.removeCallbacks(slideTick);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(Ui.px(this, 56), Ui.px(this, 48), Ui.px(this, 56), Ui.px(this, 44));
        MediaUi.glass(l, 36);
        Ui.noClip(l);
        TextView t = new TextView(this);
        t.setText(R.string.media_delete_file);
        t.setTextColor(Ui.INK_ON);
        Ui.text(t, 30, 600);
        t.setGravity(Gravity.CENTER);
        t.setMaxWidth(Ui.px(this, 820));
        l.addView(t);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(buttons);
        deleteYes = pill(getText(R.string.media_delete));
        deleteNo = pill(getText(R.string.media_cancel));
        LinearLayout.LayoutParams yp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.px(this, 72));
        buttons.addView(deleteYes, yp);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.px(this, 72));
        np.leftMargin = Ui.px(this, 24);
        buttons.addView(deleteNo, np);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(this, 36);
        l.addView(buttons, bp);
        root.addView(l, MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        deleteCard = l;
        deleteNo.requestFocus();
        Log.i(TAG, "media photo delete asked " + name(items.get(index)));
    }

    private TextView pill(CharSequence s) {
        TextView b = MediaUi.label(this, s, 27, 600, 0);
        b.setTextColor(Ui.buttonInk());
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setBackground(Ui.buttonBg(this, Ui.fx(this, 36)));
        b.setPadding(Ui.px(this, 44), 0, Ui.px(this, 44), 0);
        b.setMinWidth(Ui.px(this, 190));
        return b;
    }

    private boolean deleteKey(KeyEvent e) {
        boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
                if (first) cancelDelete();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (first) deleteYes.requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first) deleteNo.requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first) {
                    boolean yes = deleteYes.isFocused();
                    if (yes) {
                        closeDelete();
                        deleteCurrent();
                    } else {
                        cancelDelete();
                    }
                }
                return true;
            default:
                return true;
        }
    }

    /** Cancel, Back or Menu on the question: the menu again with Delete focused (one panel at a time). */
    private void cancelDelete() {
        closeDelete();
        Log.i(TAG, "media photo delete cancelled");
        hideHint();
        handler.removeCallbacks(slideTick);
        menu.openAtDelete();
    }

    private void closeDelete() {
        if (deleteCard == null) return;
        root.removeView(deleteCard);
        deleteCard = null;
        deleteYes = deleteNo = null;
        if (slideshow && !userPaused) scheduleSlide();
    }

    /**
     * The path Delete may act on: the photo on screen, decoded, an image file on a storage volume under /storage/.
     * The viewer is exported, so anything else (Prism's own data, a non-image) is never deleted. Null if refused.
     */
    private String deletablePath() {
        if (cur == null || cur.uri == null || !cur.decoded()) return null;
        return curDeletable;   // worked out on the worker with the decode: no file or resolver work here
    }

    /** The image's /storage path when it may be deleted or set as screensaver; a resolver query, so off main too. */
    private static String pathIfDeletable(Context c, Uri uri) {
        String path = PlaylistLoader.pathOf(c, uri);
        if (path == null || !path.startsWith("/storage/") || path.contains("/../") || path.endsWith("/..")) return null;
        if (PlaylistLoader.volumeRoot(c, path) == null) return null;
        if (MediaKinds.of(new File(path).getName()) != MediaKinds.Kind.IMAGE) return null;
        return path;
    }

    /**
     * Set as screensaver: the same rule as Delete (the shown image on a storage volume), then VAVA's toasts. The
     * path lookup and the copy run on the worker.
     */
    @Override public void setScreensaver() {
        final Uri uri = cur == null || !cur.decoded() ? null : cur.uri;
        worker.execute(() -> {
            String path = uri == null ? null : pathIfDeletable(this, uri);
            boolean ok;
            if (path == null) {
                Log.w(TAG, "media photo screensaver refused: not a shown image on /storage");
                ok = false;
            } else {
                ok = Screensaver.set(this, new File(path));
            }
            handler.post(() -> {
                if (!isDestroyed()) {
                    MediaUi.toast(root, getText(ok ? R.string.media_screensaver_ok : R.string.media_screensaver_failed),
                            TOAST_MS);
                }
            });
        });
    }

    @Override public boolean canDelete() {
        return deletablePath() != null;
    }

    /**
     * File.delete of the photo on screen on the worker (a slow USB stick must not freeze the viewer), then the scan
     * and the list update on the main thread; on refusal (scoped storage, not ours) the photo stays.
     */
    private void deleteCurrent() {
        final String path = deletablePath();
        if (path == null) {
            Log.w(TAG, "media photo delete refused: not a shown image on /storage ("
                    + (cur != null ? cur.uri : null) + ")");
            MediaUi.toast(root, getText(R.string.media_delete_failed), TOAST_MS);
            return;
        }
        if (!deleteGate.begin(path)) {
            Log.i(TAG, "media photo delete ignored: one is already running");
            return;
        }
        final Uri u = cur.uri;
        worker.execute(() -> {
            File f = new File(path);
            boolean ok = false;
            String why = null;
            try {
                ok = f.delete();
            } catch (SecurityException e) {
                why = e.toString();
            }
            if (!ok && why == null) {
                why = "exists=" + f.exists() + " canWrite=" + f.canWrite()
                        + " dirWritable=" + (f.getParentFile() != null && f.getParentFile().canWrite());
            }
            final boolean done = ok;
            final String reason = why;
            handler.post(() -> {
                deleteGate.end();
                if (isDestroyed()) {
                    // The file is gone: still tell MediaStore, or its row stays until the next scan.
                    if (done) MediaScannerConnection.scanFile(getApplicationContext(), new String[] {path}, null, null);
                    return;
                }
                deleted(u, path, done, reason);
            });
        });
    }

    /** Main thread, after the worker's delete: the toast on refusal, else the scan and the next photo. */
    private void deleted(Uri u, String path, boolean ok, String why) {
        if (!ok) {
            Log.w(TAG, "media photo delete refused " + path + ": " + why);
            MediaUi.toast(root, getText(R.string.media_delete_failed), TOAST_MS);
            return;
        }
        Log.i(TAG, "media photo deleted " + path);
        MediaScannerConnection.scanFile(getApplicationContext(), new String[] {path}, null, null);
        int at = items.indexOf(u);
        if (at >= 0) {
            items.remove(at);
            if (at < index) index--;
        }
        if (items.isEmpty()) {
            finish();
            return;
        }
        if (index >= items.size()) index = items.size() - 1;
        load(Slideshow.Effect.NONE, 0);
    }

    // -----------------------------------------------------------------------------------------------------------
    // PhotoMenu.Host
    // -----------------------------------------------------------------------------------------------------------

    @Override public FrameLayout menuRoot() {
        return root;
    }

    @Override public CharSequence photoName() {
        return items.isEmpty() ? "" : name(items.get(index));
    }

    @Override public int interval() {
        int s = prefs.getInt(KEY_INTERVAL, 5);
        for (int v : Slideshow.INTERVALS_S) if (v == s) return s;
        return 5;
    }

    @Override public void setInterval(int seconds) {
        prefs.edit().putInt(KEY_INTERVAL, seconds).apply();
        Log.i(TAG, "media photo menu interval " + seconds);
    }

    @Override public Slideshow.Effect effect() {
        try {
            return Slideshow.Effect.valueOf(prefs.getString(KEY_EFFECT, Slideshow.Effect.DISSOLVE.name()));
        } catch (IllegalArgumentException e) {
            return Slideshow.Effect.DISSOLVE;
        }
    }

    @Override public void setEffect(Slideshow.Effect e) {
        prefs.edit().putString(KEY_EFFECT, e.name()).apply();
        Log.i(TAG, "media photo menu effect " + e);
    }

    @Override public boolean repeat() {
        return prefs.getBoolean(KEY_REPEAT, true);
    }

    @Override public void setRepeat(boolean on) {
        prefs.edit().putBoolean(KEY_REPEAT, on).apply();
        Log.i(TAG, "media photo menu repeat " + on);
    }

    @Override public void startSlideshow() {
        if (items.isEmpty()) return;
        slideshow = true;
        userPaused = false;
        hidePauseMark();
        Log.i(TAG, "media photo slideshow start interval=" + interval() + " effect=" + effect() + " repeat=" + repeat());
        scheduleSlide();
    }

    @Override public void rotateView() {
        if (cur == null || items.isEmpty()) return;
        int rot = PhotoFit.rotate(cur.rot);
        Log.i(TAG, "media photo menu rotate " + rot);
        load(Slideshow.Effect.NONE, rot);
    }

    @Override public int zoom() {
        return cur != null ? cur.zoom : 1;
    }

    @Override public void setZoom(int z) {
        if (cur == null) return;
        cur.zoom = Math.max(1, z);
        cur.panX = cur.panY = 0;
        cur.invalidate();
        Log.i(TAG, "media photo zoom " + cur.zoom + "x fit=" + cur.fitW() + "x" + cur.fitH());
    }

    @Override public void readInfo(PhotoMenu.InfoCallback cb) {
        if (items.isEmpty()) return;
        final Uri u = items.get(index);
        final int ow = cur != null ? cur.origW : 0, oh = cur != null ? cur.origH : 0;
        final Context c = getApplicationContext();
        worker.execute(() -> {
            CharSequence[] v = info(c, u, ow, oh);
            handler.post(() -> {
                if (!isDestroyed()) cb.done(v);
            });
        });
    }

    @Override public void menuClosed() {
        if (slideshow && !userPaused) scheduleSlide();
    }

    /** Name, resolution, size, date, camera; resolution, date and camera from ExifInterface where it has them. */
    private static CharSequence[] info(Context c, Uri u, int ow, int oh) {
        String path = PlaylistLoader.pathOf(c, u);
        File f = path != null ? new File(path) : null;
        String name = f != null ? f.getName() : name(u);
        ExifInterface exif = null;
        try {
            if (f != null) {
                exif = new ExifInterface(f);
            } else {
                try (InputStream in = c.getContentResolver().openInputStream(u)) {
                    if (in != null) exif = new ExifInterface(in);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "media photo exif " + name + ": " + e);
        }
        int w = 0, h = 0;
        String date = null, camera = null;
        if (exif != null) {
            w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0);
            h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0);
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90 || o == ExifInterface.ORIENTATION_ROTATE_270
                    || o == ExifInterface.ORIENTATION_TRANSPOSE || o == ExifInterface.ORIENTATION_TRANSVERSE) {
                int t = w; w = h; h = t;
            }
            String d = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (d == null) d = exif.getAttribute(ExifInterface.TAG_DATETIME);
            if (d != null) {
                Date parsed = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(d.trim(),
                        new ParsePosition(0));
                if (parsed != null) date = formatDate(c, parsed.getTime());
            }
            String make = trim(exif.getAttribute(ExifInterface.TAG_MAKE));
            String model = trim(exif.getAttribute(ExifInterface.TAG_MODEL));
            if (model != null && make != null && !model.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT))) {
                camera = make + " " + model;
            } else {
                camera = model != null ? model : make;
            }
        }
        if (w <= 0 || h <= 0) {
            w = ow;
            h = oh;
        }
        if (date == null && f != null && f.lastModified() > 0) date = formatDate(c, f.lastModified());
        String res = w > 0 && h > 0 ? w + " × " + h : null;
        String size = f != null && f.length() > 0 ? Formatter.formatFileSize(c, f.length()) : null;
        return new CharSequence[] {name, res, size, date, camera};
    }

    private static String formatDate(Context c, long ms) {
        return DateFormat.getMediumDateFormat(c).format(new Date(ms)) + " "
                + DateFormat.getTimeFormat(c).format(new Date(ms));
    }

    private static String trim(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private static String name(Uri u) {
        String s = u.getLastPathSegment();
        return s == null ? "" : s;
    }

    // -----------------------------------------------------------------------------------------------------------
    // The photo: drawn centred at its fitted size, then the view rotation, the zoom and the pan
    // -----------------------------------------------------------------------------------------------------------

    static final class PhotoView extends View {
        private Drawable d;
        private Bitmap bmp;
        final int w, h, rot, origW, origH;
        /** The photo this view shows (Delete acts on it, not on the list index). */
        final Uri uri;
        /** Photos smaller than the screen are scaled up to fit it, at most MAX_FIT (the decode never upscales). */
        private final float fit;
        static final float MAX_FIT = 2f;
        int zoom = 1, panX, panY;

        PhotoView(Context c, Decoded r, int screenW, int screenH) {
            super(c);
            d = r.d;
            bmp = r.bmp;
            w = r.w;
            h = r.h;
            rot = r.rot;
            origW = r.origW;
            origH = r.origH;
            uri = r.uri;
            int rw = rot % 180 != 0 ? r.h : r.w, rh = rot % 180 != 0 ? r.w : r.h;
            fit = rw > 0 && rh > 0 ? Math.min(MAX_FIT, Math.min((float) screenW / rw, (float) screenH / rh)) : 1f;
            if (d != null) {
                d.setBounds(-w / 2, -h / 2, -w / 2 + w, -h / 2 + h);
                d.setCallback(this);
            }
        }

        /** Size of the photo on screen at 1x (after the view rotation and the fit): PhotoFit.pan's fitted size. */
        int fitW() {
            return Math.round((rot % 180 != 0 ? h : w) * fit);
        }

        int fitH() {
            return Math.round((rot % 180 != 0 ? w : h) * fit);
        }

        boolean decoded() {
            return d != null;
        }

        void startAnimation() {
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
        }

        void stopAnimation() {
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).stop();
        }

        void release() {
            stopAnimation();
            if (d != null) d.setCallback(null);
            d = null;
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            bmp = null;
        }

        @Override protected boolean verifyDrawable(Drawable who) {
            return who == d || super.verifyDrawable(who);
        }

        @Override protected void onDraw(Canvas cv) {
            if (d == null || (bmp != null && bmp.isRecycled())) return;
            cv.save();
            cv.translate(getWidth() / 2f + panX, getHeight() / 2f + panY);
            cv.scale(zoom * fit, zoom * fit);
            cv.rotate(rot);
            d.draw(cv);
            cv.restore();
        }
    }
}
