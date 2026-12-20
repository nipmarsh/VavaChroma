# Prism Media Apps (Video, Music, Photos, Files) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prism gets its own Video player, Music player, Photo viewer and Files app. They replace XMVideoPlayer,
MultiMediaPlayer, MLocalMM2, XMMusicPlayer, XMGallery and XMExplorer, which are broken on Android 13. Each one plays
or opens media through Media3 on the hardware decoders and uses Prism's dark glass look.

**Architecture:**
- **Core rules:** plain Java in Prism `core/` with host JUnit tests. They cover file kinds and MIME types, playlist
  scope, resume, loop and shuffle, A-B repeat, time jump, ratio and zoom sizes, the subtitle and LRC parsers, text
  decoding, slideshow, albums, sorting and copy checks.
- **Android side:** activities and services in `org.prism.projector`, all running in the `:media` process.
  - Video, Music and Photos sit behind one `PlayerEngine` interface. It has two engines: `Media3Engine`
    (ExoPlayer 1.6.1, the default) and `PlatformEngine` (`android.media.MediaPlayer`, the fallback).
  - `MusicService` holds a platform `MediaSession`, so music keeps playing after you leave the screen.
- **Order:** Video ships first (urgent), then Music, Photos and Files. VAVA's apps leave the image one stage at a
  time, and each stage waits until its Prism replacement passes its device test.

**Tech Stack:**
- Java: AOSP `android_app` Prism (`platform_apis`, platform certificate, privileged, R8).
- Media3 1.6.1 AARs as Soong `android_library_import` modules.
- JUnit 4.12 through `tools/aosp/test-core.sh`.
- AOSP docker build: `tools/aosp/build-app.sh`, plus `tools/build-and-watch.sh` for images.
- Network ADB, `adb screencap`, the camera (`tools/screen-photo.sh`) and ffmpeg on the Mac for the test media.

**Spec:** `docs/superpowers/specs/2026-12-15-prism-media-apps-design.md` (approved 2026-12-15). Its "Decisions
(user, 2026-12-15)" section binds and wins over the older text above it. Mockups:
`build/prism-media/01..15`. Research: `.superpowers/sdd/release-rewrites/{xmexplorer,video-players,music-gallery}-research.md`.

**Status:** approved spec. Execution: subagent-driven. Paths below starting with `apps/Prism/` mean
`tools/aosp/device/chroma/apps/Prism/`.

## Global Constraints

- **Decisions (binding):**
  1. Media3 is the playback engine, with `MediaPlayer` as the fallback for anything Media3 rejects. WMV/ASF and
     RM/RMVB stay listed and show the play error.
  2. Music keeps playing after you leave its screen. Play/Pause keys work anywhere, and Home shows a glass card
     while music plays.
  3. Resume positions survive reboots (last 200 videos).
  4. No network shares (SMB, DLNA, ISO).
  5. No 3D and no HDR rows, and no picture or 3D/HDR writes of any kind.
- **Media3 pin:** `androidx.media3` **1.6.1**, modules `common`, `container`, `database`, `datasource`, `decoder`,
  `extractor`, `exoplayer`, `exoplayer-hls`, `exoplayer-rtsp`. No `media3-ui`, `media3-session` or `*-ktx`. Why
  this version:
  - It is the first release with VobSub (1.6.0, "Add support for VobSub subtitles").
  - Its minSdk is 21, which is under A13's 33, and its compileSdk is 35.
  - Its sources are pure Java. The only Kotlin is `androidx.annotation-experimental`, which comes from the tree's
    prebuilts together with the tree's `kotlin-stdlib` (external/kotlinc).
  - Guava `33.3.1-android` and `failureaccess 1.0.2` are bundled as `prism-guava`, because the tree's `guava` is
    older than the AARs were built against.
- **Process:** every media activity, `MusicService`, `FileCopyService` and `OpenAppoActivity` declares
  `android:process=":media"`. Nothing in `:media` touches `HardwareGuard`, `EventClient` or the SMC AIDL
  (`ImportRule` in `tools/tests/test_smc_interface.py` must still pass).
- **Forbidden calls** (the reviewer greps for them; any hit fails the review):
  - `MMediaPlayer`, `MtkTvConfig`, `MtkTvAVModeBase`, `MtkTvUtil`;
  - `QuickSetting`, `TVService`;
  - any `Settings.Global` write except `gf_screen_saver`;
  - any `/mnt/media_rw` path.
- **Look:**
  - Use Prism's `Ui` and `HomeUi` constants, Inter, and the mockups `build/prism-media/01..15`.
  - Full pages (Files, Music, albums) use the near-black page with the glow (`HomeUi`).
  - Anything drawn over a picture is darker glass: blurred where `Ui.blurAvailable`, otherwise about 60 % black.
  - Focus is the white 3 px ring with the 1.06 scale-up.
  - Chip colours: folder `#3D8BFF`, video `#FF5A5F`, image `#FFB340`, audio `#A66CFF`, documents `#3A3A44`,
    APK `#4CD97B`.
  - No Dolby or DTS logo artwork, no VAVA branding, and no `appo` or `xming` text shown to the user.
- **Texts:**
  - Only VAVA's texts plus the spec's "New texts" list, in all 10 folders: values, ar, de, es, fr, it, ja, pt,
    zh-rCN, zh-rTW. All of them go in `res/values*/strings_media.xml` (Task 4).
  - No invented hint or key-help text. The only hints are VAVA's: "Press Menu button to manage" (Files, Video,
    Photos) and "Hold left/right button to fast forward/backward" (Video, at most 3 times per boot).
  - Never mention eShare or WPS by name.
- **Storage writes** go through `/storage/...` paths (`java.io.File`), then `MediaScannerConnection.scanFile` on
  each changed path. Every delete asks first. The `Android` folder at the root of internal storage can never be
  deleted.
- **Device test rules** (copied from the project rules; every device step follows them):
  - Run adb inline as `bash -c '. tools/config.sh; A="$ADB -s $CHROMA_SERIAL"; …'`. Never source config.sh inside a
    helper script that loses `CHROMA_SERIAL`.
  - Check the screen with `adb exec-out screencap -p` first. Use the camera (`tools/screen-photo.sh OUT.jpg`) only
    when the screencap is black: a protected video layer, a dark screen, or boot.
  - No system partition writes over the network (no `remount`, no pushes into `/system`). Prism updates go
    through `adb install -r`. Images are installed by the user from a USB stick, holding the power button.
  - Every job over 10 s runs in a Terminal tab (`run_in_terminal`) with a one-line `\r\033[K` progress bar
    (percent, plus amount when known, re-reading `tput cols`), never as a hidden background task. This covers
    builds, test-core, downloads, media generation, pushes and image builds.
  - One docker job at a time: test-core, build-app and image builds never overlap.
  - Every device test ends with LiveTV on top, playing HDMI 1
    (`am start -n com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity`, with general_last_channel as it was
    found). An EXIT trap does the same if the test stops early.
  - No picture, 3D or HDR writes, and no Image Reset. Image mode and Audio mode are opened and left with Back
    only.
  - Hardware safety: any playback over 5 minutes runs with `python3 tools/watch-fans.py` in its own tab. Stop if
    the fans race or temperatures stop arriving.
  - Test media stays on the projector until every test in this plan is done.
- **Build and install for device tests:** in a Terminal tab,
  `bash tools/aosp/build-app.sh --no-install Prism`, then the controller's `install-apps.sh` in the scratchpad.
  Expected: `APP DONE`, then `Success`.
- **Commits** happen only when the user asks. "Commit" steps below are skipped unless the user says so.

## Review Focus

1. **Every song in a list fails to open.** The player skips through the list once, shows "The song couldn't be
   played.", then stops. It must not loop forever. Pinned by `MusicQueueTest.allFailedStopsAfterOneRound`
   (Task 10).
2. **A live stream with no duration (HLS live, rtsp).** No resume position is saved, A-B is refused, the seek bar
   is hidden, and there is no crash. Pinned by `ResumeBookTest.unknownDurationNotSaved` and
   `AbRepeatTest.unknownDurationRefused` (Task 3). On the device: the Task 9 http/HLS step.
3. **File names with `# % ? spaces é 中文`** open from Files in every player, in WPS and in the installer.
   (FileProvider URIs are encoded; `file://` paths are decoded.) Pinned by the Files device step `odd names`
   (Task 22), using kit file `Été #1 100% 中文.mp4`.
4. **Subtitles and lyrics in a legacy code page** (GBK, CP1252, CP1256). Not mojibake when Encoding is Auto.
   Pinned by `TextDecodeTest` (Task 3) for BOM and UTF-8 detection with the fallback charset given. The device
   steps use the kit's GBK `.srt` and CP1252 `.lrc` (Tasks 9 and 14).
5. **The USB stick is pulled while one of its files plays or copies.** The play error shows once and the player
   closes. A copy stops with VAVA's read/write error. Files closes that stick's browser. `:media` must not
   crash-loop. Pinned by the device steps `stick pulled` (Tasks 9 and 22).

---

## Phase 0: groundwork

### Task 1: Media3 1.6.1 as Soong prebuilts

**Files:**
- Create: `tools/aosp/fetch-media3.sh`, which downloads into `apps/Prism/libs/media3/` and verifies the files.
- Create: `apps/Prism/libs/media3/Android.bp`, `LICENSE` (Apache-2.0 text from github.com/androidx/media),
  `METADATA` (version, URLs, date), `SHA256SUMS`, plus the downloaded `.aar` and `.jar` files.
