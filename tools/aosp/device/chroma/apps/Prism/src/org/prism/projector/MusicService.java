package org.prism.projector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;
import android.widget.Toast;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.prism.projector.core.LoopMode;
import org.prism.projector.core.Lyrics;
import org.prism.projector.core.MediaKinds;
import org.prism.projector.core.MusicQueue;
import org.prism.projector.core.PlayScope;
import org.prism.projector.core.TextDecode;

/**
 * Prism Music's player (process :media): plays the music list in the background with the audio engine
 * (EngineHost, no surface), behind a platform MediaSession, so Play/Pause/Stop/Next/Previous keys work anywhere.
 * Started with {@link #ACTION_PLAY} (data URI, optional PlayScope.EXTRA and diskPath); MusicPlayerActivity binds to
 * it (LocalBinder) for the State and the Listener callbacks. Runs in the foreground while playing; stops itself
 * 10 min after a pause with no client bound.
 */
public class MusicService extends Service {
    static final String ACTION_PLAY = "org.prism.projector.music.PLAY";
    static final String SESSION_TAG = "PrismMusic";
    /** Prefs key (prefs "media", as the video player) of the loop mode: ALL, ONE or SHUFFLE. */
    static final String PREF_MODE = "music_mode";
    private static final String CHANNEL = "media_music";
    private static final int NOTIFICATION = 7311;
    private static final long IDLE_STOP_MS = 10 * 60 * 1000L;
    private static final long STEP_MS = 10000;
    private static final int ART_PX = 512;
    private static final float DUCK = 0.2f;
    private static final long LYRICS_MAX_BYTES = 1 << 20;
    /** Playback this long counts as a real play: the run of errors starts over. */
    private static final long PLAYED_MS = 5000;
    private static final String TAG = PlayerEngine.TAG;

    /** What the music player shows. lyrics is null when the song has no .lrc. */
    static final class State {
        int index;
        List<Uri> list = Collections.emptyList();
        Lyrics lyrics;
        long position;
        long duration;
        LoopMode mode;
        int audioSessionId;
        boolean playing;
        String title;
        String artist;
        String album;
        Bitmap art;
    }

    /** Called on the main thread. */
    interface Listener {
        /** The song, its tags or lyrics, play/pause or the loop mode changed. */
        void onChanged(State s);
        /** The service stopped playing for good (Stop, every song failed, idle). */
        void onStopped();
    }

    final class LocalBinder extends Binder {
        MusicService service() {
            return MusicService.this;
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LocalBinder binder = new LocalBinder();
    private final List<Listener> listeners = new ArrayList<>();
    private final State state = new State();
    private SharedPreferences prefs;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private MediaSession session;
    private PlayerEngine engine;
    /** Position kept while the engine is let go (yieldDecoder), -1 otherwise. */
    private long heldAt = -1;
    private static MusicService live;   // main thread
    private MusicQueue queue;
    private boolean prepared;
    private boolean wantPlay;
    private boolean foreground;
    private boolean noisyOn;
    private int clients;
    /** Bumped by every open, so late worker results and posted skips for an older song are dropped. */
    private int generation;
    /** Bumped by every PLAY start, so only the newest list is used. */
    private int listGeneration;
    /** Started (onStartCommand) and not stopped since: a bound-only service dies with its last client. */
    private boolean started;
    /** Errors in a row; reset only after real playback (completion or PLAYED_MS of play). */
    private int errorsInRow;

    /** Polls once a second after prepare until the song has really played PLAYED_MS. */
    private final Runnable playedCheck = new Runnable() {
        @Override public void run() {
            if (engine == null || !prepared) return;
            if (engine.position() >= PLAYED_MS) {
                reallyPlayed();
                return;
            }
            handler.postDelayed(this, 1000);
        }
    };

    private final Runnable idleStop = () -> {
        Log.i(TAG, "media music idle stop");
        stopMusic();
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Log.i(TAG, "media music noisy");
            pause();
        }
    };

    // -----------------------------------------------------------------------------------------------------------
    // Service
    // -----------------------------------------------------------------------------------------------------------

