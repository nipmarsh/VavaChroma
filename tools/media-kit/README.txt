Prism test media kit
====================
make-test-media.sh  writes the kit to $CHROMA_DATA/test-media/ (not in git). Needs ffmpeg (brew install ffmpeg),
                    and macOS swift, sips, textutil, cupsfilter and cwebp. Existing files are kept; FORCE=1 remakes.
push-test-media.sh  pushes it to /sdcard/Movies, /sdcard/Music, /sdcard/Pictures (+ Documents, Download) and to a
                    USB volume only with --usb (never by default: a stick holds the user's files), then scans and checks
                    every video, audio and image file by name in MediaStore (PUSH FAILED if one is missing; only
                    ac3.ac3, broken.mp3 and mpeg2.vob (Android 13 does not index .vob as video) may be absent, as warnings; --verify-only skips the push).
                    Run: bash -c '. tools/config.sh; bash tools/media-kit/push-test-media.sh [--usb]'
                    Take the projector first: tools/device-lock.sh take NAME.

Every clip is 60 s. Video: testsrc2 with a 440 Hz sine and the time burnt in as "mm:ss / 01:00" at the lower left
(plus testsrc2's own counter at the top left), so a camera photo shows the position. Audio is a sine, 60 s.
vobsub.py and timecode.swift are helpers of make-test-media.sh (ffmpeg here has no drawtext, and cannot turn
text subtitles into DVD bitmaps).

VIDEO (/Movies)                  Expected result
h264-1080p.mp4                   Plays (H.264 1080p30, AAC). The baseline clip.
hevc-4k.mkv                      Plays HEVC 4K24 (hardware decoder); if the box cannot, the play error shows.
hevc-hdr10-4k.mkv                Plays like hevc-4k.mkv; carries HDR10 metadata (BT.2020, PQ). No HDR row is shown.
vp9.webm                         Plays (VP9 720p, Opus).
mpeg2.ts                         Plays (MPEG-2 720p, MP2). Seek works.
mpeg2.vob                        Plays (MPEG-2 480p, AC-3).
mpeg4.avi                        Plays (MPEG-4 Part 2 / xvid tag, MP3).
flv1.flv                         Plays (Sorenson flv1, MP3), or shows the play error. Report which.
wmv2.wmv                         Listed; shows the play error (decision 1: WMV stays listed).
two-tracks.mkv                   H.264 720p. Audio: 1 "eng" AC-3 5.1 (440 Hz), 2 "fra" AAC (880 Hz). Subtitles: 1 "eng"
                                 SRT, 2 "fra" ASS. The audio and subtitle pickers list both with their language;
                                 switching audio changes the pitch.
vobsub.mkv                       H.264 1080p with a bitmap VobSub track "eng": white blocks "SUBTITLE 1" at 1 s, "VOBSUB 2"
                                 at 10 s, "SUBTITLE 3" at 20 s (about 4 s each).
pgs.mkv                          NOT MADE (ffmpeg cannot make PGS). Made only with PGS_SAMPLE=/path/with-pgs.mkv.
                                 Expected: PGS subtitles shown. Otherwise: not tested.
Dolby Vision MP4                 NOT MADE (cannot be generated). Put a user-supplied file in the kit as dv.mp4 to test it.
                                 Otherwise: not tested.
Été #1 100% 中文.mp4              Same video as h264-1080p.mp4 with accents, '#', '%' and Chinese in the name. It must
                                 list, open and play; the name shows intact everywhere (no URL-decoding of "%").
gbk.mp4 + gbk.srt                640x360. gbk.srt is GBK-encoded Chinese: it must show as "你好,世界 第N行" / "中文字幕测试"
                                 (cues at 1, 11, 21, 31, 41, 51 s), not mojibake.
h264-1080p.srt  (UTF-8)          Sidecar subtitles of h264-1080p.mp4, cues at 1, 11, 21 ... 51 s, with accents.
h264-1080p.ass                   Same cues, italic first line. Sidecar.
h264-1080p.smi                   Same cues, SAMI. Sidecar.
h264-1080p.sub                   Same cues, MicroDVD at 30 fps. Sidecar.
                                 The sidecar picker lists all four for h264-1080p.mp4, none for other videos.
hls/ (not pushed)                index.m3u8 + 6 s segments, 720p H.264. Serve from the Mac:
                                 cd $CHROMA_DATA/test-media && python3 -m http.server 8000
                                 and open http://<mac-ip>:8000/hls/index.m3u8. Plays, seeks, shows live progress.

AUDIO (/Music)
tags-cover.mp3                   Title "Tagged Title Été", artist "Test Artiste", album "Test Album", track 3, 2026,
                                 embedded 600x600 JPEG cover. Music shows tags and the cover.
song.flac, song.ogg, song.opus,  Each plays 60 s (523 Hz). ogg is stereo Vorbis. Titles fall back to the file name.
song.m4a, song.wav
song.lrc                         Lyrics for song.wav (same base name). CP1252 ("é", "œ", "ñ", "¡" must show right),
                                 [offset:+500], and lines with two time stamps ("Refrain" at 20 s and 40 s, "Fin" at
                                 50 s and 55 s). Lines show in time order, shifted by the offset.
ac3.ac3                          Raw AC-3 elementary stream. Plays, or is listed and shows the play error. Report which.
broken.mp3                       200 KB of random bytes. Listed (or not indexed), never crashes; shows the play error.

PHOTOS (/Pictures)
exif-rot90.jpg                   1600x1200 pixels stored landscape, EXIF Orientation 6, Make "VAVA Test", Model
                                 "Camera Model X1". Shows upright (portrait, rotated 90 degrees clockwise); the info
                                 panel shows the model.
plain.png                        1280x720 PNG.
anim.gif                         320x180 animated GIF, 3 s loop. Animates.
photo.webp                       1280x720 WebP.
photo.heic                       1600x1200 HEIC. Shows, or is listed and shows the error. Report which.
big-6000x4000.jpg                24 MP JPEG (about 1 MB). Opens without running out of memory, can zoom.
album2/photo1..5.jpg             Five 1920x1080 JPEGs: slideshow, next/previous, "5 items" in the folder.

DOCUMENTS (/Documents, /Download)
doc.pdf, doc.docx                One short page of text. Files lists them; the open-with chooser appears.
app.apk                          Copy of ProjectivyInputs.apk. Files shows the APK chip (green); opening it starts the installer.
