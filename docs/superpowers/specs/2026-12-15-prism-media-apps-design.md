# Prism media apps (Files, Video, Music, Photos) — design

Date: 2026-12-15. Status: draft for the user's approval (mockups `build/prism-media/01..15`, contact sheet
`build/prism-media/prism-media-mockups.png`).

## Intent and why

After Home and first setup, the VAVA screens people still open are the file manager (XMExplorer) and the apps it
starts: Video (XMVideoPlayer), Music (XMMusicPlayer) and Gallery (XMGallery). The user wants Prism versions of all
of them so "everything looks the same". On Android 13 the video side is broken today: XMVideoPlayer, MStar LocalMM
(MLocalMM2) and MediaTek MultiMediaPlayer all need MStar/MediaTek native libraries that are not on A13
(`libmmedia_jni.so` absent, device check), and the Gallery's 4K-photo path needs the same library. Android's own
`android.media.MediaPlayer` plays H.264 on the projector through the hardware `OMX.MS` decoders (controller test,
picture seen by the camera). User decisions: a player that cannot be fixed is dropped and replaced by one on
Android's engine, and the replacement **adds the features of the original players** (all three). The store is out
of scope (Aptoide stays optional).

Research (exact maps, with device checks): `.superpowers/sdd/release-rewrites/xmexplorer-research.md`,
`video-players-research.md`, `music-gallery-research.md`; latest facts in `progress.md`.

## Goals

- Every reachable feature of XMExplorer, XMVideoPlayer, XMMusicPlayer and XMGallery, plus the useful features of
  MultiMediaPlayer (MMP) and LocalMM (LM), in Prism's dark glass look, in Prism's 10 languages.
- Playback works on A13 with the hardware decoders: local files from internal storage and USB sticks, and the
  http(s)/rtsp links VAVA's player accepted.
- Players are **overlays over the picture** (glass control bar, side menu, cards), never a page that hides the film.
- Every way in keeps working: Home's Files tile, the Inputs bar USB tile, VavaMenu, third-party "open with" VIEW
  intents, and XMExplorer's private `appo/*` types while XMExplorer still ships.
- No MStar/MediaTek call anywhere: no `MMediaPlayer`, no `MtkTvConfig`/`MtkTvAVModeBase`, no `QuickSetting`/
  `TVService`, no Global 3D/HDR writes.

## Non-goals

- No store, no network shares (SMB/DLNA browsing), no cloud, no accounts, no streaming service.
- No new file operations VAVA never had (rename, new folder, multi-select). Sorting is added because MMP had it.
- Help text: own pipeline (Help animations), not here.

## Anti-goals (a failure even if it works)