- Modify: `apps/Prism/Android.bp` (add the Media3 modules to Prism's `static_libs`, and
  `optimize.proguard_flags_files` += `proguard-media3.flags`).
- Create: `apps/Prism/proguard-media3.flags`.

**Interfaces:**
- Produces these Soong modules:
  - `prism-media3-common`, `-container`, `-database`, `-datasource`, `-decoder`, `-extractor`, `-exoplayer`,
    `-exoplayer-hls`, `-exoplayer-rtsp` (`android_library_import`);
  - `prism-guava` (`java_import`: guava-33.3.1-android.jar and failureaccess-1.0.2.jar);
  - license `prism-media3-license`.
- After this task, Prism can `import androidx.media3.exoplayer.ExoPlayer`.

- [ ] **Step 1: Check what the tree provides** (one docker job, read-only). Grep
  `prebuilts/sdk/current/androidx/Android.bp` and `external/kotlinc/Android.bp` in the volume for these modules:
  `androidx.annotation_annotation`, `androidx.annotation_annotation-experimental`, `androidx.core_core`,
  `androidx.collection_collection`, `androidx.exifinterface_exifinterface` and `kotlin-stdlib`. Note each one's
  version.
  - Expected: all six exist. If one is missing, add its POM version (core 1.8.0, collection 1.2.0, exifinterface
    1.3.6, annotation 1.6.0) to the download list as `prism-androidx-<name>`. Use exactly those versions: they are
    Java builds, and newer ones are Kotlin.
- [ ] **Step 2: Ask the user before downloading.** State the source (`dl.google.com/android/maven2`, and
  `repo1.maven.org` for guava and failureaccess), the 11+ file names, and the size (about 6 MB in all). Wait for a
  yes.
- [ ] **Step 3: Write `fetch-media3.sh`.**
  - It keeps a fixed list of URLs and uses curl with a one-line bar: files done, MB, `tput cols`.
  - First run: it writes `SHA256SUMS` and, where Maven serves a `.sha1`, compares it.
  - Later runs: it verifies against `SHA256SUMS` and exits non-zero on a mismatch.
  - Run it in a Terminal tab. Expected: `MEDIA3 FETCH DONE`.
- [ ] **Step 4: Check the files.** In each AAR, `unzip -p X.aar classes.jar | unzip -l /dev/stdin | grep -c
  kotlin/Metadata` must give 0. `javap -v` on one class per AAR must show a major version ≤ 55. If either check
  fails, stop and report.
- [ ] **Step 5: Write `libs/media3/Android.bp`.** Add the `license` module and `default_applicable_licenses`.
  Give each AAR its `static_libs` from its POM, mapped to the `prism-*` modules or the tree modules from Step 1.
  Add Media3 to Prism. Start `proguard-media3.flags` empty (the AARs' own `proguard.txt` rules are exported).
- [ ] **Step 6: Build Prism with Media3 linked.** Add one throwaway use: `Log.i("Prism", "media3 " +
  androidx.media3.common.MediaLibraryInfo.VERSION)` in `MainActivity.onCreate`, then build.
  - Expected: `APP DONE`.
  - If R8 reports missing classes, add one `-dontwarn` per named class from the log. No wildcards, and no
    `-ignorewarnings`.
  - Record the APK size before and after (expected growth under 3 MB).
- [ ] **Step 7: Install and run on the device.** Start `MainActivity`. Expected logcat: `media3 1.6.1`, with no
  `VerifyError` and no `FATAL`. Remove the throwaway log line. End on LiveTV HDMI 1.
- [ ] **Step 8: Commit** (only if asked): `libs/media3/`, `fetch-media3.sh`, `Android.bp`,
  `proguard-media3.flags`. Message: "Prism: Media3 1.6.1 prebuilts".

### Task 2: Test media kit

**Files:**
- Create: `tools/media-kit/make-test-media.sh`, which writes the kit to `$CHROMA_DATA/test-media/` (not in git).
- Create: `tools/media-kit/push-test-media.sh`, which pushes to `/sdcard/Movies`, `/sdcard/Music`,
  `/sdcard/Pictures`, and to a USB volume only when one is mounted.
- Create: `tools/media-kit/README.txt`, which lists each file and the result it should give.

**Interfaces:** Produces the file names below. Device tests refer to them by name.

- [ ] **Step 1: Get ffmpeg.** `command -v ffmpeg` (on 2026-12-15 it is not installed on the Mac). If it is
  missing, ask the user to allow `brew install ffmpeg` (Homebrew bottle, about 80 MB with its libraries). If they
  say no, make only what macOS can make: `avconvert` for H.264/HEVC MP4 and AAC M4A, `afconvert` for WAV and
  AAC, `sips` for JPEG, PNG and HEIC. List the files that were skipped.
- [ ] **Step 2: Write `make-test-media.sh`.** It runs in a Terminal tab with a bar (files done / total). Each clip
  is 60 s of `testsrc2` with a `sine` tone and burnt-in time, so the camera can read the position. Files:
  - **Video:**
    - `h264-1080p.mp4`
    - `hevc-4k.mkv`
    - `hevc-hdr10-4k.mkv` (libx265 with HDR10 metadata)
    - `vp9.webm`
    - `mpeg2.ts`
    - `mpeg2.vob`
    - `mpeg4.avi`
    - `flv1.flv`
    - `wmv2.wmv`
    - `two-tracks.mkv`: H.264 with audio AC3 5.1 "eng" and AAC "fra", plus subtitles SRT "eng" and ASS "fra"
    - `pgs.mkv`: from the PGS sample, if the user has one; otherwise skipped
    - `vobsub.mkv`: ffmpeg `dvdsub` encoder from the SRT
    - `Été #1 100% 中文.mp4`
    - `h264-1080p.srt` (UTF-8), `h264-1080p.ass`, `h264-1080p.smi`, `h264-1080p.sub` (MicroDVD), and
      `gbk.srt` (GBK, Chinese text) next to `gbk.mp4`
    - `hls/` (index.m3u8 and segments, for the http test served from the Mac by `python3 -m http.server`)
  - **Audio:** `tags-cover.mp3` (ID3 title/artist/album and an embedded JPEG), `song.flac`, `song.ogg`,
    `song.opus`, `song.m4a`, `song.wav` with `song.lrc` (CP1252, `[offset:]`, multi-stamp lines), `ac3.ac3`,
    and `broken.mp3` (random bytes).
  - **Photos:** `exif-rot90.jpg` (EXIF Orientation 6 and a camera model), `plain.png`, `anim.gif`, `photo.webp`,
    `photo.heic`, `big-6000x4000.jpg`, plus a folder `album2/` with 5 JPEGs.
  - **Docs:** `doc.pdf` and `doc.docx` (tiny, generated with `textutil -convert docx`; the PDF via
    `cupsfilter` from the same text), and `app.apk` (copy of
    `~/chroma-work/ProjectivyInputs.apk`).
  - Dolby Vision cannot be generated with ffmpeg. The test uses a user-supplied DV MP4 if one is given;
    otherwise it is listed as "not tested".
- [ ] **Step 3: Write `push-test-media.sh`.** It runs in a Terminal tab with a bar (MB pushed / total) and works
  as follows:
  1. Lists `/storage` and finds a USB volume with `sm list-volumes public`. It pushes to USB only if a volume is
     mounted, and prints `USB: none` otherwise.
  2. Pushes into the three folders.
  3. Runs `content call --uri content://media/external/file --method scan_volume` (or `am broadcast` for each file).
  4. Prints the counts from MediaStore with `content query --uri content://media/external/video/media --projection
     _id` (and the same for audio and images).
- [ ] **Step 4: Run both** in Terminal tabs. Expected: `MEDIA KIT DONE` and `PUSH DONE`, with the counts equal to
  the files pushed.

### Task 3: Core playback rules

**Files:**
- Create in `apps/Prism/core/org/prism/projector/core/`: `MediaKinds.java`, `PlayScope.java`, `ResumeBook.java`,
  `LoopMode.java`, `AbRepeat.java`, `TimeJump.java`, `VideoFit.java`, `MediaTrack.java`, `TextDecode.java`,
  `Subtitles.java`, `SubtitleCue.java`, `EngineChoice.java`.
- Tests: the same names with `Test` in `apps/Prism/tests/org/prism/projector/core/`.

**Interfaces (Produces):**
- **`MediaKinds`:**
  - `enum Kind { FOLDER, VIDEO, AUDIO, IMAGE, DOCUMENT, APK, OTHER }`.
  - `static Kind of(String fileName)` works by last extension, case-insensitive. It uses VAVA's lists
    (xmexplorer-research.md §"File-type detection", video list in video-players-research.md §2.3) plus webp,
    heic, heif, opus, m4b and weba.
  - `static String mime(String fileName)` gives standard MIME types, with OOXML for docx, xlsx and pptx, and
    `application/vnd.android.package-archive` for apk.
  - `static Kind ofType(String mimeType)` maps `appo/video/*` and `video/*` to VIDEO, `appo/audio/*`, `audio/*`
    and the four `application/` audio types to AUDIO, `appo/image/*` and `image/*` to IMAGE, and
    `text/texmacs` to VIDEO.
  - `static boolean hidden(String name)` is true for names starting with ".".
- **`PlayScope`:**
  - `static final String EXTRA = "org.prism.projector.extra.SCOPE"`.
  - Factories: `static PlayScope folder(String absDir)`, `static PlayScope category(String volumeRoot, Kind
    kind)`, `static PlayScope single()`.
  - `String encode()` and `static PlayScope decode(String)`. A null or malformed string gives `single()`.
  - `static List<String> order(List<String> paths, Kind kind)` filters by kind and sorts by file name A–Z,
    case-insensitive (VAVA: `_display_name ASC`).
  - `static int indexOf(List<String> ordered, String path)`.
- **`ResumeBook`:**
  - Constants `MIN_MS = 2000`, `MAX = 200`, `END_MARGIN_MS = 10000`.
  - `void put(String key, long posMs, long durationMs)`. It ignores `posMs < MIN_MS` and `durationMs <= 0`. It
    removes the key when `posMs >= durationMs - END_MARGIN_MS`. Otherwise it stores the position as the newest
    entry and drops the oldest past `MAX`.
  - Also: `long get(String key)` (0 = none), `void remove(String key)`, `String save()` and `static ResumeBook
    load(String)`. A corrupt string gives an empty book.
- **`LoopMode`:**
  - `enum LoopMode { ONCE, ONE, ALL, SHUFFLE }`.
  - `static int afterCompletion(LoopMode m, int index, int size, java.util.Random r)` returns -1 to stop.
    - ONCE: index+1, or -1 after the last item.
    - ONE: index.
    - ALL: (index+1) % size.
    - SHUFFLE: `r.nextInt(size)`.
  - `static int next(int index, int size)` and `static int previous(int index, int size)` wrap, for the user's
    Next and Previous in every mode.
  - The ONCE rule is checked against XMVideoPlayer's completion handler (`build/vsmali/XMVideoPlayer`,
    `VideoDisplayView` completion listener). If VAVA differs, VAVA's behaviour wins: change the rule and its
    test, and note it in the report.
