package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.prism.projector.core.AbRepeat;
import org.prism.projector.core.EngineChoice;
import org.prism.projector.core.LoopMode;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.MediaTrack;
import org.prism.projector.core.PlayScope;
import org.prism.projector.core.ResumeBook;
import org.prism.projector.core.SubtitleCue;
import org.prism.projector.core.Subtitles;
import org.prism.projector.core.TextDecode;
import org.prism.projector.core.TimeJump;
import org.prism.projector.core.VideoFit;

/**
 * Prism's video player (VAVA's XMVideoPlayer, mockups 06, 09, 10): a full-screen SurfaceView played by Media3 with
 * the platform MediaPlayer as fallback (EngineHost), the glass control bar (title and Menu hint at the top), the
 * playlist strip (Down), the resume card and the play error card. Process {@code :media}.
 *
 * <p>Keys as VAVA: Left/Right scrub (a short press moves 5 s), Rewind/Fast-forward 10 s (repeating, coalesced),
 * OK and the media keys play/pause, Next/Previous step through the list, Down/Up open/close the strip, Back closes
 * the resume card, the strip, the bar, then leaves.
 *
 * <p>Test hook (through the alias {@code .VideoPlayerHook}, WRITE_SECURE_SETTINGS holders only; extras are read only
 * through it): {@code engine} ("platform" / "media3": the engine every next open starts on), {@code loop} (ONCE, ONE,
 * ALL), {@code speed} (float), {@code subtitle} (path of an external subtitle file), {@code text_track} (int id, -1
 * off), {@code log} (boolean: one "media state" line). Without data it acts on the file playing now.
 */
public final class VideoPlayerActivity extends Activity implements PlayerEngine.Listener {
    private static final String TAG = PlayerEngine.TAG;
    static final String HOOK = "org.prism.projector.VideoPlayerHook";

    static final String PREFS = "media";
    static final String KEY_RESUME = "resume", KEY_RATIO = "video_ratio", KEY_LOOP = "video_loop",
            KEY_HINT_COUNT = "seek_hint_count", KEY_HINT_BOOT = "seek_hint_boot", KEY_SPEED = "video_speed",
            KEY_SUB_SIZE = "sub_size", KEY_SUB_COLOUR = "sub_colour", KEY_SUB_POSITION = "sub_position",
            KEY_SUB_DELAY = "sub_delay_ms", KEY_SUB_ENCODING = "sub_encoding";
    /** Subtitle sizes S / M / L (1080p px), saved as "S", "M", "L". */
    static final int[] SUB_SIZES = {36, 48, 60};
    private static final String[] SUB_SIZE_KEYS = {"S", "M", "L"};
    /** Subtitle colours white, yellow, saved as "white", "yellow". */
    static final int[] SUB_COLOURS = {0xFFFFFFFF, 0xFFFFE14D};
    private static final String[] SUB_COLOUR_KEYS = {"white", "yellow"};
    static final String ENC_AUTO = "auto";
    static final String[] ENCODINGS = {ENC_AUTO, "UTF-8", "GBK", "Big5", "Shift_JIS", "windows-1252", "windows-1256",
            "ISO-8859-1"};
    /** Same-name subtitle files next to the video. */
    static final String[] SUB_EXTS = {".srt", ".ass", ".ssa", ".smi", ".sub"};
    static final long AB_TICK_MS = 250;
    static final String ACTION_HDMI = "intent.action.hdmichannel";

    static final long BAR_MS = 5000, RESUME_CARD_MS = 3500, SEEK_COALESCE_MS = 150, NEAR_MS = 5000, STEP_MS = 10000,
            HINT_MS = 3000, BAR_TICK_MS = 250, SUB_TICK_MS = 100;
    static final int HINT_MAX = 3, THUMBS = 40;
    static final float DEFAULT_FPS = 23.976f;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private FrameLayout root;
    private SurfaceView surface;
    private SubtitleOverlay subs;
    private MediaUi.TopLine top;
    private MediaUi.ControlBar bar;
    private boolean barShown;
    private View resumeCard;
    private MediaUi.Message errorCard;
    private HorizontalScrollView stripScroll;
    private LinearLayout strip;
    private final List<MediaUi.Card> cards = new ArrayList<>();
    private int stripFocus = -1;

    private EngineHost engine;
    private EngineChoice.Engine forcedEngine;
    private List<Uri> items = Collections.emptyList();
    private int index = -1;
    private PlayScope scope = PlayScope.single();
    private Uri current;
    private String key;
    private long duration = -1, resumeAt;
    private boolean prepared, errorShown, started, resumed, loading;
    /** Playing, or about to (opening, seeking): what the bar's button shows. */
    private boolean wantPlay;
    private int videoW, videoH;
    private float pixelRatio = 1f;

    private SharedPreferences prefs;
    private ResumeBook book;
    private LoopMode loop = LoopMode.ONCE;

    private long pendingSeek = -1, scrubTarget = -1;
    private boolean seekTipThisRun = true;

    private List<SubtitleCue> extCues;
    private long subDelayMs;
    private Intent pendingHook;

    // Video menu (Task 7)
    private VideoMenu menu;
    private JumpTimeCard jump;
    private int zoom = 1;
    private float speed = 1f;
    private AbRepeat ab = new AbRepeat();
    /** Same-name subtitle files of the item playing (found on the subtitle worker); the external file in use. */
    private List<File> extFiles = Collections.emptyList();
    private File extFile;
    private int subSizePx = 48, subColour = 0xFFFFFFFF, subPosition;
    private String subEncoding = ENC_AUTO;
    /** One of our own screens (Image mode, Audio mode) is over the film: it goes on playing under it. */
    private boolean overScreen;
    /** The menu row that opened Image or Audio mode: the menu opens on it again when the player is back on top. */
    private int menuReturn;

    private AudioManager audio;
    private AudioFocusRequest focus;
    private boolean receiversOn;

    private final LruCache<String, Bitmap> thumbs = new LruCache<>(THUMBS);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** Subtitle files (finding, reading, parsing): their own thread, so the strip's thumbnails never hold them up. */
    private final ExecutorService subWorker = Executors.newSingleThreadExecutor();