    @Override public void onCreate() {
        super.onCreate();
        live = this;
        prefs = getSharedPreferences(VideoPlayerActivity.PREFS, MODE_PRIVATE);
        audio = getSystemService(AudioManager.class);
        state.mode = savedMode();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.media_music), NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, SESSION_TAG);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { stopMusic(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onSeekTo(long pos) { seek(pos); }
            @Override public void onRewind() { seek(position() - STEP_MS); }
            @Override public void onFastForward() { seek(position() + STEP_MS); }
        }, handler);
        publishState();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A start with startForegroundService must reach startForeground within 5 s, whatever the intent holds.
        goForeground();
        if (intent == null || !ACTION_PLAY.equals(intent.getAction()) || intent.getData() == null) {
            // A plain start (play()/jump() from a bound client after a stop) keeps a list it already has.
            if (queue == null) {
                leaveForeground();
                stopSelf(startId);
            } else {
                started = true;
            }
            return START_NOT_STICKY;
        }
        started = true;
        Uri uri = intent.getData();
        Log.i(TAG, "media music play scheme=" + uri.getScheme());
        final int gen = ++listGeneration;
        wantPlay = true;
        PlaylistLoader.load(this, uri, intent.getStringExtra(PlayScope.EXTRA), intent.getStringExtra("diskPath"),
                MediaKinds.Kind.AUDIO, p -> {
                    if (gen != listGeneration) return;
                    errorsInRow = 0;
                    state.list = Collections.unmodifiableList(new ArrayList<>(p.items));
                    queue = new MusicQueue(p.items.size(), state.mode, null);
                    queue.jump(p.index);
                    Log.i(TAG, "media music list items=" + p.items.size() + " index=" + p.index);
                    openCurrent();
                });
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        clients++;
        handler.removeCallbacks(idleStop);
        return binder;
    }

    @Override public void onRebind(Intent intent) {
        clients++;
        handler.removeCallbacks(idleStop);
    }

    @Override public boolean onUnbind(Intent intent) {
        clients = Math.max(0, clients - 1);
        scheduleIdleStop();
        return true;
    }

    @Override public void onDestroy() {
        if (live == this) live = null;
        handler.removeCallbacksAndMessages(null);
        generation++;
        listGeneration++;
        listeners.clear();
        releaseEngine();
        abandonFocus();
        noisy(false);
        session.setActive(false);
        session.release();
        worker.shutdownNow();
        super.onDestroy();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Controls (main thread): the session callbacks and MusicPlayerActivity call these
    // -----------------------------------------------------------------------------------------------------------

    State state() {
        state.position = position();
        state.duration = engine != null && prepared ? engine.duration() : state.duration;
        state.audioSessionId = engine != null ? engine.audioSessionId() : 0;
        state.playing = engine != null && wantPlay;
        if (queue != null) state.index = queue.current();
        return state;
    }

    void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    void play() {
        if (queue == null || state.list.isEmpty()) return;
        ensureStarted();
        if (engine == null) {
            wantPlay = true;
            openCurrent(Math.max(0, heldAt));
            return;
        }
        if (!requestFocus()) {
            Log.i(TAG, "media music focus refused");
            return;
        }
        wantPlay = true;
        engine.play();
        playingChanged();
    }

    void pause() {
        if (engine == null || !wantPlay) return;
        wantPlay = false;
        engine.pause();
        abandonFocus();
        playingChanged();
    }

    /**
     * The projector has one Dolby decoder and a paused song keeps it, so a film with Dolby sound would fail: pause
     * and let the player go, keep the position; Play opens the song there again.
     */
    private void yieldDecoder() {
        pause();
        if (engine == null) return;
        heldAt = position();
        if (prepared) state.duration = engine.duration();
        handler.removeCallbacks(playedCheck);
        releaseEngine();
        Log.i(TAG, "media music decoder let go at " + heldAt);
        publishState();
    }

    /** The video player calls this before it opens a film (same process, main thread). */
    static void yieldToVideo() {
        if (live != null) live.yieldDecoder();
    }

    void toggle() {
        if (wantPlay) pause();
        else play();
    }

    void next() {
        if (queue == null) return;
        if (queue.next() < 0) return;
        ensureStarted();
        wantPlay = true;
        openCurrent();
    }

    void previous() {
        if (queue == null) return;
        if (queue.previous() < 0) return;
        ensureStarted();
        wantPlay = true;
        openCurrent();
    }

    /** Plays item i of the list (the carousel). */
    void jump(int i) {
        if (queue == null || i < 0 || i >= state.list.size()) return;
        queue.jump(i);
        ensureStarted();
        wantPlay = true;
        openCurrent();
    }

    void seek(long ms) {
        if (engine == null && heldAt >= 0) {
            heldAt = Math.max(0, state.duration > 0 ? Math.min(ms, state.duration) : ms);
            publishState();
            return;
        }
        if (engine == null || !prepared) return;
        long d = engine.duration();
        long to = Math.max(0, d > 0 ? Math.min(ms, d) : ms);
        engine.seek(to);
        publishState();
    }

    long position() {
        return engine != null && prepared ? engine.position() : Math.max(0, heldAt);
    }

    /** VAVA's loop button: ALL, ONE, SHUFFLE; kept in prefs. */
    LoopMode cycleMode() {
        if (queue == null) queue = new MusicQueue(state.list.size(), state.mode, null);
        state.mode = queue.cycle();
        prefs.edit().putString(PREF_MODE, state.mode.name()).apply();
        Log.i(TAG, "media music mode " + state.mode);
        changed();
        return state.mode;
    }

    /** A bound client plays again after a stop: start the service again, so it outlives the client. */
    private void ensureStarted() {
        if (started) return;
        started = true;
        try {
            startForegroundService(new Intent(this, MusicService.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "media music restart: " + e);
        }
    }

    /** Stop: the music ends and the service goes away. */
    void stopMusic() {
        Log.i(TAG, "media music stop");
        generation++;
        listGeneration++;
        started = false;
        wantPlay = false;
        heldAt = -1;
        releaseEngine();
        abandonFocus();
        noisy(false);
        handler.removeCallbacks(idleStop);
        handler.removeCallbacks(playedCheck);
        PlaybackState.Builder b = new PlaybackState.Builder().setActions(actions())
                .setState(PlaybackState.STATE_STOPPED, 0, 0f);
        session.setPlaybackState(b.build());
        session.setActive(false);
        leaveForeground();
        for (Listener l : new ArrayList<>(listeners)) l.onStopped();
        stopSelf();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Playback
    // -----------------------------------------------------------------------------------------------------------

    private void openCurrent() {
        openCurrent(0);
    }

    private void openCurrent(long at) {
        heldAt = -1;
        int i = queue.current();
        if (i < 0 || i >= state.list.size()) {
            stopMusic();
            return;
        }
        final int gen = ++generation;
        final Uri uri = state.list.get(i);
        handler.removeCallbacks(playedCheck);
        prepared = false;
        state.index = i;
        state.duration = 0;
        state.lyrics = null;
        state.art = null;
        state.title = nameOf(uri.getLastPathSegment());
        state.artist = getString(R.string.media_unknown_artist);
        state.album = getString(R.string.media_unknown_album);
        if (engine == null) engine = EngineHost.host(this, (SurfaceHolder) null, engineListener);
        engine.setSurface(null);
        if (wantPlay && !requestFocus()) {
            Log.i(TAG, "media music focus refused");
            wantPlay = false;
        }
        engine.open(uri, at);
        if (wantPlay) engine.play();
        Log.i(TAG, "media music open " + (i + 1) + "/" + state.list.size());
        publishMetadata();
        playingChanged();
        worker.execute(() -> readTags(gen, uri));
    }

    private final PlayerEngine.Listener engineListener = new PlayerEngine.Listener() {
        @Override public void onPrepared(long durationMs) {
            prepared = true;
            handler.removeCallbacks(playedCheck);
            handler.postDelayed(playedCheck, 1000);
            if (durationMs > 0) state.duration = durationMs;
            Log.i(TAG, "media music prepared dur=" + durationMs);
            publishMetadata();
            changed();
        }

        @Override public void onPlaying(boolean playing) {
            publishState();
        }

        @Override public void onCompleted() {
            if (queue == null) return;
            reallyPlayed();
            if (queue.completed() < 0) {
                stopMusic();
                return;
            }
            skipLater();
        }

        @Override public void onError(int media3Code, String detail) {
            errorsInRow++;
            Log.w(TAG, "media music error " + media3Code + " prepared=" + prepared + " inRow=" + errorsInRow);
            handler.removeCallbacks(playedCheck);
            // One toast per run of failures.
            if (errorsInRow == 1) {
                Toast.makeText(MusicService.this, R.string.media_song_failed, Toast.LENGTH_SHORT).show();
            }
            // MusicQueue.failed() counts the same run (played() only after real playback): -1 once a full round
            // of songs has failed in a row.
            if (queue == null || queue.failed() < 0 || errorsInRow >= state.list.size()) {
                stopMusic();
                return;
            }
            skipLater();
        }

        @Override public void onVideoSize(int w, int h, float pixelRatio) {}
        @Override public void onTracksChanged() {}
        @Override public void onCues(CharSequence text, Bitmap image, android.graphics.RectF imageBox) {}
        @Override public void onDecoder(String videoDecoder, String audioDecoder) {
            Log.i(TAG, "media music decoder audio=" + audioDecoder);
        }
    };

    /** The song really played: the run of errors starts over (here and in MusicQueue). */
    private void reallyPlayed() {
        handler.removeCallbacks(playedCheck);
        if (errorsInRow > 0) Log.i(TAG, "media music played, errors reset");
        errorsInRow = 0;
        if (queue != null) queue.played();
    }

    /** Opens the queue's current song on the next looper turn, not inside the failing player's own callback. */
    private void skipLater() {
        final int gen = generation;
        handler.post(() -> {
            if (gen == generation) openCurrent();
        });
    }

    private void releaseEngine() {
        if (engine != null) engine.release();
        engine = null;
        prepared = false;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Tags, art and lyrics (worker)
    // -----------------------------------------------------------------------------------------------------------

    private void readTags(int gen, Uri uri) {
        String title = null;
        String artist = null;
        String album = null;
        long duration = 0;
        Bitmap art = null;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            if ("file".equals(uri.getScheme())) r.setDataSource(uri.getPath());
            else r.setDataSource(this, uri);
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            try {
                if (d != null) duration = Long.parseLong(d.trim());
            } catch (NumberFormatException e) {
                duration = 0;
            }
            try {
                art = scaledArt(r.getEmbeddedPicture());
            } catch (OutOfMemoryError e) {
                Log.w(TAG, "media music art too large");
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "media music tags: " + e);
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
                // already released
            }
        }
        Lyrics lyrics = readLyrics(uri);
        if (!notEmpty(title)) title = titleFromName(uri);
        final String t = title, a = artist, al = album;
        final long dur = duration;
        final Bitmap pic = art;
        handler.post(() -> {
            if (gen != generation) return;
            if (notEmpty(t)) state.title = t.trim();
            if (notEmpty(a)) state.artist = a.trim();
            if (notEmpty(al)) state.album = al.trim();
            if (state.duration <= 0 && dur > 0) state.duration = dur;
            state.art = pic;
            state.lyrics = lyrics;
            Log.i(TAG, "media music tags art=" + (pic != null ? pic.getWidth() + "x" + pic.getHeight() : "none")
                    + " lyrics=" + (lyrics != null ? lyrics.lines().size() : -1));
            publishMetadata();
            if (foreground) notifyNow();
            changed();
        });
    }

    /** The embedded picture, its longer side scaled to 512 px. */
    private static Bitmap scaledArt(byte[] b) {
        if (b == null || b.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= ART_PX) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap bm = BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (bm == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        if (Math.max(w, h) == ART_PX) return bm;
        float k = (float) ART_PX / Math.max(w, h);
        Bitmap s = Bitmap.createScaledBitmap(bm, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        if (s != bm) bm.recycle();
        return s;
    }

    /** The same-name .lrc next to the song, or null. */
    private Lyrics readLyrics(Uri uri) {
        String path = PlaylistLoader.pathOf(this, uri);
        if (path == null) return null;
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        String base = dot > slash ? path.substring(0, dot) : path;
        File f = new File(base + ".lrc");
        if (!f.isFile()) f = new File(base + ".LRC");
        if (!f.isFile() || f.length() > LYRICS_MAX_BYTES) return null;
        try {
            byte[] b = Files.readAllBytes(f.toPath());
            Lyrics l = Lyrics.parse(TextDecode.decode(b, VideoPlayerActivity.autoFallback()));
            return l.lines().isEmpty() ? null : l;
        } catch (Exception e) {
            Log.w(TAG, "media music lyrics: " + e);
            return null;
        }
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    /** The file name without its extension, when the song has no title tag (worker: may query MediaStore). */
    private String titleFromName(Uri uri) {
        String path = PlaylistLoader.pathOf(this, uri);
        return nameOf(path != null ? new File(path).getName() : uri.getLastPathSegment());
    }

    /** A name without its extension; "Music" when there is none. */
    private String nameOf(String name) {
        if (name == null || name.isEmpty()) return getString(R.string.media_music);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // -----------------------------------------------------------------------------------------------------------
    // Session, notification, focus
    // -----------------------------------------------------------------------------------------------------------

    private static long actions() {
        return PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD;
    }

    private void publishState() {
        int s;
        if (engine == null && heldAt >= 0) s = PlaybackState.STATE_PAUSED;
        else if (engine == null) s = queue == null ? PlaybackState.STATE_NONE : PlaybackState.STATE_STOPPED;
        else if (!prepared) s = wantPlay ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED;
        else s = wantPlay ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions())
                .setState(s, position(), s == PlaybackState.STATE_PLAYING ? 1f : 0f)
                .setActiveQueueItemId(state.index).build());
    }

    private void publishMetadata() {
        MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, state.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, state.duration);
        if (state.art != null) b.putBitmap(MediaMetadata.METADATA_KEY_ART, state.art);
        session.setMetadata(b.build());
    }

    /** Play/pause changed: session state, foreground, noisy receiver, idle timer, listeners. */
    private void playingChanged() {
        if (wantPlay) {
            session.setActive(true);
            handler.removeCallbacks(idleStop);
            noisy(true);
            goForeground();
        } else {
            // Paused: stay in the foreground with the notification (Android stops a background app's plain
            // started service after about a minute); only stop and the idle stop leave it.
            noisy(false);
            if (foreground) notifyNow();
            scheduleIdleStop();
        }
        publishState();
        changed();
    }

    private void changed() {
        State s = state();
        for (Listener l : new ArrayList<>(listeners)) l.onChanged(s);
    }

    private void scheduleIdleStop() {
        handler.removeCallbacks(idleStop);
        if (!wantPlay && clients == 0) handler.postDelayed(idleStop, IDLE_STOP_MS);
    }

    private Notification notification() {
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(state.title != null ? state.title : getString(R.string.media_music))
                .setOngoing(true)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()));
        if (state.artist != null) b.setContentText(state.artist);
        if (state.art != null) b.setLargeIcon(state.art);
        return b.build();
    }

    private void goForeground() {
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            foreground = true;
        } catch (RuntimeException e) {
            // ForegroundServiceStartNotAllowedException: playback goes on as a started service
            Log.w(TAG, "media music foreground: " + e);
        }
    }

    private void notifyNow() {
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    private void leaveForeground() {
        if (!foreground) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
    }

    private void noisy(boolean on) {
        if (on == noisyOn) return;
        if (on) {
            registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    Context.RECEIVER_EXPORTED);
        } else {
            try {
                unregisterReceiver(noisy);
            } catch (RuntimeException ignored) {
                // not registered
            }
        }
        noisyOn = on;
    }

    private boolean requestFocus() {
        if (audio == null) return true;
        if (focus != null) return true;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(this::focusChanged, handler)
                .build();
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return true;
        focus = null;
        return false;
    }

    private void focusChanged(int change) {
        Log.i(TAG, "media music focus " + change);
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                // Video (or another player) took the sound: pause; Play asks for focus again.
                yieldDecoder();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (engine != null) engine.setVolume(DUCK);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (engine != null) engine.setVolume(1f);
                break;
            default:
                break;
        }
    }

    private void abandonFocus() {
        if (audio != null && focus != null) audio.abandonAudioFocusRequest(focus);
        focus = null;
        if (engine != null) engine.setVolume(1f);
    }

    private LoopMode savedMode() {
        try {
            LoopMode m = LoopMode.valueOf(prefs.getString(PREF_MODE, LoopMode.ALL.name()));
            return m == LoopMode.ONE || m == LoopMode.SHUFFLE ? m : LoopMode.ALL;
        } catch (IllegalArgumentException e) {
            return LoopMode.ALL;
        }
    }
}