- **`AbRepeat`:**
  - States `enum State { OFF, A_SET, ON }`.
  - `State press(long posMs, long durationMs)` goes OFF→A_SET→ON→OFF. B is accepted only when `pos >= a + 1000`;
    otherwise it stays A_SET. It is refused (stays OFF) when `durationMs <= 0`.
  - `long seekTarget(long posMs)` returns `a` when ON and `pos >= b`, else -1.
- **`TimeJump`:** `static long toMs(int h, int m, int s)` and `static long clamp(long ms, long durationMs)`. The
  result is in 0..max(0, duration-1000).
- **`VideoFit`:**
  - `enum Ratio { ADAPTIVE, FULL, R4_3, R16_9, OVERSCAN }`.
  - `static int[] size(Ratio r, int zoom, int videoW, int videoH, float pixelRatio, int screenW, int screenH)`
    returns `{w, h}`, centred by the caller.
- **`MediaTrack`:**
  - `MediaTrack(int id, String language, String mime, int channels, boolean selected)`.
  - `String codecLabel()` gives AC3, E-AC3, AC4, DTS, DTS-HD, TrueHD, AAC, MP3, FLAC, Opus or Vorbis, else the
    MIME subtype in upper case.
  - `String channelsLabel()` gives "2.0", "5.1" or "7.1", else "N ch".
  - `static String chip(String mime, int channels)` gives, for example, "AC3 5.1".
- **`TextDecode`:** `static String decode(byte[] b, String fallbackCharset)`.
  - A UTF-8, UTF-16LE or UTF-16BE BOM wins.
  - Otherwise, strictly valid UTF-8 (CharsetDecoder REPORT) gives UTF-8.
  - Otherwise the fallback is used. On the device the fallback comes from ICU `CharsetDetector`; with Encoding
    set by the user, it is the user's charset.
- **`SubtitleCue` and `Subtitles`:**
  - `SubtitleCue(long startMs, long endMs, String text)`.
  - `static List<SubtitleCue> parse(String text, String ext, float fps)` for srt, ass, ssa, smi and sub. ASS/SSA
    override tags `{\…}` are stripped and `\N` becomes a newline. MicroDVD uses `fps`, or the `{1}{1}N` first line.
  - `static String at(List<SubtitleCue> cues, long posMs, long delayMs)` returns "" when no cue covers the time.
- **`EngineChoice`:**
  - `enum Engine { MEDIA3, PLATFORM }` and `static Engine first()`, which is MEDIA3.
  - `static Engine fallback(Engine failed, int media3ErrorCode)` returns PLATFORM only when `failed == MEDIA3` and
    the code is one of 3001, 3003, 4001, 4003, 4004 or 4005. These are Media3 `PlaybackException` codes, kept here
    as constants with their Media3 names. Otherwise it returns null.

- [ ] **Step 1: Write the failing tests.** Assertions, exactly:
  - `MediaKindsTest`:
    - `of("A.MKV")` is VIDEO.
    - `of("x.rmvb")` is VIDEO.
    - `of("x.heic")` is IMAGE.
    - `of("x.opus")` is AUDIO.
    - `of("x.docx")` is DOCUMENT.
    - `of("x.apk")` is APK.
    - `of("noext")` is OTHER.
    - `mime("a.docx")` is `application/vnd.openxmlformats-officedocument.wordprocessingml.document`.
    - `ofType("appo/video/*")` is VIDEO.
    - `ofType("appo/image/tiff")` is IMAGE.
    - `ofType("application/x-flac")` is AUDIO.
    - `hidden(".thumbs")` is true.
  - `PlayScopeTest`:
    - `decode(folder("/storage/1234-ABCD/Films").encode())` round-trips.
    - `decode("garbage")` is single.
    - `order` on `["b.mp4","A.mkv","c.mp3","a2.MP4"]` with VIDEO gives `["A.mkv","a2.MP4","b.mp4"]`.
    - `indexOf` of a missing path is -1.
  - `ResumeBookTest`:
    - `put(k,1999,60000)` gives `get(k) == 0`.
    - `put(k,30000,60000)` gives 30000.
    - `put(k,55000,60000)` removes the key.
    - `unknownDurationNotSaved`: `put(k,30000,0)` gives 0.
    - 201 puts keep the newest 200, and the first key is gone.
    - `save`/`load` round-trips a path with `|`, `=`, newline and 中文.
    - `load("%%%")` is empty.
  - `LoopModeTest`:
    - ONCE at the last item gives -1.
    - ONE gives the same index.
    - ALL at the last item gives 0.
    - SHUFFLE with `new Random(1)` gives a value in range.
    - `previous(0,5)` is 4.
  - `AbRepeatTest`:
    - press, press at +500 stays A_SET.
    - press at +1500 gives ON.
    - `seekTarget(b)` is a.
    - press again gives OFF.
    - `unknownDurationRefused`: `press(0, 0)` stays OFF.
  - `TimeJumpTest`:
    - `toMs(1,2,3)` is 3723000.
    - `clamp(9e6, 60000)` is 59000.
    - `clamp(-5, 60000)` is 0.
  - `VideoFitTest` (screen 1920x1080, video 1920x800, pixelRatio 1):
    - ADAPTIVE zoom 1 gives 1920x800.
    - FULL gives 1920x1080.
    - R4_3 gives 1440x1080.
    - R16_9 gives 1920x1080.
    - OVERSCAN gives 2016x1134.
    - ADAPTIVE zoom 2 gives 3840x1600.
    - A 720x576 video with pixelRatio 16/15 gives ADAPTIVE 1440x1080.
  - `MediaTrackTest`:
    - `chip("audio/ac3",6)` is "AC3 5.1".
    - `chip("audio/vnd.dts.hd",8)` is "DTS-HD 7.1".
    - `chip("audio/mp4a-latm",2)` is "AAC 2.0".
  - `TextDecodeTest`:
    - A UTF-8 BOM gives the text without the BOM.
    - A UTF-16LE BOM decodes.
    - "Été" as UTF-8 bytes with fallback windows-1252 gives "Été".
    - "Été" as windows-1252 bytes with fallback windows-1252 gives "Été".
    - "中文" as GBK bytes with fallback GBK gives "中文".
  - `SubtitlesTest`:
    - SRT with 2 cues: `at(…, 1500, 0)` is the first cue's text.
    - With delay 1000: `at(…, 2500, 1000)` is the first cue's text.
    - ASS `Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\i1}Hi\NThere` gives "Hi\nThere".
    - SAMI `<SYNC Start=1000><P>Hi` gives a cue at 1000 ms.
    - MicroDVD `{25}{50}Hi` at fps 25 gives 1000–2000 ms.
    - An empty file gives an empty list.
  - `EngineChoiceTest`:
    - `fallback(MEDIA3, 3003)` is PLATFORM.
    - `fallback(PLATFORM, 3003)` is null.
    - `fallback(MEDIA3, 2001)` (network) is null.
- [ ] **Step 2: Run the tests to see them fail.** `bash tools/aosp/test-core.sh` in a Terminal tab. Expected:
  COMPILE FAILED (the classes are missing).
- [ ] **Step 3: Implement the twelve classes** with the signatures above. Use no Android imports (the library
  is `core_current`).
- [ ] **Step 4: Run the tests to see them pass.** Expected: `CORE TESTS DONE`.
- [ ] **Step 5: Commit** (only if asked). Message: "Prism media: core playback rules".

### Task 4: Media texts in 10 languages

**Files:**
- Create: `apps/Prism/res/values/strings_media.xml` and the same file in the 9 language folders.

