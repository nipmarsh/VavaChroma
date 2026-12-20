package org.prism.projector;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.prism.projector.core.LoopMode;
import org.prism.projector.core.Lyrics;
import org.prism.projector.core.PlayScope;

/**
 * Prism Music's now-playing screen (mockups 12 and 13, process {@code :media}). It hands the opened URI and its scope
 * to {@link MusicService} and binds to it while started; the service plays, this screen shows it: the cover (or a
 * glass tile in the audio colour), title, artist and album, the lyrics of a same-name .lrc with the sweep, the
 * spectrum bars, the times and seek bar, and the buttons Previous, Play/Pause (focused first), Next and Loop mode.
 *
 * <p>Keys: OK on a button acts (Loop mode cycles with VAVA's toast); holding OK on Previous or Next fast-seeks (a
 * step every 260 ms, growing 1 s, 5 s, 10 s); Rewind/FF ±10 s; the media keys; Down opens the playlist carousel (OK
 * jumps, the ends shake, Up or Back closes it); Menu opens the menu (Audio mode, Audio details, Loop mode, Lyrics,
 * Turn Off Screen). Back leaves the screen and the music plays on (decision 2).
 */
public class MusicPlayerActivity extends Activity implements MusicService.Listener {
    private static final String TAG = PlayerEngine.TAG;
    /** Prefs "media": lyrics shown (true) or Off. */
    static final String KEY_LYRICS = "music_lyrics";
    private static final long HOLD_MS = 260;
    private static final long STEP_MS = 10000;
    private static final long TICK_MS = 50;
    /** Card pictures kept, in bytes (about 8 MB). */
    private static final int THUMB_BYTES = 8 * 1024 * 1024;
    /** VAVA shows no bars for these (isSupportVisualizer). */
    private static final String[] NO_BARS = {"audio/ac3", "audio/eac3", "audio/mp4a-latm"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(THUMB_BYTES) {
        @Override protected int sizeOf(String key, Bitmap b) {
            return b.getAllocationByteCount();
        }
    };
    private SharedPreferences prefs;

    private MusicService svc;
    private boolean bound;
    private boolean started;
    /** A PLAY start was sent for this screen: an empty list right after binding is still loading. */
    private boolean playRequested;
    /** Back from the background (onRestart): with nothing playing and nothing asked, the screen closes itself. */
    private boolean restarted;
    /** A play request arrived since the last resume (onNewIntent runs before onRestart for a stopped screen). */
    private boolean freshRequest;

    // screen
    private FrameLayout root;
    private ImageView cover;
    private TextView title;
    private TextView artist;
    private LyricsView lyrics;
    private VisualizerBars bars;
    private LinearLayout seekRow;
    private TextView posText;
    private TextView durText;
    private MediaUi.Seek seek;
    private LinearLayout buttons;
    private FrameLayout btnPrev, btnPlay, btnNext, btnLoop;
    private MediaUi.Glyph playGlyph;
    private Glyph loopGlyph;

    // what shows
    private List<Uri> list = new ArrayList<>();
    private int index = -1;
    private Uri current;
    private Lyrics shownLyrics;
    private boolean lyricsOn;
    /** Bars allowed for the current song (null: its format is being read). */
    private Boolean barsAllowed;
    private int songGen;
    /** The audio session the bars could not start on (no RECORD_AUDIO, or refused): not tried again. */
    private int barsFailed;

    // fast seek on Previous / Next
    private int holdDir;
    private int holdSteps;

    // carousel
    private HorizontalScrollView carouselScroll;
    private final List<MediaUi.Card> cards = new ArrayList<>();
    private int carouselFocus = -1;

    private MusicMenu menu;

    // -----------------------------------------------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------------------------------------------

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences(VideoPlayerActivity.PREFS, MODE_PRIVATE);
        lyricsOn = prefs.getBoolean(KEY_LYRICS, true);
        buildScreen();
        // recreated (configuration): the service already plays what was opened
        if (state == null) handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    /** The music may have stopped while this screen was away (its listener is off then): checked when it binds. */
    @Override protected void onRestart() {
        super.onRestart();
        if (freshRequest) return;   // a new play request just came in: keep its state
        restarted = true;
        playRequested = false;
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        bound = bindService(new Intent(this, MusicService.class), conn, BIND_AUTO_CREATE);
        handler.post(tick);
    }

    /** Back on screen (Home, Audio mode, another app): Play/Pause takes the focus again if nothing has it. */
    @Override protected void onResume() {
        super.onResume();
        freshRequest = false;
        if (menuReturn) {                       // back from Audio mode: the menu again on its row (the first)
            menuReturn = false;
            if (menu != null && !menu.isOpen()) menu.open();
        }
        refocus();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refocus();
    }

    private void refocus() {
        if (menu == null || menu.isOpen() || carouselScroll != null) return;
        View f = getCurrentFocus();
        if (f == null || !f.isFocused()) {
            btnPlay.requestFocus();
            Log.i(TAG, "media music screen focus play");
        }
    }

    /** The service's idle stop runs only with no client bound, and its listeners must not outlive this screen. */
    @Override protected void onStop() {
        super.onStop();
        started = false;
        menuReturn = false;
        handler.removeCallbacks(tick);
        endHold();
        bars.stop();
        barsFailed = 0;
        closeCarousel();
        if (svc != null) svc.removeListener(this);
        svc = null;
        if (bound) unbindService(conn);
        bound = false;
    }

    /** Only unbinds (the music plays on). */
    @Override protected void onDestroy() {
        super.onDestroy();
        if (bound) {
            if (svc != null) svc.removeListener(this);
            unbindService(conn);
            bound = false;
            svc = null;
        }
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        thumbs.evictAll();
    }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            if (!started) return;
            svc = ((MusicService.LocalBinder) b).service();
            svc.addListener(MusicPlayerActivity.this);
            MusicService.State s = svc.state();
            Log.i(TAG, "media music screen bound items=" + s.list.size());
            if (s.list.isEmpty() && !playRequested && restarted) {
                // the music stopped while this screen was in the background: no empty player stays around
                Log.i(TAG, "media music screen: nothing playing on return, leaving");
                finish();
                return;
            }
            if (s.list.isEmpty() && !playRequested) {
                MediaUi.toast(root, getText(R.string.media_empty_playlist), 2500);
            }
            onChanged(s);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            svc = null;
        }
    };

    /** A URI to play: the service builds the list (scope extra, else the file's folder) and plays it. */
    private void handle(Intent in) {
        if (in == null || in.getData() == null) return;
        restarted = false;   // a fresh play request: an empty list after it is not a restart
        freshRequest = true;
        Uri uri = in.getData();
        Intent play = new Intent(this, MusicService.class).setAction(MusicService.ACTION_PLAY).setData(uri);
        String scope = in.getStringExtra(PlayScope.EXTRA);
        if (scope != null) play.putExtra(PlayScope.EXTRA, scope);
        String disk = in.getStringExtra("diskPath");
        if (disk != null) play.putExtra("diskPath", disk);
        try {
            startForegroundService(play);
            playRequested = true;
            Log.i(TAG, "media music screen open scheme=" + uri.getScheme() + " type=" + in.getType());
        } catch (RuntimeException e) {
            Log.w(TAG, "media music screen start: " + e);
        }
        if (menu != null) menu.close();
        closeCarousel();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Screen (mockup 12; 1080p px)
    // -----------------------------------------------------------------------------------------------------------

    private void buildScreen() {
        Context c = this;
        root = new FrameLayout(c);
        Ui.noClip(root);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(new HomeUi.Glow(c), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int m = Ui.px(c, 96);

        // top bar: the wordmark and the clock
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new HomeUi.Wordmark(c));
        top.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        TextClock clock = new TextClock(c);
        clock.setTextColor(0xFFE5E5EA);
        Ui.text(clock, 32, 500);
        top.addView(clock, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams tp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 64), Gravity.TOP);
        tp.setMargins(m, Ui.px(c, 56), m, 0);
        root.addView(top, tp);

        // cover: the embedded picture, else a glass tile in the audio colour with a note
        FrameLayout art = new FrameLayout(c);
        final float ar = Ui.fx(c, 36);
        GradientDrawable tint = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0x66A66CFF, 0x1FA66CFF});
        tint.setCornerRadius(ar);
        art.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[] {
                Ui.shape(Ui.FILL, ar, 0, 0), tint,
                Ui.shape(Color.TRANSPARENT, ar, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE)}));
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ar);
            }
        });
        art.setClipToOutline(true);
        art.addView(new Glyph(c, Glyph.NOTE, 0xA6FFFFFF), MediaUi.at(Ui.px(c, 220), Ui.px(c, 220), Gravity.CENTER));
        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setVisibility(View.GONE);
        art.addView(cover, MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));
        FrameLayout.LayoutParams ap = MediaUi.at(Ui.px(c, 560), Ui.px(c, 560), Gravity.TOP | Gravity.START);
        ap.setMargins(m, Ui.px(c, 190), 0, 0);
        root.addView(art, ap);

        // text column: title, artist and album, lyrics, bars
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        title = MediaUi.label(c, "", 64, 700, Ui.INK_ON);
        title.setLetterSpacing(-0.5f / 64f);
        col.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        artist = MediaUi.label(c, "", 32, 400, Ui.INK_DIM);
        LinearLayout.LayoutParams arp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        arp.topMargin = Ui.px(c, 14);
        col.addView(artist, arp);
        lyrics = new LyricsView(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(c, 70);
        col.addView(lyrics, lp);
        lyrics.setVisibility(View.GONE);
        bars = new VisualizerBars(c);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(c, 70);
        col.addView(bars, bp);
        bars.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams cp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        cp.setMargins(Ui.px(c, 740), Ui.px(c, 220), m, 0);
        root.addView(col, cp);

        // times and seek bar
        seekRow = new LinearLayout(c);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        posText = MediaUi.label(c, time(0), 28, 400, Ui.INK_ON);
        MediaUi.tabular(posText);
        seekRow.addView(posText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        seek = new MediaUi.Seek(c);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, Ui.px(c, 40), 1f);
        sp.leftMargin = Ui.px(c, 12);
        sp.rightMargin = Ui.px(c, 12);
        seekRow.addView(seek, sp);
        durText = MediaUi.label(c, time(0), 28, 400, Ui.INK_DIM);
        MediaUi.tabular(durText);
        seekRow.addView(durText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams rp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 48), Gravity.BOTTOM);
        rp.setMargins(m, 0, m, Ui.px(c, 196));
        root.addView(seekRow, rp);

        // buttons: Previous, Play/Pause, Next, Loop mode (104 round, 36 apart)
        buttons = new LinearLayout(c);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        Ui.noClip(buttons);
        btnPrev = roundButton(new Glyph(c, Glyph.PREV, Ui.INK_ON), 40);
        playGlyph = new MediaUi.Glyph(c, MediaUi.G_PAUSE, Ui.INK_ON);
        btnPlay = roundButton(playGlyph, 44);
        btnNext = roundButton(new Glyph(c, Glyph.NEXT, Ui.INK_ON), 40);
        loopGlyph = new Glyph(c, Glyph.LOOP_ALL, Ui.INK_ON);
        btnLoop = roundButton(loopGlyph, 40);
        FrameLayout[] all = {btnPrev, btnPlay, btnNext, btnLoop};
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.px(c, 104), Ui.px(c, 104));
            if (i > 0) p.leftMargin = Ui.px(c, 36);
            buttons.addView(all[i], p);
        }
        FrameLayout.LayoutParams blp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 104), Gravity.BOTTOM);
        blp.bottomMargin = Ui.px(c, 64);
        root.addView(buttons, blp);
        btnPlay.post(btnPlay::requestFocus);

        menu = new MusicMenu();
    }

    /** A round glass button: white 7 % with the 1.5 px edge; focused, white 22 % with the 3 px ring, scaled 1.06. */
    private FrameLayout roundButton(View glyph, int glyphPx) {
        Context c = this;
        FrameLayout b = new FrameLayout(c);
        float r = Ui.fx(c, 52);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused},
                Ui.shape(HomeUi.FILL_FOCUS, r, Ui.px(c, 3), HomeUi.RING_FOCUS));
        s.addState(new int[] {}, Ui.shape(Ui.FILL, r, Math.max(1, Math.round(Ui.fx(c, 1.5f))), Ui.EDGE));
        b.setBackground(s);
        b.setFocusable(true);
        // started by an intent the window can be in touch mode: the buttons still take the focus (remote only)
        b.setFocusableInTouchMode(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setStateListAnimator(Ui.focusScale(b, MediaUi.FOCUS_SCALE));
        b.addView(glyph, MediaUi.at(Ui.px(c, glyphPx), Ui.px(c, glyphPx), Gravity.CENTER));
        return b;
    }

    /** mm:ss, or h:mm:ss from an hour (mockup 12). */
    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Service state
    // -----------------------------------------------------------------------------------------------------------

    @Override public void onChanged(MusicService.State s) {
        if (s == null) return;
        boolean newList = s.list != list;
        list = s.list;
        Uri u = s.index >= 0 && s.index < list.size() ? list.get(s.index) : null;
        if (newList || s.index != index || (u != null && !u.equals(current))) {
            index = s.index;
            current = u;
            songChanged();
        }
        if (newList && carouselScroll != null) {
            // the playlist changed under the open carousel: build it again on the new list
            closeCarousel();
            openCarousel();
        }
        title.setText(s.title != null ? s.title : "");
        artist.setText(join(s.artist, s.album));
        if (s.art != null) {
            cover.setImageBitmap(s.art);
            cover.setVisibility(View.VISIBLE);
        } else {
            cover.setImageDrawable(null);
            cover.setVisibility(View.GONE);
        }
        if (s.lyrics != shownLyrics) {
            shownLyrics = s.lyrics;
            lyrics.setLyrics(s.lyrics);
            Log.i(TAG, "media music screen lyrics=" + (s.lyrics != null ? s.lyrics.lines().size() : -1));
        }
        showLyrics();
        playGlyph.set(s.playing ? MediaUi.G_PAUSE : MediaUi.G_PLAY);
        loopGlyph.set(loopKind(s.mode));
        updateBars(s.audioSessionId);
        updateTimes(s.position, s.duration);
        menu.refresh();
    }

    @Override public void onStopped() {
        Log.i(TAG, "media music screen: music stopped, leaving");
        finish();
    }

    private static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b == null ? "" : b;
        if (b == null || b.isEmpty()) return a;
        return a + ", " + b;
    }

    /** A new song: its format decides the bars (read on the worker); the carousel marks it. */
    private void songChanged() {
        final int gen = ++songGen;
        barsAllowed = null;
        endHold();
        bars.stop();
        bars.setVisibility(View.INVISIBLE);
        markPlaying();
        final Uri u = current;
        if (u == null) return;
        worker.execute(() -> {
            String[] mimes = formatOf(u);
            boolean ok = true;
            for (String m : mimes) {
                if (m == null) continue;
                for (String no : NO_BARS) if (no.equalsIgnoreCase(m)) ok = false;
            }
            final boolean allowed = ok;
            handler.post(() -> {
                if (gen != songGen) return;
                barsAllowed = allowed;
                Log.i(TAG, "media music screen format container=" + mimes[0] + " track=" + mimes[1] + " bars="
                        + allowed);
                updateBars(svc != null ? svc.state().audioSessionId : 0);
            });
        });
    }

    /** {container MIME, audio track MIME} of the song (worker); either may be null. */
    private String[] formatOf(Uri u) {
        String container = null, track = null;
        String path = PlaylistLoader.pathOf(this, u);
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            if (path != null) r.setDataSource(path);
            else r.setDataSource(this, u);
            container = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
        } catch (RuntimeException e) {
            Log.w(TAG, "media music format: " + e);
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
                // released
            }
        }
        MediaExtractor x = new MediaExtractor();
        try {
            if (path != null) x.setDataSource(path);
            else x.setDataSource(this, u, null);
            for (int i = 0; i < x.getTrackCount(); i++) {
                String m = x.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    track = m;
                    break;
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            Log.w(TAG, "media music track format: " + e);
        } finally {
            x.release();
        }
        if (container == null) {
            try {
                container = getContentResolver().getType(u);
            } catch (RuntimeException ignored) {
                // no type
            }
        }
        String name = path != null ? path : u.getLastPathSegment();
        if (name != null) {
            String low = name.toLowerCase(Locale.ROOT);
            if (low.endsWith(".ac3") && (container == null || !container.startsWith("audio/"))) container = "audio/ac3";
            if ((low.endsWith(".eac3") || low.endsWith(".ec3")) && (container == null || !container.startsWith("audio/"))) {
                container = "audio/eac3";
            }
        }
        return new String[] {container, track};
    }

    /** Bars only while started, for a format VAVA drew them for, with a session and RECORD_AUDIO. */
    private void updateBars(int sessionId) {
        if (!started || barsAllowed == null || !barsAllowed || sessionId <= 0) {
            if (bars.running()) bars.stop();
            bars.setVisibility(View.INVISIBLE);
            return;
        }
        if (sessionId == barsFailed) {
            bars.setVisibility(View.INVISIBLE);
            return;
        }
        boolean on = bars.start(sessionId);
        if (!on) barsFailed = sessionId;
        bars.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
    }

    private void showLyrics() {
        boolean on = lyricsOn && shownLyrics != null && carouselScroll == null;
        int v = on ? View.VISIBLE : View.GONE;
        if (lyrics.getVisibility() != v) {
            lyrics.setVisibility(v);
            Log.i(TAG, "media music screen lyrics " + (on ? "shown" : "hidden"));
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (svc != null) {
                long pos = svc.position();
                updateTimes(pos, svc.state().duration);
                if (lyrics.getVisibility() == View.VISIBLE) {
                    int line = lyrics.setPosition(pos);
                    if (line != Integer.MIN_VALUE) {
                        Log.i(TAG, "media music lyric line=" + line + " at=" + pos + " text=" + lyrics.line(line));
                    }
                }
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    private void updateTimes(long pos, long dur) {
        setIfChanged(posText, time(pos));
        boolean known = dur > 0;
        setIfChanged(durText, known ? time(dur) : "");
        seek.setVisibility(known ? View.VISIBLE : View.INVISIBLE);
        if (known) seek.set(pos / (float) dur);
    }

    /** The ticker runs every 50 ms: a TextView is only touched when its text really changes. */
    private static void setIfChanged(TextView v, String text) {
        if (!text.contentEquals(v.getText())) v.setText(text);
    }

    private static int loopKind(LoopMode m) {
        if (m == LoopMode.ONE) return Glyph.LOOP_ONE;
        if (m == LoopMode.SHUFFLE) return Glyph.SHUFFLE;
        return Glyph.LOOP_ALL;
    }

    CharSequence loopLabel(LoopMode m) {
        if (m == LoopMode.ONE) return getText(R.string.media_repeat_current);
        if (m == LoopMode.SHUFFLE) return getText(R.string.media_shuffle_all);
        return getText(R.string.media_repeat_all);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Controls
    // -----------------------------------------------------------------------------------------------------------

    /** The Loop mode button: VAVA's cycle with its toast. */
    private void cycleLoop() {
        if (svc == null) return;
        LoopMode m = svc.cycleMode();
        int t = m == LoopMode.ONE ? R.string.media_repeat_current_notif
                : m == LoopMode.SHUFFLE ? R.string.media_shuffle_on_notif : R.string.media_repeat_all_notif;
        MediaUi.toast(root, getText(t), 2000);
        Log.i(TAG, "media music screen loop " + m);
    }

    /** The menu's Loop mode list: the chosen mode, without a toast (VAVA's second level). */
    void setLoop(LoopMode want) {
        if (svc == null) return;
        for (int i = 0; i < 3 && svc.state().mode != want; i++) svc.cycleMode();
        Log.i(TAG, "media music menu loop " + svc.state().mode);
    }

    LoopMode loop() {
        return svc != null ? svc.state().mode : LoopMode.ALL;
    }

    private void seekBy(long delta) {
        if (svc == null) return;
        long to = Math.max(0, svc.position() + delta);
        svc.seek(to);
        Log.i(TAG, "media music seek to " + to);
    }

    private final Runnable holdTick = new Runnable() {
        @Override public void run() {
            if (holdDir == 0 || svc == null) return;
            holdSteps++;
            long step = holdSteps <= 5 ? 1000 : holdSteps <= 10 ? 5000 : 10000;
            long to = Math.max(0, svc.position() + holdDir * step);
            svc.seek(to);
            Log.i(TAG, "media music fast seek step=" + holdSteps + " by=" + (holdDir * step) + " to=" + to);
            handler.postDelayed(this, HOLD_MS);
        }
    };

    private void endHold() {
        handler.removeCallbacks(holdTick);
        holdDir = 0;
        holdSteps = 0;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Carousel (Down; like mockup 09)
    // -----------------------------------------------------------------------------------------------------------

    private void openCarousel() {
        if (carouselScroll != null || list.isEmpty()) return;
        Context c = this;
        carouselScroll = new HorizontalScrollView(c);
        carouselScroll.setHorizontalScrollBarEnabled(false);
        carouselScroll.setFocusable(false);
        Ui.noClip(carouselScroll);
        LinearLayout strip = new LinearLayout(c);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        Ui.noClip(strip);
        int pad = Ui.px(c, 24);
        strip.setPadding(Ui.px(c, MediaUi.SIDE), pad, Ui.px(c, MediaUi.SIDE), pad);
        cards.clear();
        List<String> names = cardNames(list);
        for (int i = 0; i < list.size(); i++) {
            MediaUi.Card card = MediaUi.stripCard(c, names.get(i));
            card.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.view.getLayoutParams();
            if (i > 0) lp.leftMargin = Ui.px(c, 28);
            strip.addView(card.view, lp);
            cards.add(card);
        }
        carouselScroll.addView(strip);
        FrameLayout.LayoutParams sp = MediaUi.at(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sp.bottomMargin = Ui.px(c, MediaUi.BOTTOM) - pad;
        root.addView(carouselScroll, sp);
        // the carousel takes the place of the times and the buttons; the lyrics hide (VAVA)
        seekRow.setVisibility(View.GONE);
        buttons.setVisibility(View.GONE);
        showLyrics();
        markPlaying();
        focusCard(index, false);
        Log.i(TAG, "media music carousel open items=" + list.size() + " at=" + index);
    }

    private void closeCarousel() {
        if (carouselScroll == null) return;
        root.removeView(carouselScroll);
        carouselScroll = null;
        cards.clear();
        carouselFocus = -1;
        seekRow.setVisibility(View.VISIBLE);
        buttons.setVisibility(View.VISIBLE);
        showLyrics();
        btnPlay.requestFocus();
        Log.i(TAG, "media music carousel closed");
    }

    private void markPlaying() {
        for (int i = 0; i < cards.size(); i++) cards.get(i).playing.setVisibility(i == index ? View.VISIBLE : View.GONE);
    }

    private void focusCard(int i, boolean smooth) {
        if (cards.isEmpty()) return;
        carouselFocus = Math.max(0, Math.min(cards.size() - 1, i));
        final View v = cards.get(carouselFocus).view;
        v.requestFocus();
        v.post(() -> {
            if (carouselScroll == null) return;
            int x = v.getLeft() + v.getWidth() / 2 - carouselScroll.getWidth() / 2;
            if (smooth) carouselScroll.smoothScrollTo(Math.max(0, x), 0);
            else carouselScroll.scrollTo(Math.max(0, x), 0);
        });
        for (int k = carouselFocus - 3; k <= carouselFocus + 6; k++) loadArt(k);
    }

    private void moveCard(int dir) {
        int to = carouselFocus + dir;
        if (to < 0 || to >= cards.size()) {
            MediaUi.shake(cards.get(carouselFocus).view);
            Log.i(TAG, "media music carousel end " + (dir < 0 ? "first" : "last"));
            return;
        }
        focusCard(to, true);
    }

    /**
     * The cards' names: the file name without its extension (as VAVA's carousel), keeping the extension only where two
     * songs of the list would otherwise read the same (song.flac, song.ogg...).
     */
    static List<String> cardNames(List<Uri> uris) {
        List<String> full = new ArrayList<>(uris.size());
        List<String> base = new ArrayList<>(uris.size());
        java.util.Map<String, Integer> count = new java.util.HashMap<>();
        for (Uri u : uris) {
            String n = u.getLastPathSegment();
            if (n == null) n = u.toString();
            int dot = n.lastIndexOf('.');
            String b = dot > 0 ? n.substring(0, dot) : n;
            full.add(n);
            base.add(b);
            count.merge(b, 1, Integer::sum);
        }
        List<String> out = new ArrayList<>(uris.size());
        for (int i = 0; i < base.size(); i++) out.add(count.get(base.get(i)) > 1 ? full.get(i) : base.get(i));
        return out;
    }

    /** A card's picture: the song's embedded cover decoded near the card size (worker), kept in an 8 MB LruCache. */
    private void loadArt(int i) {
        if (i < 0 || i >= cards.size()) return;
        final Uri u = list.get(i);
        final String key = u.toString();
        final MediaUi.Card card = cards.get(i);
        Bitmap b = thumbs.get(key);
        if (b != null) {
            card.thumb.setImageBitmap(b);
            return;
        }
        if (card.thumb.getTag() != null) return;
        card.thumb.setTag(key);
        worker.execute(() -> {
            Bitmap t = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                if ("file".equals(u.getScheme())) r.setDataSource(u.getPath());
                else r.setDataSource(this, u);
                byte[] pic = r.getEmbeddedPicture();
                if (pic != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                    int sample = 1;
                    // near the card picture (340 x 160): halve while both sides stay at least that large
                    while (o.outWidth / (sample * 2) >= MediaUi.CARD_W && o.outHeight / (sample * 2) >= MediaUi.THUMB_H) {
                        sample *= 2;
                    }
                    o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    t = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                Log.w(TAG, "media music card art: " + e);
            } finally {
                try {
                    r.release();
                } catch (Exception ignored) {
                    // released
                }
            }
            final Bitmap done = t;
            handler.post(() -> {
                if (done == null) return;
                thumbs.put(key, done);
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

        if (menu.isOpen() && menu.onKey(e)) return true;

        if (carouselScroll != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) moveCard(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_BACK:
                    if (first) closeCarousel();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
                default:
                    if (isOk(code)) {
                        if (first && svc != null) {
                            int chosen = carouselFocus;
                            closeCarousel();
                            Log.i(TAG, "media music carousel jump " + chosen);
                            svc.jump(chosen);
                        }
                        return true;
                    }
                    break;
            }
        }

        if (isOk(code)) {
            View f = getCurrentFocus();
            if (f == btnPrev || f == btnNext) {
                if (first) {
                    endHold();
                    holdDir = f == btnNext ? 1 : -1;
                    handler.postDelayed(holdTick, HOLD_MS);
                } else if (!down && holdDir != 0) {
                    int dir = holdDir;
                    boolean seeked = holdSteps > 0;
                    endHold();
                    if (!seeked && svc != null) {
                        if (dir > 0) svc.next();
                        else svc.previous();
                        Log.i(TAG, "media music screen " + (dir > 0 ? "next" : "previous"));
                    }
                }
                return true;
            }
            if (first && svc != null) {
                if (f == btnLoop) {
                    cycleLoop();
                } else {
                    svc.toggle();
                    if (f != btnPlay) btnPlay.requestFocus();
                }
            }
            return true;
        }

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (getCurrentFocus() == null) {
                    if (first) btnPlay.requestFocus();
                    return true;
                }
                return super.dispatchKeyEvent(e);
            default:
                break;
        }
        if (!down) return isHandled(code) || super.dispatchKeyEvent(e);

        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? STEP_MS : -STEP_MS);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (first && svc != null) svc.toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (first && svc != null) svc.play();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (first && svc != null) svc.pause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (first && svc != null) svc.stopMusic();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (first && svc != null) svc.next();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (first && svc != null) svc.previous();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (first) openCarousel();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) menu.toggle();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (first) {
                    Log.i(TAG, "media music screen back: music plays on");
                    finish();
                }
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private static boolean isHandled(int code) {
        switch (code) {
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
                return true;
            default:
                return false;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Menu actions
    // -----------------------------------------------------------------------------------------------------------

    /** Audio mode was opened from the menu: the menu comes back on that row when the player is on top again. */
    private boolean menuReturn;

    void openAudioMode() {
        Log.i(TAG, "media music menu audio_mode open");
        menu.close();
        menuReturn = true;
        startActivity(new Intent(this, AudioOptionsActivity.class).putExtra(AudioOptionsActivity.WHICH,
                AudioOptionsActivity.MODE));
    }

    void toggleLyrics() {
        lyricsOn = !lyricsOn;
        prefs.edit().putBoolean(KEY_LYRICS, lyricsOn).apply();
        Log.i(TAG, "media music menu lyrics " + (lyricsOn ? "on" : "off"));
        showLyrics();
    }

    /** Turn Off Screen: Prism's one screen-off path; the music plays on. */
    void screenOff() {
        Log.i(TAG, "media music menu screen_off");
        menu.close();
        PowerCalls.screenOff(this);
    }

    /** Name, size and duration of the song (Audio details), read on the worker. */
    void readDetails(java.util.function.Consumer<String[]> done) {
        final Uri u = current;
        final long dur = svc != null ? svc.state().duration : 0;
        if (u == null) {
            done.accept(new String[] {"", "", ""});
            return;
        }
        worker.execute(() -> {
            String name = null;
            long size = -1;
            String path = PlaylistLoader.pathOf(this, u);
            if (path != null) {
                File f = new File(path);
                name = f.getName();
                size = f.length();
            } else if ("content".equals(u.getScheme())) {
                try (Cursor cur = getContentResolver().query(u,
                        new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                    if (cur != null && cur.moveToFirst()) {
                        name = cur.getString(0);
                        if (!cur.isNull(1)) size = cur.getLong(1);
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "media music details: " + e);
                }
            }
            final String[] out = {name != null ? name : String.valueOf(u.getLastPathSegment()),
                    size > 0 ? Formatter.formatFileSize(this, size) : "", dur > 0 ? time(dur) : ""};
            handler.post(() -> done.accept(out));
        });
    }

    CharSequence songTitle() {
        return title.getText();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Menu (mockup 13): a glass panel at the bottom right over the dimmed screen
    // -----------------------------------------------------------------------------------------------------------

    private final class MusicMenu {
        static final int PANEL_W = 640, EDGE = 40, RADIUS = 36, PAD = 22, ROW_H = 68, ROW_RADIUS = 20;
        private static final int MAIN = 0, LOOP = 1, DETAILS = 2;
        private final LoopMode[] loops = {LoopMode.ALL, LoopMode.ONE, LoopMode.SHUFFLE};

        private View dim;
        private LinearLayout panel;
        private LinearLayout list;
        private TextView head;
        private final List<View> rows = new ArrayList<>();
        private final List<Runnable> oks = new ArrayList<>();
        /** Per row: Right acts as OK (rows that open something). */
        private final List<Boolean> opens = new ArrayList<>();
        private int focus = -1, level = MAIN, mainFocus;
        private TextView loopValue;
        private Glyph lyricsSwitch;

        boolean isOpen() {
            return panel != null;
        }

        void toggle() {
            if (isOpen()) close();
            else open();
        }

        void open() {
            closeCarousel();
            Context c = MusicPlayerActivity.this;
            dim = new View(c);
            dim.setBackgroundColor(0x66000000);
            root.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            mainFocus = 0;
            showMain();
            Log.i(TAG, "media music menu open");
        }

        void close() {
            if (panel == null) return;
            root.removeView(panel);
            root.removeView(dim);
            panel = null;
            dim = null;
            list = null;
            rows.clear();
            oks.clear();
            opens.clear();
            focus = -1;
            level = MAIN;
            btnPlay.requestFocus();
            Log.i(TAG, "media music menu closed");
        }

        /** The service changed (song, mode): the values on the first level follow. */
        void refresh() {
            if (panel == null || level == DETAILS) return;
            head.setText(level == MAIN ? songTitle() : getText(R.string.media_loop_mode));
            if (level == MAIN && loopValue != null) loopValue.setText(loopLabel(loop()));
        }

        private void begin(CharSequence t, int lvl) {
            Context c = MusicPlayerActivity.this;
            if (panel != null) root.removeView(panel);
            panel = new LinearLayout(c);
            panel.setOrientation(LinearLayout.VERTICAL);
            MediaUi.glass(panel, RADIUS);
            panel.setPadding(Ui.px(c, PAD), Ui.px(c, 14), Ui.px(c, PAD), Ui.px(c, PAD));
            Ui.noClip(panel);
            head = MediaUi.label(c, t, 34, 700, Ui.INK_ON);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
            panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84)));
            ScrollView scroll = new Ui.PanelScroll(c, Ui.px(c, PAD));      // clips rows to the panel
            scroll.setFocusable(false);
            list = new LinearLayout(c);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, Ui.px(c, 4), 0, Ui.px(c, 4));
            Ui.noClip(list);
            scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            FrameLayout.LayoutParams lp = MediaUi.at(Ui.px(c, PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.BOTTOM);
            int e = Ui.px(c, EDGE);
            lp.setMargins(e, e, e, e);
            root.addView(panel, lp);
            level = lvl;
            rows.clear();
            oks.clear();
            opens.clear();
            focus = -1;
            loopValue = null;
            lyricsSwitch = null;
        }

        private void showMain() {
            begin(songTitle(), MAIN);
            addRow(VideoMenu.I_AUDIO, 0, getText(R.string.media_audio_mode), null, true,
                    MusicPlayerActivity.this::openAudioMode);
            addRow(VideoMenu.I_INFO, 0, getText(R.string.media_audio_details), null, true, () -> {
                mainFocus = focus;
                showDetails();
            });
            loopValue = addRow(VideoMenu.I_LOOP, 0, getText(R.string.media_loop_mode), loopLabel(loop()), true, () -> {
                mainFocus = focus;
                showLoops();
            });
            addRow(0, Glyph.LYRICS, getText(R.string.media_lyrics), null, false, () -> {
                toggleLyrics();
                if (lyricsSwitch != null) lyricsSwitch.setOn(lyricsOn);
            });
            addRow(0, Glyph.POWER, getText(R.string.media_turn_off_screen), null, true,
                    MusicPlayerActivity.this::screenOff);
            focusRow(mainFocus);
        }

        private void showLoops() {
            begin(getText(R.string.media_loop_mode), LOOP);
            int sel = 0;
            final List<Glyph> radios = new ArrayList<>();
            for (int i = 0; i < loops.length; i++) {
                final int k = i;
                if (loops[i] == loop()) sel = i;
                Glyph rd = addRadio(loopLabel(loops[i]), loops[i] == loop(), () -> {
                    setLoop(loops[k]);
                    for (int j = 0; j < radios.size(); j++) radios.get(j).setOn(j == k);
                });
                radios.add(rd);
            }
            focusRow(sel);
        }

        private void showDetails() {
            begin(getText(R.string.media_audio_details), DETAILS);
            final LinearLayout box = list;
            readDetails(v -> {
                if (panel == null || level != DETAILS || list != box) return;
                infoLine(R.string.media_info_name, v[0]);
                infoLine(R.string.media_info_size, v[1]);
                infoLine(R.string.media_info_duration, v[2]);
                Log.i(TAG, "media music menu details name=" + v[0] + " size=" + v[1] + " duration=" + v[2]);
            });
        }

        private void infoLine(int label, CharSequence value) {
            Context c = MusicPlayerActivity.this;
            LinearLayout r = new LinearLayout(c);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
            r.addView(MediaUi.label(c, getText(label), 27, 500, Ui.INK_ON), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView v = MediaUi.label(c, value == null || value.length() == 0 ? "-" : value, 24, 400, Ui.INK_DIM);
            v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            MediaUi.tabular(v);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            vp.leftMargin = Ui.px(c, 24);
            r.addView(v, vp);
            list.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, ROW_H)));
        }

        private void back() {
            if (level == MAIN) close();
            else showMain();
        }

        private void focusRow(int i) {
            if (rows.isEmpty()) return;
            focus = Math.max(0, Math.min(rows.size() - 1, i));
            rows.get(focus).requestFocus();
        }

        /** Keys while open; false for the ones the player keeps (media keys). */
        boolean onKey(KeyEvent e) {
            int code = e.getKeyCode();
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            boolean first = down && e.getRepeatCount() == 0;
            Runnable ok = focus >= 0 && focus < oks.size() ? oks.get(focus) : null;
            switch (code) {
                case KeyEvent.KEYCODE_BACK:
                    if (first) back();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    if (first) close();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down && !rows.isEmpty()) {
                        int to = focus + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                        if (to < 0 || to >= rows.size()) MediaUi.shake(rows.get(focus));
                        else focusRow(to);
                    } else if (down && level == DETAILS) {
                        MediaUi.shake(panel);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (!first) return true;
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT && level != MAIN) back();
                    else if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ok != null && opens.get(focus)) ok.run();
                    else if (ok != null && level == MAIN && focus == 3) ok.run(); // Lyrics: Left/Right switch it
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (first && ok != null) ok.run();
                    return true;
                default:
                    return false;
            }
        }

        private LinearLayout baseRow() {
            Context c = MusicPlayerActivity.this;
            LinearLayout r = new LinearLayout(c);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setFocusable(true);
            r.setFocusableInTouchMode(true);
            r.setBackground(MediaUi.focusBg(c, Ui.fx(c, ROW_RADIUS)));
            r.setStateListAnimator(Ui.focusScale(r, MediaUi.FOCUS_SCALE));
            r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
            return r;
        }

        private void add(LinearLayout r, Runnable ok, boolean opensSomething) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.px(MusicPlayerActivity.this, ROW_H));
            lp.bottomMargin = Ui.px(MusicPlayerActivity.this, 6);
            list.addView(r, lp);
            rows.add(r);
            oks.add(ok);
            opens.add(opensSomething);
        }

        private TextView rowLabel(CharSequence s) {
            TextView l = MediaUi.label(MusicPlayerActivity.this, s, 27, 500, Ui.INK_ON);
            l.setDuplicateParentStateEnabled(true);
            return l;
        }

        /**
         * A first-level row: icon (a VideoMenu icon, or one of ours), label, value or (Lyrics) the switch, chevron.
         * Returns the value view.
         */
        private TextView addRow(int videoIcon, int ownIcon, CharSequence label, CharSequence value, boolean chevron,
                Runnable ok) {
            Context c = MusicPlayerActivity.this;
            LinearLayout r = baseRow();
            View ic = videoIcon != 0 ? new VideoMenu.Icon(c, videoIcon) : new Glyph(c, ownIcon, Ui.INK_ON);
            ic.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32));
            ip.rightMargin = Ui.px(c, 22);
            r.addView(ic, ip);
            r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView v = MediaUi.label(c, value == null ? "" : value, 24, 400, 0);
            v.setTextColor(Ui.valueInk());
            v.setDuplicateParentStateEnabled(true);
            v.setMaxWidth(Ui.px(c, 300));
            r.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            if (ownIcon == Glyph.LYRICS) {
                lyricsSwitch = new Glyph(c, Glyph.SWITCH, 0);
                lyricsSwitch.setOn(lyricsOn);
                r.addView(lyricsSwitch, new LinearLayout.LayoutParams(Ui.px(c, 64), Ui.px(c, 38)));
            }
            Ui.Chevron ch = new Ui.Chevron(c);
            ch.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 24));
            cp.leftMargin = Ui.px(c, 14);
            r.addView(ch, cp);
            if (!chevron) ch.setVisibility(View.GONE);
            add(r, ok, chevron);
            return v;
        }

        /** A second-level choice: radio and label. */
        private Glyph addRadio(CharSequence label, boolean checked, Runnable ok) {
            Context c = MusicPlayerActivity.this;
            LinearLayout r = baseRow();
            Glyph rd = new Glyph(c, Glyph.RADIO, Ui.INK_ON);
            rd.setOn(checked);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
            rp.rightMargin = Ui.px(c, 20);
            r.addView(rd, rp);
            r.addView(rowLabel(label), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            add(r, ok, false);
            return rd;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Glyphs (24 x 24 grid, stroked as the mockups' SVGs; nothing copied from another APK)
    // -----------------------------------------------------------------------------------------------------------

    static final class Glyph extends View {
        static final int PREV = 1, NEXT = 2, LOOP_ALL = 3, LOOP_ONE = 4, SHUFFLE = 5, NOTE = 6, LYRICS = 7,
                POWER = 8, RADIO = 9, SWITCH = 10;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final int color;
        private int kind;
        private boolean on;

        Glyph(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            this.color = color;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(int k) {
            if (k == kind) return;
            kind = k;
            invalidate();
        }

        void setOn(boolean v) {
            if (v == on) return;
            on = v;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            if (kind == SWITCH) {
                Ui.drawSwitch(cv, p, r, getWidth(), getHeight(), on ? 1f : 0f);
                return;
            }
            float s = Math.min(getWidth(), getHeight()) / 24f;
            cv.save();
            cv.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            cv.scale(s, s);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(kind == NOTE ? 1.6f : 2f);
            path.reset();
            switch (kind) {
                case PREV:
                case NEXT:
                    if (kind == NEXT) {
                        cv.scale(-1, 1, 12, 12);
                    }
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    p.setStrokeWidth(1.2f);
                    r.set(5, 5, 7.6f, 19);
                    cv.drawRoundRect(r, 1, 1, p);
                    path.moveTo(19, 5.5f);
                    path.lineTo(9.5f, 12);
                    path.lineTo(19, 18.5f);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case LOOP_ALL:
                case LOOP_ONE:
                    path.moveTo(4.5f, 11);
                    path.lineTo(4.5f, 9.5f);
                    path.quadTo(4.5f, 7, 7, 7);
                    path.lineTo(19, 7);
                    path.moveTo(16, 4);
                    path.lineTo(19, 7);
                    path.lineTo(16, 10);
                    path.moveTo(19.5f, 13);
                    path.lineTo(19.5f, 14.5f);
                    path.quadTo(19.5f, 17, 17, 17);
                    path.lineTo(5, 17);
                    path.moveTo(8, 14);
                    path.lineTo(5, 17);
                    path.lineTo(8, 20);
                    cv.drawPath(path, p);
                    if (kind == LOOP_ONE) {
                        p.setStrokeWidth(1.8f);
                        cv.drawLine(11, 10.6f, 12.4f, 9.6f, p);
                        cv.drawLine(12.4f, 9.6f, 12.4f, 14.4f, p);
                    }
                    break;
                case SHUFFLE:
                    path.moveTo(3.5f, 7);
                    path.lineTo(7, 7);
                    path.cubicTo(11.5f, 7, 12.5f, 17, 17, 17);
                    path.lineTo(20, 17);
                    path.moveTo(3.5f, 17);
                    path.lineTo(7, 17);
                    path.cubicTo(11.5f, 17, 12.5f, 7, 17, 7);
                    path.lineTo(20, 7);
                    path.moveTo(17.5f, 4.5f);
                    path.lineTo(20, 7);
                    path.lineTo(17.5f, 9.5f);
                    path.moveTo(17.5f, 14.5f);
                    path.lineTo(20, 17);
                    path.lineTo(17.5f, 19.5f);
                    cv.drawPath(path, p);
                    break;
                case NOTE:
                    path.moveTo(9, 17.5f);
                    path.lineTo(9, 5.5f);
                    path.lineTo(19, 4);
                    path.lineTo(19, 15.5f);
                    cv.drawPath(path, p);
                    cv.drawCircle(6.6f, 17.6f, 2.4f, p);
                    cv.drawCircle(16.6f, 15.6f, 2.4f, p);
                    break;
                case LYRICS:
                    cv.drawLine(4, 6, 18, 6, p);
                    cv.drawLine(4, 10.5f, 18, 10.5f, p);
                    cv.drawLine(4, 15, 11, 15, p);
                    path.moveTo(17, 19);
                    path.lineTo(17, 13);
                    path.lineTo(20.5f, 12.2f);
                    cv.drawPath(path, p);
                    cv.drawCircle(15.4f, 19, 1.7f, p);
                    break;
                case POWER:
                    r.set(5, 5.5f, 19, 19.5f);
                    cv.drawArc(r, -55, 290, false, p);
                    cv.drawLine(12, 3.5f, 12, 11.5f, p);
                    break;
                case RADIO:
                    p.setStrokeWidth(2.2f);
                    p.setColor(on ? 0xFFFFFFFF : 0x8CFFFFFF);
                    cv.drawCircle(12, 12, 10, p);
                    if (on) {
                        p.setStyle(Paint.Style.FILL);
                        cv.drawCircle(12, 12, 5.5f, p);
                    }
                    break;
                default:
                    break;
            }
            cv.restore();
        }
    }
}