- Any hardware or picture write from a player (VAVA's 3D reset on every playback, HDR/3D switches, blue mute).
- A delete without a confirmation, or a delete that bypasses Android's storage layer (`/mnt/media_rw`).
- A crash in a decoder taking Prism Settings, Home or the overlays down with it.
- Invented hint or key-help text. VAVA's own hints stay: "Press Menu button to manage" (Files, Video, Gallery) and
  "Hold left/right button to fast forward/backward" (Video, shown 3 times).
- VAVA branding, Dolby/DTS logo artwork (licensed) or `appo`/`xming` names visible to the user.

## Approaches

1. **Inside the Prism app, in its own `:media` process, on `android.media.MediaPlayer` (picked).** Reuses Prism's
   `Ui`, glass, Inter, strings and its Audio/Image overlays (the targets of the players' "Audio mode"/"Image
   mode" rows). The `:media` process isolates decoder or file crashes from Settings and Home. MediaPlayer is in
   the platform, already proven with the hardware decoders, adds no prebuilt and no size, and is 32-bit native.
2. **A separate `org.prism.media` app on Media3/ExoPlayer.** Better containers (AVI, FLV) and subtitles (SSA
   styles, PGS/VobSub) and a richer track API. But Media3 is not in the AOSP 13 tree (checked in the build image:
   `external/exoplayer` holds ExoPlayer 2.17.1 source with `visibility: private` for MediaProvider only, and
   `prebuilts/sdk` has only the deprecated `androidx.media2-exoplayer`), so it means downloading and keeping AARs
   (~2 MB of dex), plus extracting Prism's `Ui` and strings into a shared library and signing a second app.
   ExoPlayer decodes through the same `MediaCodec`/OMX.MS decoders, so it plays no extra codec.
3. **Keep VAVA's apps with the compat fix (MMediaPlayer → MediaPlayer) and restyle nothing.** The fix runs in
   parallel as a stopgap; it keeps VAVA's look, the `QuickSetting`/`TVService` TvConfig writes and the 3D reset,
   and adds none of MMP/LM's features. Rejected as the end state.

Approach 1 wins. The engine sits behind a small `PlayerEngine` interface (prepare, tracks, seek, speed, surface),
so Media3 can be added later as a second engine for the containers MediaPlayer cannot open, if the user wants it
(Open question 1).

## Feature inventory

Marks: **keep** = same behaviour, Prism look; **drop** (why); **new** (source app). "Prism Audio/Image" = Prism's
existing `AudioOptionsActivity` / `ImageActivity` overlays, which replace GFSettings.

### Files (XMExplorer)

| Feature | Mark |
|---|---|
| Device list: Local storage + every USB volume, icon, name (volume label, else UUID), used/total bar, "Available" | keep |
| Live refresh on mount/unmount; the browser closes when its stick is pulled | keep |
| Browser: device name + used/total, category list All / Video / Image / Audio with counts | keep |
| All: real folder browser, folders first, name A-Z, hidden files left out, Back = parent folder | keep |
| Sort by Name / Date / Size / Type (MMP had Type/Date/Name) | new (MMP) |
| Video / Image / Audio: flat lists from MediaStore for that device, thumbnails, empty texts | keep; Image opens as **albums** (Gallery's album grid, below) |
| Thumbnails for videos and photos in All too | new (MMP) |
| File types by extension (VAVA's lists) | keep, plus webp, heic/heif, opus, m4b, webm audio (what A13 decodes) |
| Menu key panel: Set as screensaver (images), Copy, Cut, Paste (All only, greyed when empty), Delete | keep |
| Hint "Press Menu button to manage" in the header | keep (VAVA's text) |
| Copy dialog: Source, Target, file bar, total bar, Stop copy; replace dialog with "Always" | keep; button "Recover" becomes "Replace" (VAVA's wording meant overwrite) |
| Copy/move errors: storage full, cannot read/write, same path, target inside source, name clash | keep |
| Cut = copy then delete | keep; same volume = a rename (fast, nothing to delete) |
| Delete with confirmation, recursive for folders | keep; folder text says it holds files; `Android` folder of internal storage cannot be deleted |
| USB writes through `/mnt/media_rw` | drop (A9 hack; Prism writes through `/storage`, so MediaStore stays right) |
| Open a file: video/music/photo in Prism's players, documents in WPS, APK in the system installer | keep; standard MIME + `content://` URI (FileProvider) instead of `appo/*` + `file://`; OOXML types for docx/xlsx/pptx |
| Set as screensaver: copy to `/sdcard/ScreenSaver`, write Global `gf_screen_saver` | keep; creates the folder if missing (VAVA failed) |
| Media-scanner kick for USB in the first 130 s; `com.appo.*` broadcasts; telemetry `ApkInfoCount`; dead "new device" dialog | drop (A13 scans by itself; private/dead) |
| Menu side effects: `QuickSetting` + `TVService` (TvConfig writes) | drop (unsafe) |
| SMB / DLNA / ISO mount (MMP, LM) | drop (not working on A13; ISO needs mount privileges; Open question 4) |

### Video (XMVideoPlayer + MMP + LM)

| Feature | Mark |
|---|---|
| Full-screen playback, screen kept on, audio focus, pause when left | keep |
| Control bar: title, play/pause, position, seek bar, duration; hides after 5 s; Menu hint at the top | keep |
| Audio format chip (AC3, E-AC3, DTS…, channels) instead of Dolby/DTS logos | keep (logos dropped: licensed artwork) |
| Playlist strip (Down): videos of the same folder (from All) or category (from Video), Up closes, ends shake | keep |
| Resume: "Last time it played until hh:mm:ss / press OK to play it again", positions >= 2 s | keep; wipe at every boot dropped (Open question 3) |
| Seek: Left/Right scrub, short press ±5 s near the position; hint shown at most 3 times | keep |
| Rewind / Fast-forward keys (89/90) ±10 s, repeat while held | new (MMP; VAVA swallowed them) |
| Menu: Image mode, Audio mode | keep → Prism Image / Prism Audio overlays (not GFSettings) |
| Menu: Video ratio Adaptive / Full screen, plus 4:3, 16:9, Overscan | keep + new (MMP/LM screen modes), by surface size only |
| Menu: Zoom 1x / 2x / 4x | new (MMP) |
| Menu: Select Subtitle (Off, external `.srt .ass .ssa .smi .sub`, built-in text tracks) | keep |
| Subtitle appearance: size, colour, position, delay, encoding (Auto + ICU detection) | new (LM, MMP) |
| Menu: Select Sound Track (language, codec, channels) | keep |
| Menu: Speed 0.5x – 2x | new (LM) |
| Menu: Loop mode Repeat once / Repeat current / Repeat all | keep |
| Menu: A-B repeat | new (LM, MMP) |
| Menu: Jump to time | new (MMP, LM) |
| Menu: Video info (name, resolution, size, duration) | keep, plus video codec/HDR and audio track |
| INFO key opens Video info; CAPTIONS key cycles subtitles (if the remote sends them) | new (LM, MMP) |
| Error "Play error! Please try again." once per file | keep |
| Next/Previous, Play/Pause/Stop media keys; Back closes strip/menu/bar, then leaves | keep |
| http, https, rtsp, HLS links | keep (+HLS new) |
| Leaves on input switch (`intent.action.hdmichannel`) and `ACTION_SHUTDOWN` | keep |
| HDR switch, 3D modes, 3D sync invert; 3D reset at every playback | drop (MtkTv display-engine writes, untested; Open question 5) |
| TS program choice, DivX title/edition/chapter, step/slow frame, digit keys, colour keys | drop (MediaPlayer cannot; DivX DRM gone; remote has no such keys) |
| Video rotate, seek-preview thumbnails, PIP / dual decode / 4-video grid, `.mplt` playlists, DRM player | drop (MStar engine features; heavy or unused) |
| Own video grid (`MainActivity`) | drop (hidden from app lists on VAVA and A13; Files > Video is the same list) |

### Music (XMMusicPlayer + MMP)

| Feature | Mark |
|---|---|
| Library = Files > Audio (VAVA's own list was hidden from app lists) | keep |
| Now playing: title, artist and album from tags; unknown artist/album fallbacks; elapsed/total | keep |
| Cover art from the file (embedded picture), else a glass tile | new (helpers existed in VAVA, never called; MMP) |
| Buttons Previous, Play/Pause, Next, Loop mode; hold Previous/Next = fast seek | keep |
| Loop mode Repeat all / Repeat current / Shuffle, with VAVA's toasts | keep |
| Playlist carousel (Down): folder or category list, OK jumps, ends shake | keep |
| Lyrics from a same-name `.lrc` (tags, multi-stamps, encoding detection): current + next line, sweep | keep, drawn in the screen (no TYPE_PHONE window) |
| Lyrics On/Off row | new (MMP "Lyric Options") |
| Visualizer bars (none for AAC/AC3/E-AC3, as VAVA) | keep, Prism colours |
| Menu: Audio mode, Audio details (name, size, duration), Loop mode | keep (Audio mode → Prism Audio) |
| Menu: Turn Off Screen (music with the picture off) | new (MMP "Audio Only"), uses Prism's existing Turn Off Screen path |
| Rewind / Fast-forward keys | new (MMP; VAVA swallowed them) |
| A file that fails to open is skipped; a playback error shows "The song couldn't be played." then the next song | changed (VAVA closed the player) |
| Music continues after leaving the screen | Open question 2 (VAVA: no; MMP/LM: yes) |

### Photos (XMGallery + MMP + LM)

| Feature | Mark |
|---|---|
| Albums: one tile per folder, 2x2 collage, count, "Local storage" for the root; photo grid per album | keep (as Files > Image) |
| Viewer: full screen, Left/Right previous/next, "first/last image" toast + bounce at the ends | keep |
| "Press Menu button to manage" shown 2 s on open | keep |
| Animated GIF | keep |
| Large photos (4K and above) through `MMediaPlayer` | changed: decoded at screen size with `ImageDecoder` (VAVA crashes on A13) |
| Viewer scope: the album / folder it was opened from | changed (VAVA paged through every image on the device) |
| Menu: Set as screensaver, Delete (with confirmation) | keep |
| Menu: Slideshow, Interval (3 / 5 / 10 s), Effect (None, Dissolve, Wipe, Box, Random), Repeat | new (MMP, LM; VAVA's slideshow was dead code) |
| Menu: Rotate (view only, no EXIF write), Zoom 1x / 2x / 4x with D-pad pan | new (LM, MMP; VAVA: touch only) |
| Menu: Photo info (name, resolution, size, date, camera from EXIF) | new (LM, MMP) |
| OK pauses/resumes a running slideshow; otherwise nothing, as VAVA | new (slideshow only) |
| Photo frame mode, 3D photo, set as wallpaper | drop (MMP/LM only; screensaver covers the wallpaper use) |

## Design

### Screens (mockups in `build/prism-media/`, source `make-mockups.py` + `media.css`, rendered by `render.sh`)

| # | Screen | Kind | Mockup |
|---|---|---|---|
| 1 | Files: devices | full page (nothing plays behind Files) | 01-files-devices |
| 2 | Files: browser (category list + 5-column grid, VAVA's Menu hint) | full page | 02-files-browser |
| 3 | Files: Menu panel (right glass panel) | panel | 03-files-menu |
| 4 | Files: copy progress | card | 04-files-copy |
| 5 | Files: replace or skip | card | 05-files-replace |
| 6 | Video: control bar | overlay | 06-video-controls |
| 7 | Video: Menu | right glass panel over the film | 07-video-menu |
| 8 | Video: Select Subtitle + appearance | panel, subtitle visible live | 08-video-subtitles |
| 9 | Video: playlist strip | bottom strip | 09-video-playlist |
| 10 | Video: resume card | card | 10-video-resume |
| 11 | Video: Video info | panel | 11-video-info |
| 12 | Music: now playing (cover, tags, lyrics, visualizer, transport) | full page | 12-music-playing |
| 13 | Music: Menu | panel | 13-music-menu |
| 14 | Image category as albums | full page | 14-photos-albums |
| 15 | Photo viewer with Menu | panel over the photo | 15-photo-viewer |

Not drawn, built in the same look: delete confirmation (like 05), Jump to time (digit-group editor as Prism's
`NetworkAddressActivity`), A-B repeat state chip, sound-track list (like 8), photo grid of one album (like 14,
without collage), Music playlist carousel (like 9), empty states and toasts (VAVA's texts).

Look: Prism's `Ui` constants, Inter, near-black pages with the soft prism glow, white focus ring with a slight
scale-up, coloured chips (folder blue, video red, image orange, audio purple, documents grey, APK green). Over a
picture, panels are darker glass (blurred, ~60 % black) so text stays readable on bright scenes.

### Package, activities and processes

All in `org.prism.projector`, process `:media` for every media activity and the copy service:

| Component | Exported | Filters |
|---|---|---|
| `.FilesActivity` (devices + browser, one activity, Back walks its own stack) | yes, no permission | none (started by name) |
| `.VideoPlayerActivity` (singleTask) | yes | VIEW+DEFAULT: `content`/`file` with `video/*`, `appo/video/*`, `text/texmacs`; `http`/`https`/`rtsp` (+BROWSABLE, + action `tv.intent.action.external.SCHEME_PLAY`) with `video/mp4, video/3gp, video/3gpp, video/3gpp2, video/flv, video/x-flv, appo/video/*`, plus `application/x-mpegurl`, `application/vnd.apple.mpegurl` |
| `.MusicPlayerActivity` (singleTask) | yes | VIEW+DEFAULT: `content`/`file` with `audio/*`, `appo/audio/*`, `application/ogg`, `application/x-ogg`, `application/itunes`, `application/x-flac` |
| `.PhotoViewerActivity` (singleTask) | yes | VIEW+DEFAULT, no scheme: `image/*`, `appo/image/*`, `appo/image/tiff` |
| `.FileCopyService` | no | foreground service while copying |
| `.MediaFileProvider` | no (grants) | `content://` URIs for WPS, the installer and other apps |

- The `appo/*` filters copy VAVA's exact strings so XMExplorer, while it still ships, opens Prism's players.
  Whether Android's resolver matches the three-part `appo/video/*` type is a device check (the controller's
  `resolve-activity` with `appo/video/mp4` found nothing even for VAVA's apps).
- Prism Files starts Prism's players **by component** with the file URI and an extra naming the scope (folder
  path, or device + category); the players build the playlist from it. Other apps use the VIEW filters; then the
  scope is the file's folder (`file://`) or its MediaStore volume (`content://`), as VAVA's players did.
- Callers updated to `.FilesActivity`: `HomeTools.FILES_PACKAGE` (tile shown when the activity exists, always now),
  `InputIds.USB_PACKAGE/USB_ACTIVITY` (Inputs USB tile, `InputSwitchSession.OPEN_FILES`), VavaMenu `Tools.FILES`,
  `tools/tests/test_smc_interface.py` pins. VAVA's LiveTV `InputsPanelActivity.start_USB()` names XMExplorer:
  `hook-livetv.py` (already patching LiveTV) rewrites that string when XMExplorer leaves the image.
- Prism Home's app list already skips Prism; the media activities have no LAUNCHER entry (VAVA's Video, Music and
  Gallery were hidden from app lists too). Files is reached from Home and the USB tile, as today.
- Permissions: `READ_MEDIA_VIDEO/AUDIO/IMAGES` and `RECORD_AUDIO` (visualizer) in `default-permissions-prism.xml`;
  full file access through `MANAGE_EXTERNAL_STORAGE` granted at boot by the probe (`appops`), or
  `WRITE_MEDIA_STORAGE` in `privapp-permissions-prism.xml` — the builder keeps the one that works on the device
  first. `REQUEST_INSTALL_PACKAGES` for the APK route.

### Playback engine

- `android.media.MediaPlayer` on a `SurfaceView` (keeps the hardware path; no `TextureView` copy for 4K).
- Decoders: whatever `/vendor/etc/media_codecs.xml` lists (OMX.MS avc, hevc, dolby-vision, mpeg2, vp8, vp9 to
  confirm) plus AOSP's software codecs (mpeg4/h263, vp8/vp9, av1, aac, mp3, flac, opus, vorbis, amr). HDR goes
  through the vendor's own path; the player writes no picture setting.
- Containers A13's extractors open: MP4/MOV/M4V, MKV/WebM, MPEG-TS/M2TS, MPEG-PS (MPG/VOB), MP3, AAC, FLAC, OGG,
  WAV, AMR, MIDI. Not opened by MediaPlayer: AVI, FLV, ASF/WMV, RM/RMVB. Decision 1: Media3 is added and covers AVI/FLV;
  WMV/RMVB are still listed and show the play error.
- Tracks: `getTrackInfo()` / `selectTrack()` for audio and built-in text tracks; `setPlaybackParams()` for speed;
  `seekTo(ms, SEEK_CLOSEST)` for A-B and jumps.
- Subtitles: one Prism renderer (a text view over the surface) for built-in timed text (`OnTimedTextListener`) and
  external files parsed by Prism (SRT, SSA/ASS text without styles, SAMI, MicroDVD SUB), charset by ICU
  `CharsetDetector`, appearance from the menu. Image subtitles (PGS, VobSub) are not shown.
- Ratio and zoom change the `SurfaceView` layout size only (no `MtkTvUtil` window calls).
- Stored: resume positions (path → ms, last 200) and the players' settings in Prism's preferences.

### Removal from the image (only after each Prism app passes its device tests)

1. Now: nothing removed. The compat fix of VAVA's players (parallel work) is the stopgap.
2. Prism Video passes → remove `XMVideoPlayer`, `MLocalMM2`, `MultiMediaPlayer` from `chroma_tv_arm.mk`
   PRODUCT_PACKAGES and `Android.bp`, their entries in the launcher hide list and compat rules.
3. Prism Music and Photos pass → remove `XMMusicPlayer`, `XMGallery`.
4. Prism Files passes → Home/Inputs/VavaMenu switch to `.FilesActivity` (step done with Files), LiveTV hook
   rewrite enabled, `XMExplorer` removed.
5. The APKs stay in `prebuilt/vava9` for rollback; one release step per stage, each checked with the
   "check all installed apps work" sweep. `A2dpSinkPlayer` is not part of this (MediaTek demo, own decision).

## Testing (on the projector; test rules apply)

- Core rules as plain JUnit in `Prism/core` (`tools/aosp/test-core.sh`): file-type table, sort orders, copy target
  checks (same path, child, name clash), playlist scope, resume store, LRC and subtitle parsers (SRT, ASS, SAMI,
  SUB, encodings), A-B and jump maths, ratio/zoom sizes.
- Test media on a USB stick (FAT32 and exFAT, plus NTFS if vold mounts it) and on internal storage:
  H.264 MP4 1080p, HEVC MKV 4K, HEVC HDR10 4K, Dolby Vision MP4, VP9 WebM, MPEG-2 TS and VOB, MPEG-4 AVI, FLV,
  WMV (the last three expect the error), an MKV with 2 audio tracks (AC3 5.1, AAC) and 2 subtitle tracks, external
  `.srt`/`.ass`/`.smi`/`.sub` in UTF-8 and a legacy code page; MP3 with tags and cover, FLAC, OGG, Opus, M4A, WAV
  with `.lrc`; JPEG with EXIF rotation, PNG, GIF, WebP, HEIC, a 6000x4000 JPEG.
- Per file: picture seen (camera for the first playback; `adb screencap` for menus where the layer is not
  protected), decoder named in `dumpsys media.player`, audio heard, seek, track and subtitle switches, speed,
  A-B, resume after leaving and after a reboot. Temperature log during a 30 min 4K HDR playback (hardware safety).
- Files: copy/cut/paste/delete on USB and internal, each followed by the MediaStore count; stop a copy; pull the
  stick during browsing and during a copy; full target; APK install; PDF and DOCX open in WPS; Set as screensaver
  then check Prism's screensaver picker.
- Entry points: Home Files tile, Inputs USB tile, VavaMenu, `am start -a VIEW -t video/mp4 -d content://…`,
  `-t 'appo/video/*'` while XMExplorer ships, an http MP4 link, Bluetooth-received file.
- Isolation: kill `:media` during playback; Prism Settings and Home stay up.
- No VAVA app is removed before its replacement's run is green; the sweep opens every remaining app after removal.

## Left to the builder

Exact sizes and animations (Prism `Ui` constants); fragments vs views inside `FilesActivity`; thumbnail cache size;
which of `MANAGE_EXTERNAL_STORAGE` / `WRITE_MEDIA_STORAGE` is used; the effect animations' timing.

## New texts (all others are VAVA's, re-translated without VAVA's errors)

Sort by, Name, Date, Size, Type, Replace (for "Recover"), "Delete this folder and everything in it?", Zoom, Speed,
A-B repeat, Jump to time, Size / Colour / Position / Delay / Encoding, Off, External, Built-in, Lyrics, Turn Off
Screen (exists in Prism), Slideshow, Interval, Effect, None, Dissolve, Wipe, Box, Random, Repeat, Rotate, Photo
info, Resolution, Date, Camera. 10 languages: values, ar, de, es, fr, it, ja, pt, zh-rCN, zh-rTW.

## Decisions (user, 2026-12-15)

1. **Media3 is added now.** Playback runs on Media3/ExoPlayer (hardware MediaCodec decoders via OMX.MS), adding AVI, FLV and image subtitles (PGS/VobSub). WMV/ASF and RM/RMVB stay unsupported and show the play error. The `PlayerEngine` interface stays, and so does the `MediaPlayer` fallback for anything Media3 rejects. Media3 comes in as prebuilt AARs in the Prism tree (exact version pinned, licence file kept).
2. **Music keeps playing** after leaving the Music screen. Play/Pause keys work anywhere, with a small glass card on Home while it plays.
3. **Resume positions are kept across reboots** (last 200 videos). This was the spec's own default; the user didn't object.
4. **Network shares are left out** for now; a later design of their own if wanted.
5. **3D and HDR rows come later**, through Prism's Image screen, after a separate hardware-safe test. They are not part of this build.