**Interfaces (Produces):** string ids with the prefix `media_`. Later tasks use only these ids:
- **Shared:**
  - `media_menu_hint` "Press Menu button to manage";
  - `media_play_error` "Play error! Please try again.";
  - `media_image_mode` and `media_audio_mode` (reuse Prism's existing Image mode and Audio mode terms);
  - `media_loop_mode`, `media_repeat_once`, `media_repeat_current`, `media_repeat_all`;
  - `media_off`, `media_zoom`, `media_speed`, `media_info_name`, `media_info_resolution`, `media_info_size`,
    `media_info_duration`, `media_info_date`, `media_info_camera`.
- **Video:**
  - `media_seek_hint` "Hold left/right button to fast forward/backward";
  - `media_resume_until` "Last time it played until %1$s" and `media_resume_ok` "press OK to play it again";
  - `media_video_ratio`, `media_ratio_adaptive`, `media_ratio_full`, `media_ratio_overscan`;
  - `media_subtitle`, `media_sound_track`, `media_no_subtitle`, `media_no_audio_track`;
  - `media_sub_size`, `media_sub_colour`, `media_sub_position`, `media_sub_delay`, `media_sub_encoding`;
  - `media_external`, `media_built_in`, `media_ab_repeat`, `media_jump_time`, `media_video_info`.
- **Music:**
  - `media_music` "Music";
  - `media_song_failed` "The song couldn't be played.";
  - `media_shuffle_all`, `media_repeat_all_notif`, `media_repeat_current_notif`, `media_shuffle_on_notif`;
  - `media_unknown_artist`, `media_unknown_album`, `media_audio_details`, `media_lyrics`;
  - `media_turn_off_screen` (Prism's existing text), `media_empty_playlist`.
- **Photos:**
  - `media_set_screensaver`, `media_screensaver_ok`, `media_screensaver_failed`;
  - `media_first_image`, `media_last_image`;
  - `media_slideshow`, `media_interval`, `media_effect`, `media_effect_none`, `media_effect_dissolve`,
    `media_effect_wipe`, `media_effect_box`, `media_effect_random`;
  - `media_repeat`, `media_rotate`, `media_photo_info`, `media_seconds` "%1$d s".
- **Files:**
  - `media_local_storage`, `media_available`, `media_all`, `media_video`, `media_image`, `media_audio`;
  - `media_sort_by`, `media_sort_name`, `media_sort_date`, `media_sort_size`, `media_sort_type`;
  - `media_copy`, `media_cut`, `media_paste`, `media_delete`, `media_cancel`;
  - `media_delete_file` "Are you sure to delete this file?" and `media_delete_folder` "Delete this folder and
    everything in it?";
  - `media_deleting`, `media_delete_failed`;
  - `media_copy_source`, `media_copy_target`, `media_stop_copy`, `media_replace`, `media_skip`, `media_always`;
  - VAVA's copy error texts (`media_err_full`, `media_err_read`, `media_err_write`, `media_err_same`,
    `media_err_inside`), `media_empty` (the empty-folder text) and the category empty texts.

English comes from VAVA's APK resources (`aapt2 dump resources` on `apps/../prebuilt/vava9/XM*.apk`), with
VAVA's mistakes fixed. The spec's "New texts" are translated fresh. Translations reuse VAVA's own where a locale
has them. Arabic uses Arabic-Indic digits only where Prism already does.

- [ ] **Step 1: Write the 10 files.**
- [ ] **Step 2: Check them.** Run `xmllint --noout` on all 10 files. A one-line script compares the key sets. Expected:
  no output, and every file has the same keys as `values`. `grep -il "eshare\|wps\|vava\|xming\|appo"` on the 10
  files gives nothing.

## Phase 1: Video (urgent)

### Task 5: PlayerEngine with Media3 and MediaPlayer engines

**Files:**
- Create in `apps/Prism/src/org/prism/projector/`: `PlayerEngine.java`, `Media3Engine.java`,
  `PlatformEngine.java`, `EngineHost.java`.

**Interfaces:**
- Consumes: `EngineChoice`, `MediaTrack`, `SubtitleCue` (Task 3) and the Media3 modules (Task 1).
- Produces:
  ```java
  interface PlayerEngine {
    interface Listener {
      void onPrepared(long durationMs);          // <= 0: live / unknown
      void onPlaying(boolean playing);
      void onCompleted();
      void onError(int media3Code, String detail); // PlatformEngine maps MediaPlayer errors to 3003 / 4001 / 2001
      void onVideoSize(int w, int h, float pixelRatio);
      void onTracksChanged();
      void onCues(CharSequence text, android.graphics.Bitmap image, android.graphics.RectF imageBox); // built-in only
      void onDecoder(String videoDecoder, String audioDecoder); // logged as "media decoder video=… audio=…"
    }
    void setListener(Listener l);
    void setSurface(android.view.SurfaceHolder holder); // null for audio
    void open(android.net.Uri uri, long startMs);
    void play(); void pause(); void release();
    void seek(long ms); long position(); long duration(); boolean playing();
    void setSpeed(float speed);                          // 0.5 .. 2.0
    java.util.List<MediaTrack> audioTracks(); java.util.List<MediaTrack> textTracks();
    void selectAudio(int id); void selectText(int id);   // -1 = text off
    int audioSessionId();
    String videoFormat();                                // e.g. "HEVC 3840x2160 HDR10" or "" (Video info)
  }
  ```
- `EngineHost`: `static PlayerEngine create(Context c, EngineChoice.Engine e)` and `PlayerEngine
  openWithFallback(...)`. The host owns the retry. When `EngineChoice.fallback` returns PLATFORM it releases the
  Media3 engine, opens the same URI on PlatformEngine at the same start position, and logs `media engine fallback
  code=N`. A second error goes to the caller once.
- **Media3Engine:**
  - `ExoPlayer.Builder` with a `DefaultRenderersFactory` whose extension renderer mode is OFF and decoder
    fallback is on.
  - A `DefaultMediaSourceFactory`, with `DefaultExtractorsFactory.setConstantBitrateSeekingEnabled(true)` (for AVI
    and FLV seeking).
  - Text output goes to the listener.
  - Track selection works through `TrackSelectionOverride`.
- **PlatformEngine:** `MediaPlayer` with `getTrackInfo`, `selectTrack`, `setPlaybackParams` and `seekTo(ms,
  SEEK_CLOSEST)`.

- [ ] **Step 1: Implement the four classes.** Both engines run on the caller's main looper.
- [ ] **Step 2: Build.** Expected: `APP DONE` with no new R8 warnings. There is no device step here; Task 6
  exercises the engines.

### Task 6: VideoPlayerActivity (playback, control bar, resume, playlist strip)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/VideoPlayerActivity.java`, `MediaUi.java` (glass bar, strip cards,
  resume card, toast and chip builders shared by every media screen), `PlaylistLoader.java` (scope to ordered
  path list, using MediaStore or folder listing, on a worker thread), `SubtitleOverlay.java` (text view plus
  image view over the surface).
- Modify: `apps/Prism/AndroidManifest.xml` (activity and permissions); `etc/default-permissions-prism.xml`
  (`READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO`, `RECORD_AUDIO`).

**Interfaces:**
- Consumes: Task 3 (`PlayScope`, `ResumeBook`, `LoopMode`, `MediaKinds`, `MediaTrack.chip`), Task 4 strings and
  Task 5 `EngineHost`.
- Produces:
  - `org.prism.projector/.VideoPlayerActivity`: exported, `singleTask`, `:media`, theme `Home`, landscape,
    `configChanges` as VAVA (`0x5f3`), no LAUNCHER.
  - VIEW+DEFAULT filters, exactly as in the spec table, **without** the `appo/*` types (those go to Task 8's
    `OpenAppoActivity`): `content` and `file` with `video/*` and `text/texmacs`; `http`, `https` and `rtsp`
    (+BROWSABLE, + action `tv.intent.action.external.SCHEME_PLAY`) with `video/mp4`, `video/3gp`, `video/3gpp`,
    `video/3gpp2`, `video/flv`, `video/x-flv`, `application/x-mpegurl` and `application/vnd.apple.mpegurl`.
  - Intent extra `PlayScope.EXTRA`. Without it, the scope is the file's folder (`file://`), the MediaStore volume
    and VIDEO (`content://media/...`), or `single` (other content and http).
  - Prefs file `media` in `:media`: key `resume` (`ResumeBook.save()`), plus `video_ratio`, `video_loop` and
    `seek_hint_count`. `seek_hint_count` is paired with `seek_hint_boot` = `Settings.Global.BOOT_COUNT` and resets
    when the boot count changes.

- [ ] **Step 1: Screen and playback.**
  - A full-screen `SurfaceView` (never a `TextureView`) with `FLAG_KEEP_SCREEN_ON`.
  - Audio focus `AUDIOFOCUS_GAIN` on start and abandoned on stop. Leaving the screen (`onStop`) pauses and saves
    the resume position.
  - Receivers for `intent.action.hdmichannel` and `ACTION_SHUTDOWN` save the position and call `finish()`.
  - `onNewIntent` saves the position and opens the new file.
- [ ] **Step 2: Control bar** (mockup 06):
  - The top shows the title and `media_menu_hint`. The bottom shows play/pause, the position, the seek bar, the
    duration and the audio chip (`MediaTrack.chip` of the selected audio track).
  - The bar hides after 5000 ms, and every key refreshes the timer.
  - When `duration <= 0`, the seek bar and duration are hidden.
