# System-wide speech to text: short design

**Why.** Alexa on the projector cannot type text, and the image has no speech service, so every search is typed with
the arrows. User's decisions (2026-12-22): offline and built in; "alexa should still work but when text is focus we can
use speech to text".

## Behaviour

- Mic key held while the on-screen keyboard is open: dictation. Release = end of speech; the text goes into the field.
- Mic key anywhere else, and in fields that refuse dictation (passwords): Alexa, exactly as now.
- The microphone button of the on-screen keyboard uses the same service, as does any app that asks Android for speech.
- Language = the system language. No model for it yet: the mic key stays with Alexa.
- Voice never leaves the projector. Only the language file is downloaded, once.

## Approaches

1. **Offline service on sherpa-onnx (picked).** Several cores. Measured on the projector, 3 cores: text 0.5-0.6 s after
   the last word, 1 wrong word ending in 5 sentences, 180 MB of memory.
2. Offline on Vosk. One core: work takes 1.5-3 times the length of the speech. Too slow.
3. Google's voice typing. Best on titles, but needs Google's apps and sends the voice to Google.

The test sentences were computer voices. The remote's microphone and a real room are not measured yet.

## Parts

| Part | Change |
|---|---|
| Speech service (new small app) | Android `RecognitionService` around sherpa-onnx's 32-bit libraries, partial results, set as the default service. Own process, so a fault cannot take Prism or the system down |
| Mic key | `PhoneWindowManager`, our existing F12 case: keyboard open and dictation possible -> key goes to the keyboard, no Alexa message |
| Keyboard | AOSP `LeanbackIME`: F12 down starts its existing dictation mode, up ends the speech |
| Languages | Kroko streaming models: French, English, German, Spanish. About 57 MB each to download (Spanish 124 MB). Licence, checked 2026-12-23: Banafo published these August 2025 files as "free for non-commercial use", the final licence still open; only the later models in a new format are CC-BY-SA. So we never host them: each projector downloads them from the sherpa-onnx release, credit in About > Disclaimer. Left out (user 2026-12-23): Arabic, Japanese, Chinese, because their shared file takes 500 MB of memory; the mic key stays with Alexa there. The code for them is in fe5e637. Not covered: it, pt |
| Measured on the projector 2026-12-23 | Computer voices, 2 s of end silence, 2 threads: fr, en, de, es right but for one word and one plural in 14 sentences, 1.1 to 2.4 s each, 230 MB of memory (es 330). `multi`: 500 MB (peak 556), loads in 15 s, 1.1 to 1.2 times slower than the speech; ja and zh right on 1 of 2 short sentences, ar nearly |

**Model load.** 25 s as delivered: the engine loads the model twice, 12.7 s each. Fix: name the model type (one load) and
use an already optimised model (5.9 s measured for its main part). Load once in the background, then keep it.

**More languages (2026-12-23, evening).** Tested on 2.0.0 with computer voices. Added: Russian (Vosk small, 24 MB, 3 of 3
right, 190 MB of memory), Chinese (k2-fsa, 133 MB, 2 of 2, 340 MB, the slowest: 3.6 s), Japanese (Moonshine base, 104 MB, 4 of
4, 300 MB; whole phrases, so no text while speaking). Left out: Arabic (Moonshine: none of 4 right), Italian, Polish,
Ukrainian, Croatian (NVIDIA's shared file writes single words in another alphabet), Portuguese (NVIDIA: small mistakes).

**Memory (2026-12-23).** The language is loaded when the on-screen keyboard opens (LeanbackIME's own broadcast) and freed
after 5 minutes without use. A search right after opening waits for the load (7 s French, 18 s Chinese); the sound is kept.

**Choosing a language (2026-12-23).** Settings > General > Voice typing, below Language Settings: Off, English, Deutsch,
Français, Español. OK on a language that is not there downloads it (percentage under its name), then uses it; it also goes
on with the screen closed. Prism downloads (GitHub's hosts only, SHA-256 of `SpeechLanguages`) and hands the archive to the
speech app (`LanguageProvider`, signature permission), which unpacks it. The speech app has no internet permission, so it
cannot send what it hears. Off gives its memory back. Languages stay until the user data is erased.

## Order

1. Real microphone test: record through the remote, run the same test program. Stop here if the result is poor.
2. Service, then mic key and keyboard, then the language download.
3. Rows in `docs/porting-kernel-4.9.md` for the system changes.

## Not in this work

Commands ("open YouTube"), wake words, translation, replacing Alexa.