    // -----------------------------------------------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------------------------------------------

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = prefs.getString(KEY_RESUME, null);
        book = ResumeBook.load(saved);
        Log.i(TAG, "media resume book entries=" + book.size() + " chars=" + (saved == null ? -1 : saved.length()));
        loop = loopOf(prefs.getString(KEY_LOOP, null));
        loadMenuPrefs();
        audio = getSystemService(AudioManager.class);
        buildScreen();
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        registerReceivers();
        requestFocus();
    }

    /** Back from Home or another app: the file opens again (once the surface is there) and the resume card shows. */
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        overScreen = false;
        if (menuReturn != 0) {                  // back from Image / Audio mode: the menu again, same row
            int r = menuReturn;
            menuReturn = 0;
            if (!menu.isOpen() && errorCard == null) {
                closeForMenu();
                menu.openAt(r);
            }
        }
        if (engine == null) {
            if (current != null && !loading && surface.getHolder().getSurface().isValid()) open(index);
        } else if (wantPlay) {
            engine.play();
        }
    }

    /**
     * Finishing (Back, Stop, end of the list): free the decoder at once. The next screen (LiveTV) takes the one MStar
     * video decoder before onStop, and a player still holding it gets a decoding error (seen as 0x80001013). Any
     * other pause (a new intent for this player, a dialog) only pauses; onStop frees the decoder if it goes on.
     */
    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        saveResume(isFinishing());
        if (isFinishing()) releaseEngine();
        else if (engine != null && !overScreen) engine.pause(); // Image / Audio mode: the film plays on under them
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        menuReturn = 0;                         // left for Home or another app: no menu on the way back
        saveResume(false);
        releaseEngine();
        abandonFocus();
        unregisterReceivers();
        closeStrip();
        hideResume();
        handler.removeCallbacks(barTick);
        handler.removeCallbacks(subTick);
        handler.removeCallbacks(abTick);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        subWorker.shutdownNow();
        thumbs.evictAll();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Screen
    // -----------------------------------------------------------------------------------------------------------

    private void buildScreen() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        Ui.noClip(root);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        surface.setFocusable(false);
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                if (resumed && engine == null && current != null && !loading) open(index);
            }

            @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int hgt) {
            }

            /** The picture leaves (Back, Home, another app): stop before the decoder loses its surface (OMX.MS). */
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                saveResume(false);
                releaseEngine();
            }
        });

        subs = new SubtitleOverlay(this);
        subs.setStyle(subSizePx, subColour, subPosition);
        root.addView(subs, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        top = MediaUi.topLine(this, "", getText(R.string.media_menu_hint));
        root.addView(top.view, MediaUi.topLineParams(this));

        bar = new MediaUi.ControlBar(this);
        root.addView(bar.view, bar.params(this, MediaUi.BOTTOM));
        setBarVisible(false);
        menu = new VideoMenu(this, root);
    }

    private void setBarVisible(boolean on) {
        barShown = on;
        int v = on ? View.VISIBLE : View.GONE;
        top.view.setVisibility(v);
        bar.view.setVisibility(v);
        if (on) {
            handler.removeCallbacks(barTick);
            handler.post(barTick);
        } else {
            handler.removeCallbacks(barTick);
        }
        liftSubs();
    }

    /** Cues move above the bar while it shows (it covers the bottom 206 px, 536 with the strip), back after. */
    private void liftSubs() {
        int barTop = (stripScroll != null ? MediaUi.BAR_ABOVE_STRIP : MediaUi.BOTTOM) + MediaUi.BAR_H;
        subs.setLift(barShown ? barTop + 24 - SubtitleOverlay.BOTTOM_MARGIN : 0);
    }

    /** Shows the bar and restarts the 5 s hide timer (kept on while paused, as VAVA keeps its pause state shown). */
    private void showBar() {
        if (!barShown) setBarVisible(true);
        handler.removeCallbacks(hideBar);
        if (wantPlay) handler.postDelayed(hideBar, BAR_MS);
        updateBar();
    }

    private final Runnable hideBar = () -> {
        if (stripScroll != null) return; // the strip keeps the bar
        setBarVisible(false);
    };

    private final Runnable barTick = new Runnable() {
        @Override public void run() {
            updateBar();
            if (barShown) handler.postDelayed(this, BAR_TICK_MS);
        }
    };

    private void updateBar() {
        long pos = scrubTarget >= 0 ? scrubTarget : position();
        bar.setTimes(pos, duration);
        bar.setPlaying(wantPlay && !errorShown);
    }

    private long position() {
        if (pendingSeek >= 0) return pendingSeek;
        return engine != null ? engine.position() : 0;
    }

    /** The surface's size for the saved ratio (VideoFit), centred; the subtitle images follow the picture. */
    private void layoutSurface() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        int sw = root.getWidth() > 0 ? root.getWidth() : m.widthPixels;
        int sh = root.getHeight() > 0 ? root.getHeight() : m.heightPixels;
        int[] s = VideoFit.size(ratioOf(prefs.getString(KEY_RATIO, null)), zoom, videoW, videoH, pixelRatio, sw, sh);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width != s[0] || lp.height != s[1]) {
            lp.width = s[0];
            lp.height = s[1];
            lp.gravity = Gravity.CENTER;
            surface.setLayoutParams(lp);
        }
        int l = (sw - s[0]) / 2, t = (sh - s[1]) / 2;
        subs.setVideoRect(l, t, l + s[0], t + s[1]);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Intent, playlist, open
    // -----------------------------------------------------------------------------------------------------------

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null && HOOK.equals(i.getComponent().getClassName());
    }

    private void handle(Intent intent) {
        boolean hook = viaHook(intent);
        if (hook) {
            hookBefore(intent);
        } else if (forcedEngine != null) {
            // a test's engine choice ends with the next ordinary intent
            forcedEngine = null;
            if (engine != null) engine.setFirstEngine(EngineChoice.first());
        }
        Uri uri = intent != null ? intent.getData() : null;
        if (uri == null) {
            if (hook) {
                if (prepared) hookAfter(intent);
                else pendingHook = intent;
                return;
            }
            if (current == null) {
                Log.w(TAG, "media video: no file");
                finish();
            }
            return;
        }
        saveResume(false);
        pendingHook = hook ? intent : null;
        String extra = intent.getStringExtra(PlayScope.EXTRA);
        loading = true;
        Log.i(TAG, "media video intent " + uri + " scope=" + extra);
        PlaylistLoader.load(this, uri, extra, intent.getStringExtra("diskPath"), MediaKinds.Kind.VIDEO, p -> {
            if (isDestroyed()) return;
            loading = false;
            items = p.items;
            scope = p.scope;
            index = p.index;
            if (resumed) open(index);
            else current = items.get(index);
        });
    }

    /** Opens item {@code i}: at its resume position (>= 2 s, with the resume card) or from the start. */
    private void open(int i) {
        if (items.isEmpty()) return;
        index = Math.max(0, Math.min(items.size() - 1, i));
        Uri next = items.get(index);
        // Repeat current (or one-item Repeat all) opens the same film again: keep its external subtitle
        reuseExt = next == current ? extFile : null;
        current = next;
        key = keyOf(current);
        duration = -1;
        prepared = false;
        errorShown = false;
        pendingSeek = -1;
        scrubTarget = -1;
        videoW = videoH = 0;
        handler.removeCallbacks(seekNow);
        hideResume();
        hideError();
        stopExternalSubtitles();
        extFile = null;
        extFiles = Collections.emptyList();
        subs.clear();
        ab = new AbRepeat();
        bar.setAb("");
        handler.removeCallbacks(abTick);
        if (jump != null) {
            jump.close();
            jump = null;
        }
        long saved = book.get(key);
        resumeAt = saved >= ResumeBook.MIN_MS ? saved : 0;
        if (engine == null) {
            engine = EngineHost.host(this, surface.getHolder(), this);
            if (forcedEngine != null) engine.setFirstEngine(forcedEngine);
        }
        top.title.setText(titleOf(current));
        bar.setChip("");
        Log.i(TAG, "media open " + (index + 1) + "/" + items.size() + " " + current + " start=" + resumeAt
                + " loop=" + loop);
        findSubtitleFiles(current);
        MusicService.yieldToVideo();
        engine.open(current, resumeAt);
        engine.play();
        wantPlay = true; // a reused Media3 player keeps its play-when-ready from the previous file
        layoutSurface();
        if (menu == null || !menu.isOpen()) showBar();
        if (stripScroll != null) markPlaying();
    }

    private void releaseEngine() {
        handler.removeCallbacks(seekNow);
        pendingSeek = -1;
        if (engine != null) engine.release();
        engine = null;
        prepared = false;
    }

    /** Resume key: the file path, else the URI. */
    private static String keyOf(Uri u) {
        return "file".equals(u.getScheme()) && u.getPath() != null ? u.getPath() : u.toString();
    }

    private CharSequence titleOf(Uri u) {
        String name = null;
        if ("content".equals(u.getScheme())) {
            try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            } catch (RuntimeException e) {
                Log.w(TAG, "media name of " + u + ": " + e);
            }
        }
        if (name == null) name = u.getLastPathSegment();
        if (name == null) name = u.toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 && "file".equals(u.getScheme()) ? name.substring(0, dot) : name;
    }

    private void saveResume(boolean now) {
        if (engine == null || !prepared || key == null || errorShown) return;
        long pos = engine.position();
        book.put(key, pos, duration);
        SharedPreferences.Editor e = prefs.edit().putString(KEY_RESUME, book.save());
        boolean ok = true;
        if (now) ok = e.commit();
        else e.apply();
        Log.i(TAG, "media resume saved " + key + " pos=" + pos + " dur=" + duration + " kept=" + book.get(key)
                + (ok ? "" : " WRITE FAILED"));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Engine callbacks
    // -----------------------------------------------------------------------------------------------------------

    @Override public void onPrepared(long durationMs) {
        prepared = true;
        duration = durationMs;
        Log.i(TAG, "media prepared dur=" + durationMs + " engine=" + engine.engine());
        updateChip();
        if (Math.abs(speed - 1f) > 0.01f) engine.setSpeed(speed);
        menu.refresh();
        // once per open: a fallback to the other engine prepares again, and must not bring the card back
        if (resumeAt > 0) showResume(resumeAt);
        resumeAt = 0;
        showBar();
        if (pendingHook != null) {
            Intent h = pendingHook;
            pendingHook = null;
            hookAfter(h);
        }
    }

    @Override public void onPlaying(boolean playing) {
        if (barShown) updateBar();
    }

    @Override public void onCompleted() {
        wantPlay = false;
        book.remove(key);
        prefs.edit().putString(KEY_RESUME, book.save()).apply();
        prepared = false;
        int next = LoopMode.afterCompletion(loop, index, items.size(), random);
        Log.i(TAG, "media completed loop=" + loop + " next=" + next);
        if (next < 0) finish();
        else open(next);
    }

    @Override public void onError(int media3Code, String detail) {
        Log.w(TAG, "media play error code=" + media3Code + " " + detail);
        if (errorShown) return;
        errorShown = true;
        wantPlay = false;
        showError();
    }

    @Override public void onVideoSize(int w, int h, float pr) {
        videoW = w;
        videoH = h;
        pixelRatio = pr > 0 ? pr : 1f;
        layoutSurface();
    }

    @Override public void onTracksChanged() {
        updateChip();
    }

    private void updateChip() {
        if (engine == null) return;
        String chip = "";
        for (MediaTrack t : engine.audioTracks()) {
            if (t.selected) {
                chip = MediaTrack.chip(t.mime, t.channels);
                break;
            }
        }
        bar.setChip(chip);
    }

    @Override public void onCues(CharSequence text, Bitmap image, RectF imageBox) {
        if (extCues != null) return;
        subs.setText(text);
        subs.setImage(image, imageBox);
    }

    @Override public void onDecoder(String videoDecoder, String audioDecoder) {
        // the engines log "media decoder video=… audio=…" themselves
    }

    // -----------------------------------------------------------------------------------------------------------
    // Playback actions
    // -----------------------------------------------------------------------------------------------------------

    private void togglePlay() {
        if (engine == null) return;
        if (wantPlay) pause();
        else play();
    }

    private void play() {
        if (engine == null) return;
        engine.play();
        wantPlay = true;
        Log.i(TAG, "media play");
        showBar();
    }

    private void pause() {
        if (engine == null) return;
        engine.pause();
        wantPlay = false;
        Log.i(TAG, "media pause");
        showBar();
    }

    /** Coalesced seek: only the last target is sent, 150 ms after the last key. */
    private void requestSeek(long target) {
        if (duration > 0) target = Math.max(0, Math.min(duration, target));
        pendingSeek = Math.max(0, target);
        handler.removeCallbacks(seekNow);
        handler.postDelayed(seekNow, SEEK_COALESCE_MS);
        updateBar();
    }

    private final Runnable seekNow = () -> {
        if (engine == null || pendingSeek < 0) return;
        long t = pendingSeek;
        pendingSeek = -1;
        Log.i(TAG, "media seek to " + t);
        engine.seek(t);
        updateBar();
    };

    private void step(int dir) {
        if (items.size() <= 1) return;
        saveResume(false);
        open(dir > 0 ? LoopMode.next(index, items.size()) : LoopMode.previous(index, items.size()));
    }

    /** Also the menu's (Task 7): saved as video_loop. */
    void setLoop(LoopMode m) {
        loop = m;
        prefs.edit().putString(KEY_LOOP, m.name()).apply();
        Log.i(TAG, "media loop " + m);
    }

    void setSpeed(float s) {
        if (engine != null) engine.setSpeed(s);
        Log.i(TAG, "media speed " + s);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Subtitles (the menu, Task 7, calls these)
    // -----------------------------------------------------------------------------------------------------------

    /** Reads, decodes and parses an external subtitle file on the worker, then draws it with a 100 ms ticker. */
    /** The external subtitle to pick again when the same film reopens (repeat), until its folder is listed. */
    private File reuseExt;

    void useExternalSubtitle(File f) {
        final String name = f.getName();
        final int dot = name.lastIndexOf('.');
        final String ext = dot >= 0 ? name.substring(dot + 1) : "";
        final Uri forItem = current;
        final String enc = subEncoding;
        // Encoding Auto: the BOM, then strict UTF-8, then the system language's code page (TextDecode).
        // ICU's CharsetDetector is hidden from Prism's build (it does not compile even with platform_apis)
        // and reflection is banned, so there is no guessing; the Encoding row picks any other by hand.
        final String fallback = ENC_AUTO.equals(enc) ? autoFallback() : enc;
        float rate = engine != null ? engine.frameRate() : 0f;
        final float fps = rate > 0 ? rate : DEFAULT_FPS;
        extFile = f;
        subWorker.execute(() -> {
            List<SubtitleCue> cues;
            try {
                byte[] b = Files.readAllBytes(f.toPath());
                cues = Subtitles.parse(TextDecode.decode(b, fallback), ext, fps);
            } catch (java.io.IOException | RuntimeException e) {
                // Subtitles.parse can throw NumberFormatException on absurd numbers
                Log.w(TAG, "media subtitle " + f + ": " + e);
                cues = null;
            }
            final List<SubtitleCue> done = cues;
            handler.post(() -> {
                if (isDestroyed() || forItem != current || extFile != f) return;
                if (done == null) {
                    // unreadable or unparsable: the file is not the shown subtitle any more
                    extFile = null;
                    stopExternalSubtitles();
                    subs.clear();
                    menu.refresh();
                    return;
                }
                Log.i(TAG, "media subtitle external " + name + " cues=" + done.size() + " encoding=" + enc
                        + (ENC_AUTO.equals(enc) ? "/" + fallback : "") + " fps=" + fps);
                if (engine != null) engine.selectText(-1);
                extCues = done;
                subs.clear();
                handler.removeCallbacks(subTick);
                handler.post(subTick);
                menu.refresh();
            });
        });
    }

    /** Encoding Auto's code page after the BOM and UTF-8 checks: from the system language (zh-CN GBK, ...). */
    static String autoFallback() {
        Locale l = Locale.getDefault();
        return TextDecode.localeFallback(l.getLanguage(), l.getCountry(), l.getScript());
    }

    /** A built-in text track (id from textTracks()), or -1 for off. */
    void useBuiltInText(int id) {
        stopExternalSubtitles();
        extFile = null;
        subs.clear();
        if (engine != null) engine.selectText(id);
        Log.i(TAG, "media subtitle built-in " + id);
    }

    private void stopExternalSubtitles() {
        extCues = null;
        handler.removeCallbacks(subTick);
    }

    private final Runnable subTick = new Runnable() {
        @Override public void run() {
            if (extCues == null) return;
            subs.setText(Subtitles.at(extCues, engine != null ? engine.position() : 0, subDelayMs));
            handler.postDelayed(this, SUB_TICK_MS);
        }
    };

    // -----------------------------------------------------------------------------------------------------------
    // Resume card, error card, seek hint
    // -----------------------------------------------------------------------------------------------------------

    private void showResume(long at) {
        hideResume();
        resumeCard = MediaUi.resumeCard(this, getString(R.string.media_resume_until, MediaUi.hms(at)),
                getText(R.string.media_resume_ok));
        root.addView(resumeCard, MediaUi.resumeParams(this));
        handler.postDelayed(hideResumeRun, RESUME_CARD_MS);
        Log.i(TAG, "media resume card at " + MediaUi.hms(at));
    }

    private final Runnable hideResumeRun = this::hideResume;

    private void hideResume() {
        handler.removeCallbacks(hideResumeRun);
        if (resumeCard != null) root.removeView(resumeCard);
        resumeCard = null;
    }

    private void showError() {
        if (menu.isOpen()) menu.close();
        if (jump != null) {
            jump.close();
            jump = null;
        }
        closeForMenu();         // the strip, the resume card, the bottom bar and the top line go: the card alone
        hideError();
        errorCard = MediaUi.messageCard(this, getText(R.string.media_play_error), getText(android.R.string.ok));
        root.addView(errorCard.view, MediaUi.at(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        errorCard.button.setOnClickListener(v -> errorOk());
        errorCard.button.requestFocus();
        Log.i(TAG, "media error card shown " + key);
    }

    private void hideError() {
        if (errorCard != null) root.removeView(errorCard.view);
        errorCard = null;
    }

    /** OK on the error card: the next file when the list has one, else leave. */
    private void errorOk() {
        hideError();
        if (items.size() > 1) open(LoopMode.next(index, items.size()));
        else finish();
    }

    /** VAVA's seek hint: at most 3 times per boot (counter paired with the boot count), once per screen. */
    private void seekHint() {
        if (!seekTipThisRun) return;
        seekTipThisRun = false;
        int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        int count = prefs.getInt(KEY_HINT_BOOT, -2) == boot ? prefs.getInt(KEY_HINT_COUNT, 0) : 0;
        if (count >= HINT_MAX) return;
        prefs.edit().putInt(KEY_HINT_BOOT, boot).putInt(KEY_HINT_COUNT, count + 1).apply();
        hideResume();
        MediaUi.toast(root, getText(R.string.media_seek_hint), HINT_MS);
        Log.i(TAG, "media seek hint " + (count + 1) + "/" + HINT_MAX + " boot=" + boot);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Playlist strip (mockup 09)
    // -----------------------------------------------------------------------------------------------------------

    private void openStrip() {
        if (stripScroll != null || items.isEmpty()) return;
        stripScroll = new HorizontalScrollView(this);
        stripScroll.setHorizontalScrollBarEnabled(false);
        stripScroll.setFocusable(false);
        Ui.noClip(stripScroll);
        strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(strip);
        int pad = Ui.px(this, 24);
        strip.setPadding(Ui.px(this, MediaUi.SIDE), pad, Ui.px(this, MediaUi.SIDE), pad);
        cards.clear();
        for (int i = 0; i < items.size(); i++) {
            MediaUi.Card card = MediaUi.stripCard(this, nameOf(items.get(i)));
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.view.getLayoutParams();
            if (i > 0) lp.leftMargin = Ui.px(this, 28);
            strip.addView(card.view, lp);
            cards.add(card);
        }
        stripScroll.addView(strip);
        FrameLayout.LayoutParams sp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sp.bottomMargin = Ui.px(this, MediaUi.BOTTOM) - pad;
        root.addView(stripScroll, sp);
        bar.view.setLayoutParams(bar.params(this, MediaUi.BAR_ABOVE_STRIP));
        liftSubs();
        markPlaying();
        focusCard(index, false);
        Log.i(TAG, "media strip open items=" + items.size() + " at=" + index);
    }

    private void closeStrip() {
        if (stripScroll == null) return;
        root.removeView(stripScroll);
        stripScroll = null;
        strip = null;
        cards.clear();
        stripFocus = -1;
        bar.view.setLayoutParams(bar.params(this, MediaUi.BOTTOM));
        liftSubs();
        Log.i(TAG, "media strip closed");
        showBar();
    }

    private void markPlaying() {
        for (int i = 0; i < cards.size(); i++) cards.get(i).playing.setVisibility(i == index ? View.VISIBLE : View.GONE);
    }

    private void focusCard(int i, boolean smooth) {
        if (cards.isEmpty()) return;
        stripFocus = Math.max(0, Math.min(cards.size() - 1, i));
        final View v = cards.get(stripFocus).view;
        v.requestFocus();
        // centre the focused card (VAVA's CenterScrollManager)
        v.post(() -> {
            if (stripScroll == null) return;
            int x = v.getLeft() + v.getWidth() / 2 - stripScroll.getWidth() / 2;
            if (smooth) stripScroll.smoothScrollTo(Math.max(0, x), 0);
            else stripScroll.scrollTo(Math.max(0, x), 0);
        });
        for (int k = stripFocus - 3; k <= stripFocus + 6; k++) loadThumb(k);
    }

    private void moveCard(int dir) {
        int to = stripFocus + dir;
        if (to < 0 || to >= cards.size()) {
            MediaUi.shake(cards.get(stripFocus).view);
            return;
        }
        focusCard(to, true);
    }

    private String nameOf(Uri u) {
        String n = u.getLastPathSegment();
        return n != null ? n : u.toString();
    }

    /** Thumbnails of file items, made on the worker (ThumbnailUtils), kept in an LruCache of 40. */
    private void loadThumb(int i) {
        if (i < 0 || i >= cards.size()) return;
        final Uri u = items.get(i);
        if (!"file".equals(u.getScheme()) || u.getPath() == null) return;
        final String path = u.getPath();
        final MediaUi.Card card = cards.get(i);
        Bitmap b = thumbs.get(path);
        if (b != null) {
            card.thumb.setImageBitmap(b);
            return;
        }
        if (card.thumb.getTag() != null) return;
        card.thumb.setTag(path);
        worker.execute(() -> {
            Bitmap t = null;
            try {
                t = ThumbnailUtils.createVideoThumbnail(new File(path), new Size(320, 180), null);
            } catch (java.io.IOException | RuntimeException e) {
                Log.w(TAG, "media thumbnail " + path + ": " + e);
            }
            final Bitmap done = t;
            handler.post(() -> {
                if (done == null) return;
                thumbs.put(path, done);
                if (cards.contains(card)) card.thumb.setImageBitmap(done);
            });
        });
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys
    // -----------------------------------------------------------------------------------------------------------

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_POWER:
                return super.dispatchKeyEvent(e);
            default:
                break;
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;

        // the error card holds the keys: OK goes on, Back leaves
        if (errorCard != null) {
            if (first && isOk(code)) errorOk();
            else if (first && code == KeyEvent.KEYCODE_BACK) finish();
            return true;
        }

        // INFO always reaches Video info: it closes the jump card or the menu first (and closes Video info itself)
        if (code == KeyEvent.KEYCODE_INFO) {
            if (first) toggleInfo();
            return true;
        }

        // Jump to time and the Video menu take the keys they use; media keys and the rest go on below
        if (jump != null && jump.onKey(e)) return true;
        if (menu.isOpen() && menu.onKey(e)) return true;

        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            if (stripScroll != null) {
                if (down) moveCard(dir);
                return true;
            }
            scrub(dir, down);
            return true;
        }
        if (!down) {
            // the scrub ends on its key's up; everything else acts on down only
            return isHandled(code) || super.dispatchKeyEvent(e);
        }

        if (isOk(code)) {
            if (!first) return true;
            if (resumeCard != null) {
                // OK during the resume card: play it again from the start
                Log.i(TAG, "media resume declined: from 0");
                hideResume();
                if (engine != null) engine.seek(0);
                showBar();
            } else if (stripScroll != null) {
                int chosen = stripFocus;
                closeStrip();
                if (chosen >= 0 && chosen != index) {
                    saveResume(false);
                    Log.i(TAG, "media strip play " + chosen);
                    open(chosen);
                }
            } else {
                togglePlay();
            }
            return true;
        }

        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (duration > 0) {
                    requestSeek(position() + (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? STEP_MS : -STEP_MS));
                }
                showBar();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (first) togglePlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (first) play();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (first) pause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (first) finish();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (first) step(1);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (first) step(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                showBar();
                if (first) openStrip();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (first) closeStrip();
                showBar();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) openMenu();
                return true;
            case KeyEvent.KEYCODE_CAPTIONS:
                if (first) cycleCaptions();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (!first) return true;
                if (resumeCard != null) hideResume();
                else if (stripScroll != null) closeStrip();
                else if (barShown) {
                    handler.removeCallbacks(hideBar);
                    setBarVisible(false);
                } else finish();
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private static boolean isHandled(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_CAPTIONS:
                return true;
            default:
                return false;
        }
    }

    /**
     * VAVA's Left/Right: each key event (repeats too) moves the scrub target by 1 % of the length (its seek bar: max
     * 1000, step 10); on the key's release, a target within 5 s of the position becomes position ±5 s (clamped).
     */
    private void scrub(int dir, boolean down) {
        if (down) {
            showBar();
            seekHint();
            if (duration <= 0 || engine == null) return;
            if (scrubTarget < 0) scrubTarget = position();
            scrubTarget = Math.max(0, Math.min(duration, scrubTarget + dir * Math.max(1, duration / 100)));
            updateBar();
            return;
        }
        if (scrubTarget < 0) return;
        long pos = position();
        long t = scrubTarget;
        scrubTarget = -1;
        if (Math.abs(t - pos) < NEAR_MS) t = pos + dir * NEAR_MS;
        requestSeek(t);
        showBar();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Audio focus, receivers
    // -----------------------------------------------------------------------------------------------------------

    private void requestFocus() {
        if (audio == null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        Log.i(TAG, "media audio focus lost " + change);
                        pause();
                    }
                }, handler)
                .build();
        audio.requestAudioFocus(focus);
    }

    private void abandonFocus() {
        if (audio != null && focus != null) audio.abandonAudioFocusRequest(focus);
        focus = null;
    }

    private final BroadcastReceiver leave = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Log.i(TAG, "media video leaves on " + i.getAction());
            saveResume(true);
            finish();
        }
    };

    private void registerReceivers() {
        if (receiversOn) return;
        IntentFilter f = new IntentFilter(ACTION_HDMI);
        f.addAction(Intent.ACTION_SHUTDOWN);
        // Only senders holding WRITE_SECURE_SETTINGS (system_server, privileged system apps, the shell) can close the
        // player: ACTION_SHUTDOWN comes from system_server (uid 1000 passes every permission check); VAVA's
        // "intent.action.hdmichannel" came from its Android 9 system side (no sender in any APK or jar the image
        // ships, see the final fix-wave report). An ordinary app can no longer make the player close.
        registerReceiver(leave, f, android.Manifest.permission.WRITE_SECURE_SETTINGS, null, Context.RECEIVER_EXPORTED);
        receiversOn = true;
    }

    private void unregisterReceivers() {
        if (!receiversOn) return;
        try {
            unregisterReceiver(leave);
        } catch (RuntimeException ignored) {
            // not registered
        }
        receiversOn = false;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Video menu (Task 7): VideoMenu draws, these hold and apply the values; each choice logs "media menu ROW VALUE"
    // -----------------------------------------------------------------------------------------------------------

    /** One line of the Subtitle or Sound Track list. */
    static final class Choice {
        static final int OFF = 0, EXTERNAL = 1, BUILT_IN = 2, SOUND = 3;
        final int kind;
        final File file;
        final int id;
        final CharSequence label;
        final CharSequence tag;
        final boolean selected;

        Choice(int kind, File file, int id, CharSequence label, CharSequence tag, boolean selected) {
            this.kind = kind;
            this.file = file;
            this.id = id;
            this.label = label;
            this.tag = tag;
            this.selected = selected;
        }
    }

    /** What Video info shows (mockup 11). */
    static final class Info {
        String name, resolution, video, audio, size, duration;
    }

    void log(String line) {
        Log.i(TAG, line);
    }

    private void loadMenuPrefs() {
        speed = prefs.getFloat(KEY_SPEED, 1f);
        if (speed < 0.5f || speed > 2f) speed = 1f;
        String sz = prefs.getString(KEY_SUB_SIZE, "M");
        for (int i = 0; i < SUB_SIZE_KEYS.length; i++) if (SUB_SIZE_KEYS[i].equals(sz)) subSizePx = SUB_SIZES[i];
        String col = prefs.getString(KEY_SUB_COLOUR, "white");
        for (int i = 0; i < SUB_COLOUR_KEYS.length; i++) if (SUB_COLOUR_KEYS[i].equals(col)) subColour = SUB_COLOURS[i];
        subPosition = Math.max(0, Math.min(10, prefs.getInt(KEY_SUB_POSITION, 0)));
        subDelayMs = Math.max(-10000, Math.min(10000, prefs.getInt(KEY_SUB_DELAY, 0)));
        subEncoding = ENC_AUTO;
        String enc = prefs.getString(KEY_SUB_ENCODING, ENC_AUTO);
        for (String e : ENCODINGS) if (e.equals(enc)) subEncoding = e;
    }

    /** The strip, resume card and bar give way to the menu panel. */
    private void closeForMenu() {
        closeStrip();
        hideResume();
        handler.removeCallbacks(hideBar);
        setBarVisible(false);
    }

    private void openMenu() {
        if (menu.isOpen()) {
            menu.close();
            return;
        }
        closeForMenu();
        menu.open();
    }

    CharSequence menuTitle() {
        return current != null ? titleOf(current) : "";
    }

    void openImageMode() {
        log("media menu image_mode open");
        menu.close();
        overScreen = true;
        menuReturn = VideoMenu.I_IMAGE;
        startActivity(new Intent(this, ImageActivity.class));
    }

    void openAudioMode() {
        log("media menu audio_mode open");
        menu.close();
        overScreen = true;
        menuReturn = VideoMenu.I_AUDIO;
        startActivity(new Intent(this, AudioOptionsActivity.class).putExtra(AudioOptionsActivity.WHICH,
                AudioOptionsActivity.MODE));
    }

    VideoFit.Ratio ratio() {
        return ratioOf(prefs.getString(KEY_RATIO, null));
    }

    void setRatio(VideoFit.Ratio r) {
        prefs.edit().putString(KEY_RATIO, r.name()).apply();
        layoutSurface();
        log("media menu ratio " + r + " surface=" + surface.getLayoutParams().width + "x"
                + surface.getLayoutParams().height);
    }

    int zoom() {
        return zoom;
    }

    void setZoom(int z) {
        zoom = Math.max(1, z);
        layoutSurface();
        log("media menu zoom " + zoom + "x surface=" + surface.getLayoutParams().width + "x"
                + surface.getLayoutParams().height);
    }

    float speed() {
        return speed;
    }

    void chooseSpeed(float s) {
        speed = s;
        prefs.edit().putFloat(KEY_SPEED, s).apply();
        if (engine != null) engine.setSpeed(s);
        log("media menu speed " + s);
    }

    LoopMode loop() {
        return loop;
    }

    void chooseLoop(LoopMode m) {
        setLoop(m);
        log("media menu loop " + m);
    }

    AbRepeat.State abState() {
        return ab.state();
    }

    /** OK on A-B repeat: sets A, then B (looping), then off. */
    AbRepeat.State abPress() {
        long pos = position();
        AbRepeat.State st = ab.press(pos, duration);
        bar.setAb(st == AbRepeat.State.A_SET ? "A" : st == AbRepeat.State.ON ? "A-B" : "");
        handler.removeCallbacks(abTick);
        if (st == AbRepeat.State.ON) handler.postDelayed(abTick, AB_TICK_MS);
        log("media menu ab " + st + " at=" + pos);
        return st;
    }

    /** While A-B repeat is on: back to A once B is reached. */
    private final Runnable abTick = new Runnable() {
        @Override public void run() {
            if (ab.state() != AbRepeat.State.ON || engine == null) return;
            long t = ab.seekTarget(engine.position());
            if (t >= 0) {
                Log.i(TAG, "media ab loop to " + t);
                engine.seek(t);
            }
            handler.postDelayed(this, AB_TICK_MS);
        }
    };

    /** The INFO key: Video info alone, or closes it when it is what shows. */
    private void toggleInfo() {
        if (menu.isInfoOnly()) {
            menu.close();
            return;
        }
        if (jump != null) {
            jump.close();
            jump = null;
            log("media menu jump cancelled");
        }
        if (menu.isOpen()) menu.close();
        closeForMenu();
        menu.openInfo();
    }

    void openJump() {
        if (engine == null) return;
        log("media menu jump open at=" + position());
        jump = new JumpTimeCard(root, position(), duration, ms -> {
            jump = null;
            if (ms < 0) {
                log("media menu jump cancelled");
                closeForMenu();
                menu.openAt(VideoMenu.I_JUMP);  // Back on the card: the menu again on Jump (one panel at a time)
                return;
            }
            log("media menu jump " + MediaUi.hms(ms) + " ms=" + ms);
            requestSeek(ms);
            showBar();
        });
    }

    // Sound tracks

    private static String languageName(String lang) {
        if (lang == null || lang.isEmpty() || "und".equals(lang)) return "";
        String n = Locale.forLanguageTag(lang).getDisplayLanguage();
        return n == null || n.isEmpty() ? lang : n;
    }

    private static String join(String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (b.length() > 0) b.append(" \u00b7 ");
            b.append(p);
        }
        return b.toString();
    }

    List<Choice> soundChoices() {
        List<Choice> out = new ArrayList<>();
        if (engine == null) return out;
        List<MediaTrack> t = engine.audioTracks();
        for (int i = 0; i < t.size(); i++) {
            MediaTrack m = t.get(i);
            out.add(new Choice(Choice.SOUND, null, m.id, join(String.valueOf(i + 1), languageName(m.language),
                    MediaTrack.chip(m.mime, m.channels)), null, m.selected));
        }
        return out;
    }

    CharSequence soundLabel() {
        for (Choice c : soundChoices()) if (c.selected) return c.label;
        return "";
    }

    void chooseSound(Choice c) {
        if (engine != null) engine.selectAudio(c.id);
        log("media menu sound " + c.id + " " + c.label);
    }

    // Subtitles

    /** Off, then the same-name files, then the built-in text tracks; the one in use is marked selected. */
    List<Choice> subtitleChoices() {
        List<Choice> out = new ArrayList<>();
        List<MediaTrack> tracks = engine != null ? engine.textTracks() : Collections.emptyList();
        boolean builtIn = false;
        if (extFile == null) for (MediaTrack t : tracks) builtIn |= t.selected;
        out.add(new Choice(Choice.OFF, null, -1, getText(R.string.media_off), null, extFile == null && !builtIn));
        for (File f : extFiles) {
            out.add(new Choice(Choice.EXTERNAL, f, -1, f.getName(), getText(R.string.media_external),
                    f.equals(extFile)));
        }
        for (int i = 0; i < tracks.size(); i++) {
            MediaTrack t = tracks.get(i);
            out.add(new Choice(Choice.BUILT_IN, null, t.id, join(String.valueOf(i + 1), languageName(t.language)),
                    getText(R.string.media_built_in), extFile == null && t.selected));
        }
        return out;
    }

    CharSequence subtitleLabel() {
        for (Choice c : subtitleChoices()) if (c.selected) return c.label;
        return getText(R.string.media_off);
    }

    void chooseSubtitle(Choice c) {
        switch (c.kind) {
            case Choice.EXTERNAL:
                useExternalSubtitle(c.file);
                break;
            case Choice.BUILT_IN:
                useBuiltInText(c.id);
                break;
            default:
                stopExternalSubtitles();
                extFile = null;
                subs.clear();
                if (engine != null) engine.selectText(-1);
                break;
        }
        log("media menu subtitle " + (c.kind == Choice.EXTERNAL ? "external" : c.kind == Choice.BUILT_IN
                ? "built-in " + c.id : "off") + " " + c.label);
    }

    /** CAPTIONS: Off, then each subtitle in turn, then Off again; a toast names the choice. */
    private void cycleCaptions() {
        List<Choice> opts = subtitleChoices();
        int at = 0;
        for (int i = 0; i < opts.size(); i++) if (opts.get(i).selected) at = i;
        Choice next = opts.get((at + 1) % opts.size());
        log("media menu captions " + next.label);
        chooseSubtitle(next);
        MediaUi.toast(root, next.label, HINT_MS);
        menu.refresh();
    }

    /** Same-name .srt .ass .ssa .smi .sub next to a file:// item or a Files (folder scope) item. */
    private void findSubtitleFiles(final Uri item) {
        final boolean fromFolder = scope.type == PlayScope.Type.FOLDER;
        subWorker.execute(() -> {
            String path = null;
            if ("file".equals(item.getScheme())) path = item.getPath();
            else if (fromFolder) path = PlaylistLoader.pathOf(this, item);
            List<File> found = new ArrayList<>();
            if (path != null) {
                File v = new File(path);
                String name = v.getName();
                int dot = name.lastIndexOf('.');
                String base = (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
                File[] all = v.getParentFile() != null ? v.getParentFile().listFiles() : null;
                if (all != null) {
                    for (File f : all) {
                        String n = f.getName().toLowerCase(Locale.ROOT);
                        if (!f.isFile() || n.startsWith(".")) continue;
                        boolean ext = false;
                        for (String e : SUB_EXTS) ext |= n.endsWith(e);
                        if (!ext) continue;
                        int d = n.lastIndexOf('.');
                        String stem = n.substring(0, d);
                        if (stem.equals(base) || stem.startsWith(base + ".")) found.add(f);
                    }
                }
                Collections.sort(found, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            }
            final String where = path;
            handler.post(() -> {
                if (isDestroyed() || item != current) return;
                extFiles = found;
                Log.i(TAG, "media subtitle files " + found.size() + (where != null ? " next to " + where : ""));
                File again = reuseExt;
                reuseExt = null;
                if (again != null && found.contains(again)) useExternalSubtitle(again);
                menu.refresh();
            });
        });
    }

    int subSize() {
        return subSizePx;
    }

    void setSubSize(int px) {
        subSizePx = px;
        for (int i = 0; i < SUB_SIZES.length; i++) {
            if (SUB_SIZES[i] == px) prefs.edit().putString(KEY_SUB_SIZE, SUB_SIZE_KEYS[i]).apply();
        }
        subs.setStyle(subSizePx, subColour, subPosition);
        log("media menu sub_size " + px);
    }

    int subColour() {
        return subColour;
    }

    void setSubColour(int argb) {
        subColour = argb;
        for (int i = 0; i < SUB_COLOURS.length; i++) {
            if (SUB_COLOURS[i] == argb) {
                prefs.edit().putString(KEY_SUB_COLOUR, SUB_COLOUR_KEYS[i]).apply();
                log("media menu sub_colour " + SUB_COLOUR_KEYS[i]);
            }
        }
        subs.setStyle(subSizePx, subColour, subPosition);
    }

    int subPosition() {
        return subPosition;
    }

    void setSubPosition(int p) {
        subPosition = p;
        prefs.edit().putInt(KEY_SUB_POSITION, p).apply();
        subs.setStyle(subSizePx, subColour, subPosition);
        log("media menu sub_position " + p);
    }

    int subDelay() {
        return (int) subDelayMs;
    }

    void setSubDelay(int ms) {
        subDelayMs = ms;
        prefs.edit().putInt(KEY_SUB_DELAY, ms).apply();
        log("media menu sub_delay " + ms);
    }

    String subEncoding() {
        return subEncoding;
    }

    /** A new encoding reads the external file in use again. */
    void setSubEncoding(String e) {
        subEncoding = e;
        prefs.edit().putString(KEY_SUB_ENCODING, e).apply();
        log("media menu sub_encoding " + e);
        if (extFile != null) useExternalSubtitle(extFile);
    }

    Info info() {
        Info i = new Info();
        if (current == null) return i;
        String name = null;
        long size = -1;
        if ("file".equals(current.getScheme()) && current.getPath() != null) {
            File f = new File(current.getPath());
            name = f.getName();
            size = f.length();
        } else if ("content".equals(current.getScheme())) {
            try (Cursor c = getContentResolver().query(current,
                    new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    name = c.getString(0);
                    if (!c.isNull(1)) size = c.getLong(1);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "media info of " + current + ": " + e);
            }
        }
        i.name = name != null ? name : nameOf(current);
        i.resolution = videoW > 0 && videoH > 0 ? videoW + " \u00d7 " + videoH : "";
        i.video = engine != null ? engine.videoFormat() : "";
        String audio = "";
        if (engine != null) {
            for (MediaTrack t : engine.audioTracks()) {
                if (t.selected) audio = join(MediaTrack.chip(t.mime, t.channels), languageName(t.language));
            }
        }
        i.audio = audio;
        i.size = size > 0 ? Formatter.formatFileSize(this, size) : "";
        i.duration = duration > 0 ? MediaUi.hms(duration) : "";
        return i;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Prefs values and the test hook
    // -----------------------------------------------------------------------------------------------------------

    static LoopMode loopOf(String s) {
        if (s != null) {
            try {
                LoopMode m = LoopMode.valueOf(s);
                if (m != LoopMode.SHUFFLE) return m;
            } catch (IllegalArgumentException ignored) {
                // default below
            }
        }
        return LoopMode.ONCE; // VAVA's default repeatMode 0, "Repeat once"
    }

    static VideoFit.Ratio ratioOf(String s) {
        if (s != null) {
            try {
                return VideoFit.Ratio.valueOf(s);
            } catch (IllegalArgumentException ignored) {
                // default below
            }
        }
        return VideoFit.Ratio.ADAPTIVE;
    }

    /** Hook extras that must be set before the file opens. */
    private void hookBefore(Intent i) {
        String e = i.getStringExtra("engine");
        if (e != null) {
            forcedEngine = "platform".equals(e) ? EngineChoice.Engine.PLATFORM : EngineChoice.Engine.MEDIA3;
            if (engine != null) engine.setFirstEngine(forcedEngine);
            Log.i(TAG, "media hook engine " + forcedEngine);
        }
        String l = i.getStringExtra("loop");
        if (l != null) setLoop(loopOf(l));
    }

    /** Hook extras that act on the open file. */
    private void hookAfter(Intent i) {
        if (i.hasExtra("speed")) setSpeed(i.getFloatExtra("speed", 1f));
        String sub = i.getStringExtra("subtitle");
        if (sub != null) useExternalSubtitle(new File(sub));
        if (i.hasExtra("text_track")) useBuiltInText(i.getIntExtra("text_track", -1));
        if (i.getBooleanExtra("log", false)) logState();
    }

    private void logState() {
        StringBuilder b = new StringBuilder("media state ");
        b.append(index + 1).append('/').append(items.size()).append(' ').append(current)
                .append(" pos=").append(engine != null ? engine.position() : -1).append(" dur=").append(duration)
                .append(" playing=").append(engine != null && engine.playing())
                .append(" engine=").append(engine != null ? engine.engine() : null).append(" loop=").append(loop)
                .append(" bar=").append(barShown).append(" strip=").append(stripScroll != null)
                .append(" resumeCard=").append(resumeCard != null).append(" errorCard=").append(errorCard != null)
                .append(" chip=").append(bar.chip.getText()).append(" format=")
                .append(engine != null ? engine.videoFormat() : "");
        if (engine != null) {
            for (MediaTrack t : engine.audioTracks()) b.append(" audio[").append(t.id).append(' ').append(t.language)
                    .append(' ').append(t.mime).append(t.selected ? " sel" : "").append(']');
            for (MediaTrack t : engine.textTracks()) b.append(" text[").append(t.id).append(' ').append(t.language)
                    .append(' ').append(t.mime).append(t.selected ? " sel" : "").append(']');
        }
        Log.i(TAG, b.toString());
    }
}