- [ ] **Step 3: Keys.**
  - Left and Right scrub as VAVA does: if the target lands within 5000 ms of the position, the result is ±5000
    ms, clamped.
  - `media_seek_hint` shows at most 3 times per boot.
  - Rewind and FF (89/90) move ±10000 ms and repeat while held. Seeks are coalesced: only the last target is sent
    after 150 ms with no key.
  - OK toggles play/pause. Play/Pause/Stop (85/126/127/86) work. Next and Previous (87/88) move through the
    playlist.
  - Down opens the strip (mockup 09): cards for the playlist with thumbnails (`ThumbnailUtils.createVideoThumbnail`
    on a worker, kept in an LruCache of 40). Up closes it. The ends shake. OK plays the chosen card.
  - Back closes the strip, the menu or the bar, then leaves.
- [ ] **Step 4: Resume** (mockup 10). When `ResumeBook.get(key) >= 2000`, playback starts at that position and the
  resume card shows `media_resume_until` (hh:mm:ss) and `media_resume_ok` for 3500 ms. OK during the card starts
  again from 0.
  - On stop, `put(key, pos, duration)` is called, then the book is saved.
  - On completion the key is removed and `LoopMode.afterCompletion` picks the next file. -1 means `finish()`.
- [ ] **Step 5: Errors.** The second engine error (after the fallback) shows `media_play_error` once per file in
  a glass card with OK. OK goes to the next file when the list has one, else `finish()`.
- [ ] **Step 6: Build, install, and smoke test** on the device with the kit:
  - `am start -a android.intent.action.VIEW -t video/mp4 -d file:///sdcard/Movies/h264-1080p.mp4
    -n org.prism.projector/.VideoPlayerActivity`.
  - The camera shows a picture (the video layer is black in screencap).
  - The log has `media decoder video=OMX.MS…`.
  - Then Back.
  - Expected: the audio is heard (ask the user only if the camera cannot tell), there is no `FATAL`, and the
    screencap shows the bar over a black surface. End on LiveTV HDMI 1.

### Task 7: Video menu (all rows)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/VideoMenu.java` (right glass panel, two levels, mockups 07, 08, 11),
  and `JumpTimeCard.java` (digit-group editor like `NetworkAddressActivity`'s).
- Modify: `VideoPlayerActivity.java` (Menu key, INFO 165, CAPTIONS 175).

**Interfaces:**
- Consumes: `VideoFit`, `AbRepeat`, `TimeJump`, `Subtitles`, `TextDecode`, `MediaTrack` (Task 3); engine (Task 5);
  `SubtitleOverlay` (Task 6).
- Produces prefs keys `sub_size` (S/M/L = 36/48/60 px), `sub_colour` (white, yellow), `sub_position` (0..10 steps
  of 20 px above the bottom margin of 60), `sub_delay_ms` (-10000..10000 in steps of 250), `sub_encoding` ("auto" |
  charset name from a fixed list: UTF-8, GBK, Big5, Shift_JIS, windows-1252, windows-1256, ISO-8859-1), and
  `video_speed`.

- [ ] **Step 1: Rows, in this order:**
  1. **Image mode** starts `.ImageActivity` (its own `:image` process). Back returns to the film.
  2. **Audio mode** starts `.AudioOptionsActivity`.
  3. **Video ratio** sets Adaptive, Full screen, 4:3, 16:9 or Overscan. `VideoFit.size` is applied to the
     `SurfaceView`'s LayoutParams and saved.
  4. **Zoom** 1x, 2x or 4x, applied the same way (not saved).
  5. **Select Subtitle:** Off, then external files, then built-in tracks; `media_no_subtitle` when there are none.
     - External files are found as same-name `.srt .ass .ssa .smi .sub` in the folder (`file://` and Files scope
       only).
     - They are read as bytes and decoded with `TextDecode.decode`. With Encoding on Auto, the fallback comes from
       `android.icu.text.CharsetDetector`; otherwise the fallback is the chosen charset.
     - They are parsed with `Subtitles.parse` (fps from the video track, else 23.976) and drawn by a 100 ms
       ticker into `SubtitleOverlay`.
     - Built-in tracks come through `onCues`, image cues included (PGS/VobSub).
     - The appearance rows (Size, Colour, Position, Delay, Encoding) sit under the list and change the overlay live.
  6. **Select Sound Track:** "language · chip" per `MediaTrack`, or `media_no_audio_track`.
  7. **Speed:** 0.5, 0.75, 1, 1.25, 1.5 and 2 (`setSpeed`).
  8. **Loop mode:** Repeat once, Repeat current or Repeat all.
  9. **A-B repeat:** each OK calls `AbRepeat.press`. A chip on the bar reads "A" or "A-B". The 250 ms ticker
     seeks to `seekTarget` when it is ≥ 0.
  10. **Jump to time:** a `JumpTimeCard` with hh:mm:ss digit groups; OK calls `seek(TimeJump.clamp(...))`.
  11. **Video info** (mockup 11): name, resolution, size, duration, `videoFormat()` and the audio chip.
  - INFO opens Video info. CAPTIONS cycles Off → each subtitle in turn.
- [ ] **Step 2: Build and install. Check each row on the device** with `two-tracks.mkv` and `h264-1080p.mp4` plus
  its 4 external files:
  - Screencap each panel. The panels are on a normal layer even when the film is protected.
  - Log a line for each choice (`media menu ROW VALUE`).
  - The camera confirms that the subtitles and the ratio change on the picture.
  - Image mode and Audio mode are opened and left with Back only (no value changed).
  - Expected: every row acts, and there is no `FATAL`.

### Task 8: Video entry points (other apps, `appo/*`, links)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/OpenAppoActivity.java`.
- Modify: `AndroidManifest.xml`.

**Interfaces:**
- Consumes `MediaKinds.ofType`.
- Produces `.OpenAppoActivity`: exported, `:media`, `Theme.NoDisplay`, `excludeFromRecents`, `noHistory`. It has
  VIEW+DEFAULT filters, with schemes `content` and `file` and also no scheme, for the types `appo/video/*`,
  `appo/audio/*`, `appo/image/*` and `appo/image/tiff`.
  - Why one activity: `IntentFilter.addDataType` stores `appo/video/*` as the partial type `appo`, so the three
    players would each match every `appo/` type, and a chooser would open.
  - It forwards data, flags, `diskPath` and other extras by component to the matching player (Music and Photos
    once they exist; until then audio and image go to VAVA's players, by package, while they ship), then calls
    `finish()`.

- [ ] **Step 1: Implement and register it.**
- [ ] **Step 2: Device check, read-only.**
  - Run `cmd package query-activities -a android.intent.action.VIEW -t 'appo/video/*' -d file:///sdcard/Movies/h264-1080p.mp4`.
    Expected: `OpenAppoActivity` is in the list.
  - Run `am start` with that intent. Expected: the video plays.
  - If the resolver finds nothing even with the trampoline, report it. XMExplorer then cannot reach Prism until
    it leaves the image (Task 25), and nothing else depends on this.

### Task 9: Video device test (gate for removing VAVA's video players)

**Files:**
- Create: `tools/tests/media-video-check.sh`. It runs the steps below and writes a PASS/FAIL table to
  `$CHROMA_LOGS/media-check/video-DATE/`. It uses an EXIT trap to return to LiveTV HDMI 1.

- [ ] **Step 1: Per file** in the kit (internal storage, then USB if present):
  - Expected for each: the picture (camera on the first frame), a `media decoder` line naming `OMX.MS…` for
    H.264, HEVC, VP9 and MPEG-2, audio, seek ±5 s, FF, track switch, subtitle switch, speed 1.5x and A-B.
  - `mpeg4.avi` and `flv1.flv` play.
  - `wmv2.wmv` shows the play error once.
  - Dolby Vision plays only if a sample was given.
- [ ] **Step 2: Resume.**
  - Play `h264-1080p.mp4` to 30 s, Back, then open it again. Expected: the card, and playback near 30 s.
  - Reboot with `adb reboot` and wait for the device. Expected: the same card shows.
- [ ] **Step 3: Entry points.**
  - `am start -a VIEW -t video/mp4 -d content://media/external/video/media/<id>`.
  - The `appo/video/*` intent (Task 8).
  - An http MP4 and the HLS index served from the Mac (`python3 -m http.server` in a Terminal tab). Expected for
    HLS: no resume card and no seek bar if it is live.
  - A file received over Bluetooth, only if the user sends one.
- [ ] **Step 4: `stick pulled`** (only with a USB stick, and the user pulls it when asked). Play from USB, then
  pull. Expected: one error card, then the player closes, and `:media` is not restarted more than once
  (`dumpsys activity processes`).
- [ ] **Step 5: Isolation.** During playback, open Prism Settings (`.MainActivity`) in the background first, then
  `kill -9 $(pidof org.prism.projector:media)` (through `su 0` on this userdebug build if the shell is refused).
  Expected: Settings (main process) and Home stay up, and `pidof org.prism.projector` is unchanged.
- [ ] **Step 6: Heat.** Play `hevc-hdr10-4k.mkv` in a loop for 30 min with `watch-fans.py` running in its own
  tab. Expected: temperatures keep arriving, no sensor goes past the watch limit, and there are no dropped-frame
  storms in the log.
- [ ] **Step 7: Report** the table to the user. **The removal in Task 23 needs the user's approval of this
  report.**

## Phase 2: Music

### Task 10: Core music rules (queue, lyrics)

**Files:**
- Create: `apps/Prism/core/org/prism/projector/core/MusicQueue.java` and `Lyrics.java`.
- Tests: `MusicQueueTest.java` and `LyricsTest.java`.

**Interfaces (Produces):**
- **`MusicQueue`:**
  - `MusicQueue(int size, LoopMode mode, java.util.Random r)`. The mode is ALL, ONE or SHUFFLE only.
  - `int current()`, `void jump(int i)`, `int next()` (user), `int previous()` (user, wraps),
    `int completed()` (uses `LoopMode.afterCompletion`).
  - `int failed()` returns the next index to try, or -1 once `size` items have failed in a row. `void played()`
    resets that count.
  - `LoopMode cycle()` goes ALL→ONE→SHUFFLE→ALL, as VAVA's button.
- **`Lyrics`:**
  - `static Lyrics parse(String text)` reads the tags `[ti:] [ar:] [al:] [by:] [offset:]`, several stamps per
    line, and `[mm:ss]`, `[mm:ss.xx]` or `[mm:ss.xxx]` stamps. It sorts by time. An empty text line becomes
    `......`.
  - `List<Line> lines()` with `Line(long ms, String text)`, `int indexAt(long posMs)` (-1 before the first line)
    and `float sweep(long posMs)` (0..1 across the current line).

- [ ] **Step 1: Failing tests:**
  - `MusicQueueTest`:
    - ALL, `completed()` at the last index gives 0.
    - ONE, `completed()` gives the same index, but `next()` moves on.
    - `previous()` at 0 gives size-1.
    - `allFailedStopsAfterOneRound`: size 4, `failed()` called 4 times; the 4th returns -1.
    - `played()` resets the count.
    - `cycle()` order.
  - `LyricsTest`:
    - `[00:01.00][00:03.00]a` gives two lines.
    - `[offset:500]` shifts every line 500 ms earlier.
    - A `[ar:x]` tag is not a line.
    - `indexAt(0)` is -1.
    - `sweep` is 0.5 midway.
    - A 3-digit `[00:01.250]` stamp gives 1250 ms.
- [ ] **Step 2: Run them to see them fail. Step 3: Implement. Step 4: Run them to see them pass**
  (`test-core.sh`; expected `CORE TESTS DONE`).

### Task 11: MusicService (MediaSession, background play, keys anywhere)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/MusicService.java`.
- Modify: `AndroidManifest.xml`.

**Interfaces:**
- Consumes `MusicQueue`, `Lyrics`, `PlaylistLoader`, `EngineHost` (audio: `setSurface(null)`), and the strings.
- Produces:
  - `.MusicService`: not exported, `:media`, `foregroundServiceType="mediaPlayback"`.
  - Start action `org.prism.projector.music.PLAY` with data URI and `PlayScope.EXTRA`.
  - A platform `android.media.session.MediaSession` (tag `PrismMusic`) with metadata: title, artist and album
    from `MediaMetadataRetriever`, with the unknown fallbacks; duration; art bitmap from `getEmbeddedPicture`,
    scaled to 512 px.
  - `PlaybackState` with the actions play, pause, play_pause, stop, skip next/prev, seek, rewind and FF.
  - A local binder for `MusicPlayerActivity` with `MusicService.State` (index, list, lyrics, position, mode,
    audio session id) and `Listener` callbacks.
  - Prefs key `music_mode`.
- Behaviour:
  - `startForeground` with a minimal notification (channel name `media_music`, no hint text) while playing.
  - It stops itself 10 min after a pause with no client.
  - Audio focus: it pauses on loss and ducks on transient loss.
  - `ACTION_AUDIO_BECOMING_NOISY` pauses.
  - Failed open: `MusicQueue.failed()`, with the toast `media_song_failed`; -1 stops.
  - On a playback error: `media_song_failed`, then the next song.
  - It stops when Video starts, because Video takes audio focus.

- [ ] **Step 1: Implement and register.**
- [ ] **Step 2: Device check.**
  - `am start-foreground-service -a org.prism.projector.music.PLAY -d
    file:///sdcard/Music/tags-cover.mp3 -n org.prism.projector/.MusicService`. Expected: `dumpsys media_session`
    lists `PrismMusic` as active, with the state PLAYING.
  - `input keyevent 85` from LiveTV, twice. Expected: PAUSED, then PLAYING.
  - Stop with `input keyevent 86`.
  - End on LiveTV HDMI 1.

### Task 12: MusicPlayerActivity (now playing, lyrics, visualizer, carousel, menu)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/MusicPlayerActivity.java`, `VisualizerBars.java` and
  `LyricsView.java`.
- Modify: `AndroidManifest.xml`; `OpenAppoActivity.java` (audio now goes to Prism).

**Interfaces:**
- Consumes `MusicService` (binder), `Lyrics`, `TextDecode`, `MediaUi` and the strings.
- Produces `.MusicPlayerActivity`: exported, `singleTask`, `:media`, theme `Home`, with VIEW+DEFAULT filters
  `content` and `file` on `audio/*`, `application/ogg`, `application/x-ogg`, `application/itunes` and
  `application/x-flac`. The activity hands the URI and scope to the service and binds to it.

- [ ] **Step 1: Screen** (mockup 12):
  - Cover art, or a glass tile with the audio chip colour when there is none.
  - Title, artist and album, elapsed and total time, and the seek bar.
  - Buttons Previous, Play/Pause (focused first), Next and Loop mode. OK on Loop mode calls `cycle()` and shows
    VAVA's toast. Holding Previous or Next fast-seeks: a step every 260 ms, growing 1 s → 5 s → 10 s.
  - Rewind and FF are ±10 s.
- [ ] **Step 2: Lyrics.** Read the same-name `.lrc`, decode it with `TextDecode` and the ICU fallback, and show the
  current and next line with the sweep in `LyricsView` (in the layout, no overlay window). The view is hidden when
  there is no `.lrc` or when Lyrics is set to Off.
- [ ] **Step 3: Visualizer.** `android.media.audiofx.Visualizer(audioSessionId)` drives the FFT bars in Prism
  colours. It is off for `audio/ac3`, `audio/eac3` and `audio/mp4a-latm`, as VAVA. If `RECORD_AUDIO` is missing,
  there are no bars and no crash.
- [ ] **Step 4: Carousel** (Down; like mockup 09): cards for the list. OK jumps to a song. The ends shake.
  Up closes it.
- [ ] **Step 5: Menu** (mockup 13): Audio mode, Audio details (name, size, duration), Loop mode, Lyrics On/Off
  (prefs `music_lyrics`), and Turn Off Screen (`PowerCalls.screenOff(this)`; music keeps playing).
- [ ] **Step 6: Leaving.** Back leaves the screen while the service keeps playing (decision 2). `onDestroy` only
  unbinds.

### Task 13: Home now-playing card

**Files:**
- Modify: `apps/Prism/src/org/prism/projector/HomeActivity.java` and `HomeUi.java` (card builder); manifest and
  `etc/privapp-permissions-prism.xml` (`MEDIA_CONTENT_CONTROL`).

**Interfaces:** Consumes the `PrismMusic` session through `MediaSessionManager.getActiveSessions(null)`, filtered
to the package `org.prism.projector`, with an `OnActiveSessionsChangedListener` registered while Home is started.

- [ ] **Step 1: The card.** It is a small glass card at the right end of the top bar: art thumb, title, artist and
  a playing dot. It is focusable, sits last in the top row, and is reached with UP from the Inputs row. OK opens
  `.MusicPlayerActivity`, and Play/Pause works on it. It shows only while the state is PLAYING or PAUSED, and has
  no hint text.
- [ ] **Step 2: Device check.** Start music with the service, open Home, and screencap. Expected: the card shows.
  Pause, and the card stays. Stop, and the card goes within 1 s. End on LiveTV HDMI 1.

### Task 14: Music device test (gate for removing XMMusicPlayer)

**Files:** Create `tools/tests/media-music-check.sh`. Same table and trap as Task 9.

- [ ] **Step 1: Each audio file in the kit.** Expected for each:
  - audio heard;
  - tags and cover for `tags-cover.mp3`;
  - lyrics drawn in sync for `song.wav` + CP1252 `.lrc`;
  - visualizer bars on MP3 and none on `ac3.ac3`;
  - `broken.mp3` skipped with the toast.
- [ ] **Step 2: A folder where every file is broken** (3 copies of `broken.mp3` in `/sdcard/Music/bad/`). Expected:
  3 toasts at most, then the player stops, and the CPU is idle afterwards (`top -n 1`).
- [ ] **Step 3: Background.** Back to Home: the card shows and the music continues. Key 85 from LiveTV pauses.
  Turn Off Screen leaves the music playing (the user confirms by ear), and any key wakes the screen.
- [ ] **Step 4: Isolation.** Kill `:media` while music plays. Expected: Home and Settings stay up, and the card
  goes away.
- [ ] **Step 5: Report** to the user. **Task 24 needs the user's approval.**

## Phase 3: Photos

### Task 15: Core photo rules

**Files:**
- Create: `apps/Prism/core/org/prism/projector/core/Slideshow.java`, `PhotoFit.java` and `Albums.java`.
- Tests: the same names with `Test`.

**Interfaces (Produces):**
- **`Slideshow`:**
  - `enum Effect { NONE, DISSOLVE, WIPE, BOX, RANDOM }`.
  - `static final int[] INTERVALS_S = {3, 5, 10}`.
  - `static Effect resolve(Effect e, java.util.Random r)`: RANDOM gives one of DISSOLVE, WIPE or BOX.
  - `static int next(int index, int size, boolean repeat)`: -1 at the end when `repeat` is off.
- **`PhotoFit`:**
  - `static int[] decodeSize(int w, int h, int rotation, int screenW, int screenH)` fits inside the screen and
    keeps the ratio. It never upscales past the original.
  - `static int[] pan(int zoom, int panX, int panY, int dx, int dy, int viewW, int viewH)` steps by 1/8 of the
    view and clamps so no black edge shows.
  - `static int rotate(int deg)` gives +90 mod 360.
- **`Albums`:**
  - `final class Album` with fields `String dir`, `int count` and `List<String> firstFour`.
  - `static List<Album> group(List<String> imagePaths)` groups by parent folder, keeps `firstFour` by name order,
    and orders albums by folder name, with the volume root first.

- [ ] **Step 1: Failing tests:**
  - `SlideshowTest`:
    - `next(4,5,false)` is -1.
    - `next(4,5,true)` is 0.
    - RANDOM never resolves to NONE or RANDOM (100 draws, seed 1).
  - `PhotoFitTest`:
    - 6000x4000 on 1920x1080 gives 1620x1080.
    - 800x600 gives 800x600.
    - 4000x6000 at rotation 90 gives 1620x1080.
    - `pan` at zoom 1 is always 0,0.
    - `pan` at zoom 2 clamps to ±(view/2).
  - `AlbumsTest`:
    - 7 paths in 2 folders give 2 albums with counts 5 and 2.
    - The root comes first.
    - `firstFour` is sorted.
- [ ] **Step 2–4:** Run the tests to see them fail, implement, then run them to see them pass
  (`test-core.sh`).

### Task 16: Photo viewer and albums

**Files:**
- Create: `apps/Prism/src/org/prism/projector/PhotoViewerActivity.java`, `PhotoAlbumsActivity.java` (albums
  grid with collages, mockup 14, then the photo grid of one album, same screen) and `PhotoMenu.java`.
- Modify: `AndroidManifest.xml`; `OpenAppoActivity.java` (image now goes to Prism).

**Interfaces:**
- Consumes `Slideshow`, `PhotoFit`, `Albums`, `PlayScope`, `MediaUi` and the strings.
- Produces:
  - `.PhotoViewerActivity`: exported, `singleTask`, `:media`, with VIEW+DEFAULT and no scheme for `image/*`.
    Extras `PlayScope.EXTRA`; the default scope is the file's folder.
  - `.PhotoAlbumsActivity`: not exported, extra `volumeRoot` (String). Task 19's Files starts it for the Image
    category.

- [ ] **Step 1: Viewer** (mockup 15).
  - Decode with `ImageDecoder` at `PhotoFit.decodeSize`, applying EXIF rotation. GIFs play as
    `AnimatedImageDrawable`.
  - Left and Right move through the album. At the ends: `media_first_image` or `media_last_image` and a bounce.
  - `media_menu_hint` shows for 2 s when the viewer opens.
  - OK pauses or resumes a running slideshow; otherwise it does nothing.
- [ ] **Step 2: Menu:**
  - Slideshow (start), Interval 3/5/10 s, Effect None/Dissolve/Wipe/Box/Random, Repeat On/Off (prefs
    `photo_interval`, `photo_effect`, `photo_repeat`).
  - Rotate (view only).
  - Zoom 1x/2x/4x. The D-pad pans while zoomed, and Back resets the zoom first.
  - Photo info (name, resolution, size, date, camera, all from `ExifInterface`).
  - Set as screensaver (Task 20 owns the shared copy helper; until then the row is hidden).
  - Delete, with confirmation (`media_delete_file`). It deletes through `File.delete`, then scans, then moves to
    the next photo.
- [ ] **Step 3: Albums.** Albums come from MediaStore.Images for the volume, grouped with `Albums.group`, as
  2x2 collage tiles with counts. The root is labelled `media_local_storage`. OK opens the album grid (5
  columns), and OK there opens the viewer with `PlayScope.folder(dir)`.

### Task 17: Photos device test (gate for removing XMGallery)

**Files:** Create `tools/tests/media-photos-check.sh`.

- [ ] **Step 1: Each image in the kit.** Expected: it is shown (screencap works here, not a protected layer),
  `exif-rot90.jpg` is upright, the GIF animates (2 screencaps differ), and `big-6000x4000.jpg` opens in under 2
  s with no OOM.
- [ ] **Step 2: Slideshow with every effect, rotate, zoom and pan, and Photo info.** Expected: the camera model
  shows. Delete `album2/5.jpg`, then check that the MediaStore count drops by 1 (the kit pushes it back afterwards).
- [ ] **Step 3: Report. Task 24 needs the user's approval.**

## Phase 4: Files

### Task 18: Core file rules

**Files:**
- Create: `apps/Prism/core/org/prism/projector/core/FileEntry.java`, `FileSort.java`, `CopyCheck.java` and
  `StorageText.java`.
- Tests: the same names with `Test`.

**Interfaces (Produces):**
- **`FileEntry`:** `FileEntry(String path, String name, boolean dir, long size, long modifiedMs)`.
- **`FileSort`:**
  - `enum By { NAME, DATE, SIZE, TYPE }`.
  - `static List<FileEntry> sort(List<FileEntry> l, By by)`: folders first (folders sort by name for SIZE and
    TYPE), hidden names dropped.
  - NAME is case-insensitive A–Z. DATE is newest first. SIZE is largest first. TYPE sorts by `MediaKinds.Kind`,
    then by name.
- **`CopyCheck`:**
  - `enum Result { OK, SAME_PATH, INSIDE_SOURCE, CLASH }`.
  - `static Result check(String srcPath, boolean srcDir, String targetDir, java.util.Set<String> targetNames)`.
  - `static boolean sameVolume(String a, String b)` compares the first two path segments under `/storage`
    (`emulated/0` counts as one).
  - `static boolean deletable(String path)` is false for `/storage/emulated/0/Android` and for volume roots.
- **`StorageText`:**
  - `static String size(long bytes)` gives 1024-based units with one decimal: "1.5 GB".
  - `static int usedPercent(long free, long total)`.
  - `static String volumeName(String label, String uuid)` gives the label, else the uuid.

- [ ] **Step 1: Failing tests:**
  - `FileSortTest`:
    - Folders come before files for each `By`.
    - DATE is newest first.
    - `.hidden` is dropped.
  - `CopyCheckTest`:
    - A file into its own folder gives SAME_PATH.
    - `/a` into `/a/b` gives INSIDE_SOURCE.
    - `/a` into `/ab` gives OK.
    - A name already present gives CLASH.
    - `sameVolume("/storage/emulated/0/x","/storage/emulated/0/y")` is true.
    - `sameVolume("/storage/emulated/0/x","/storage/1234-ABCD/y")` is false.
    - `deletable("/storage/emulated/0/Android")` is false.
    - `deletable("/storage/emulated/0/Android/x")` is true.
  - `StorageTextTest`:
    - `size(1536L<<20)` is "1.5 GB".
    - `usedPercent(25,100)` is 75.
    - `volumeName(null,"1234-ABCD")` is "1234-ABCD".
- [ ] **Step 2–4:** Run the tests to see them fail, implement, then run them to see them pass.

### Task 19: FilesActivity (devices, browser, categories, open)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/FilesActivity.java`, `FilesBrowser.java` (folder and category
  views inside the activity, with its own Back stack) and `MediaFileProvider.java` (`extends
  androidx.core.content.FileProvider`, which `androidx.core_core` from Task 1 provides).
- Create: `apps/Prism/res/xml/media_file_paths.xml` (`<root-path name="storage" path="/storage"/>`).
- Modify: `AndroidManifest.xml` (activity, provider `org.prism.projector.files`, permissions
  `MANAGE_EXTERNAL_STORAGE`, `REQUEST_INSTALL_PACKAGES`, and `<queries>` for VIEW on `application/*` and
  `cn.wps.moffice_i18n_TV`); `etc/privapp-permissions-prism.xml`;
  `tools/aosp/device/chroma/prebuilt/chroma-probe.sh` (`appops set org.prism.projector MANAGE_EXTERNAL_STORAGE
  allow` at boot, with a comment).

**Interfaces:**
- Consumes `MediaKinds`, `FileSort`, `StorageText`, `PlayScope` (Tasks 3 and 18), `PhotoAlbumsActivity` (Task 16)
  and the players.
- Produces `org.prism.projector/.FilesActivity`: exported, no permission, no filters, `singleTask`, `:media`,
  theme `Home`.

- [ ] **Step 0: Storage access.** On the device, try `appops set org.prism.projector MANAGE_EXTERNAL_STORAGE
  allow`, then write and delete a test file on USB from Prism. If that fails, try `WRITE_MEDIA_STORAGE` in the
  privapp list (needs the image). Keep the one that works and record it in the report.
- [ ] **Step 1: Devices page** (mockup 01).
  - Local storage plus each public `StorageVolume` that is mounted, with icon, `StorageText.volumeName`, a
    used/total bar and the "Available" text.
  - A `StorageManager.StorageVolumeCallback` refreshes the page. If the open browser's volume is removed, the
    browser closes.
- [ ] **Step 2: Browser** (mockup 02).
  - The header shows the device name, used/total and `media_menu_hint`.
  - The left list holds All, Video, Image and Audio, with counts.
  - All is a folder grid (5 columns) sorted by `FileSort` (prefs `files_sort`; Sort by sits in the Menu panel).
    Back goes to the parent folder.
  - Video and Audio are flat lists from MediaStore filtered to the volume.
  - Image opens `PhotoAlbumsActivity`.
  - Thumbnails for video and images in every view: an LruCache, loaded on a worker.
  - The empty texts are VAVA's.
- [ ] **Step 3: Open.**
  - Video, audio and image files go to the Prism player by component, with a `file://` URI and
    `PlayScope.folder` (All) or `PlayScope.category` (category views).
  - Documents get VIEW with a `MediaFileProvider` URI and `FLAG_GRANT_READ_URI_PERMISSION`.
  - APKs get `ACTION_VIEW` with the package MIME (system installer).
  - Anything else does nothing, as VAVA.

### Task 20: File operations (Menu panel, copy/cut/paste, delete, screensaver)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/FilesMenu.java`, `FileCopyService.java`, `FileOps.java` (copy,
  move, delete and scan; no Android UI) and `Screensaver.java` (`static boolean set(Context, File)`).
- Modify: `AndroidManifest.xml` (service, `:media`, `foregroundServiceType="dataSync"`), `FilesBrowser.java` and
  `PhotoMenu.java` (to show the Set as screensaver row).

**Interfaces:**
- Consumes `CopyCheck`, `StorageText` and the strings.
- Produces:
  - `FileCopyService`: action `org.prism.projector.files.COPY`, with extras `src` (String[]), `target`, `move`
    (boolean). It broadcasts progress inside the package (`org.prism.projector.files.PROGRESS`: file name, file %,
    total %).
  - `Screensaver.set` copies the file to `/sdcard/ScreenSaver/` (creating the folder if missing) and writes
    Global `gf_screen_saver` = the name without its last extension.

- [ ] **Step 1: Menu panel** (mockup 03). The rows are Set as screensaver (images only), Copy, Cut, Paste (All
  only; greyed when nothing is copied), Delete and Sort by.
- [ ] **Step 2: Copy and paste** (mockups 04 and 05).
  - `CopyCheck` runs before starting. The copy card shows Source, Target, a file bar, a total bar and Stop copy.
  - On CLASH, the replace card offers Replace and Skip, with an "Always" checkbox.
  - Errors: storage full (checked against free space first), read, write, same path and inside source, each with
    VAVA's text.
  - Cut on the same volume is `File.renameTo`. Otherwise it is a copy, then a delete of the source after each file
    succeeds.
  - Stop copy deletes the partial target file.
  - Every changed path is scanned.
- [ ] **Step 3: Delete.** Confirmation first: `media_delete_file`, or `media_delete_folder` for folders. The
  delete is recursive. `CopyCheck.deletable` is checked first. Then a scan, and `media_delete_failed` on error.
- [ ] **Step 4: Set as screensaver.** Calls `Screensaver.set`, with VAVA's toasts.

### Task 21: Entry points switch to Prism Files

**Files:**
- Modify:
  - `apps/Prism/core/.../HomeTools.java` (`FILES_PACKAGE = "org.prism.projector"`, plus a `FILES_ACTIVITY`
    constant; FILES is always visible) and `HomeToolsTest.java`;
  - `core/.../InputIds.java` (`USB_PACKAGE = "org.prism.projector"`, `USB_ACTIVITY =
    "org.prism.projector.FilesActivity"`) and `InputIdsTest.java`;
  - `src/.../InputsActivity.java` (`FILES_PKG`, `FILES_MAIN`), `HomeActivity.java` (Files tool target);
  - `apps/VavaMenu/src/org/chroma/vavamenu/Tools.java` (`FILES`, and its start by component);
  - `tools/tests/test_smc_interface.py:1240-1241` pins;
  - `tools/aosp/compat/hook-livetv.py` (new target 4: in LiveTV's `InputsPanelActivity.start_USB`, the strings
    `com.xming.xmexplorer` and `com.xming.xmexplorer.MainActivity` become Prism's, enabled by a flag that Task 25
    turns on);
  - `tools/tests/test_livetv_hook.py`;
  - `AndroidManifest.xml` `<queries>`.

**Interfaces:** Consumes `.FilesActivity` (Task 19). After this task, nothing in our code names
`com.xming.xmexplorer` except `OpenAppoActivity`'s comment and the hook's match strings.

- [ ] **Step 1: Update the tests first.**
  - `HomeToolsTest`: nothing installed gives `[FILES, SETTINGS, HELP]`.
  - `InputIdsTest`: the new pins.
  - Python: the `test_smc_interface` pins and a `test_livetv_hook` case. On a fixture smali with `start_USB`
    holding the two strings, they are rewritten. Running it twice is a no-op. With the flag off nothing changes.
  - Run them and see them fail.
- [ ] **Step 2: Make the changes.** Run `bash tools/aosp/test-core.sh` and `python3 -m unittest discover -s
  tools/tests`. Expected: the core tests pass. In Python, only the 2 known old failures remain
  (`test_no_reflection_and_no_leak`, `test_power_menu_look_is_vavas`).
- [ ] **Step 3: Device check.** Home's Files tile opens `.FilesActivity`. The Inputs bar USB tile opens it (OK on
  USB through `InputsActivity`; no input switch). VavaMenu only on the next image, as in the Home plan. End on
  LiveTV HDMI 1.

### Task 22: Files device test (gate for removing XMExplorer)

**Files:** Create `tools/tests/media-files-check.sh`.

- [ ] **Step 1: Copy, cut, paste and delete,** each on internal storage and on USB when present. After each, the
  MediaStore count matches the expected change.
  - Stop a copy of `hevc-4k.mkv`. Expected: no partial file is left.
  - Paste into the same folder: SAME_PATH. Paste a folder into its own child: refused.
  - Fill the target: use the stick if it is small, otherwise skip and note it.
- [ ] **Step 2: `odd names`.** Open `Été #1 100% 中文.mp4` (plays), `doc.pdf` and `doc.docx` (WPS opens them;
  Back), and `app.apk` (the installer screen shows; cancel, do not install).
- [ ] **Step 3: Set as screensaver** on `plain.png`. Expected: the file is in `/sdcard/ScreenSaver/` and Global
  `gf_screen_saver` = `plain`. Prism's screensaver picker lists it. Undo: put back the old value and remove the
  copy.
- [ ] **Step 4: `stick pulled`,** while browsing and while copying (the user pulls when asked; USB only).
- [ ] **Step 5: Entry points:** Home tile, Inputs USB tile, VIEW intents from Files into each player. Isolation:
  kill `:media` while browsing; Home and Settings stay up.
- [ ] **Step 6: Report. Task 25 needs the user's approval.**

## Phase 5: Removal from the image (each gated)

Shared rules for Tasks 23–25:
- Edit, then build the system image with `tools/build-and-watch.sh <version>` in a Terminal tab.
- Pack it with `tools/pack-usb.py`. **The user installs it from the USB stick, holding the power button.**
- After the boot, run the "check all installed apps" sweep:
  1. A static native-lib check of every APK.
  2. Open every launchable app.
  3. Play one kit file per type.
- The APKs stay in `prebuilt/vava9` for rollback.
- Stages that the user approves on the same day may share one image.

### Task 23: Remove VAVA's video players (needs Task 9 approved)

- [ ] **Step 1:** Remove `XMVideoPlayer`, `MLocalMM2` and `MultiMediaPlayer` from these places:
  - `chroma_tv_arm.mk:55` PRODUCT_PACKAGES and their `Android.bp` imports (`:193`, `:199`, `:200`);
  - their names in `PLAYERS`/`COMPAT_APPS` in `tools/aosp/patch-vava-apks.sh:72-75`;
  - `rules-mmedia.txt` comments;
  - `prepare-vava.py:26-28` stays (it extracts, it does not install);
  - `com.xming.videoplayer` in `CHROMA_HIDDEN_FROM_LAUNCHERS` (`tools/aosp/patches/frameworks-base.diff`), if
    listed. The MStar and MTK package names are removed only if present.
  - `hook-mmediaplayer.py` stays while XMGallery still ships.
- [ ] **Step 2:** Image, install and sweep. Expected: `pm list packages` has none of the three, and a `video/*`
  VIEW resolves to Prism alone (no chooser).

### Task 24: Remove XMMusicPlayer and XMGallery (needs Tasks 14 and 17 approved)

- [ ] **Step 1:** Remove both from `chroma_tv_arm.mk`, `Android.bp:191-192` and `patch-vava-apks.sh`. Once no
  player is left in `PLAYERS`, drop the MMediaPlayer compat step (`hook-mmediaplayer.py`, `rules-mmedia.txt` and
  `compat/src/.../MMedia.java`). Remove `OpenAppoActivity`'s forwarding to VAVA packages.
- [ ] **Step 2:** Image, install and sweep. Expected: `audio/*` and `image/*` VIEW go to Prism alone.

### Task 25: Remove XMExplorer (needs Task 22 approved)

- [ ] **Step 1:** Remove `XMExplorer` from `chroma_tv_arm.mk` and `Android.bp:194`. Turn on the `start_USB`
  rewrite flag in `hook-livetv.py` (Task 21). Remove `com.xming.xmexplorer` from Prism's `<queries>`.
  `OpenAppoActivity` stays for one release (third-party callers of `appo/*` are unlikely; drop it with the next
  cleanup).
- [ ] **Step 2:** Image, install and sweep. Also: LiveTV's input panel USB entry opens Prism Files (the camera if
  the panel is protected; otherwise screencap). Home tile and Inputs USB tile again. End on LiveTV HDMI 1.
