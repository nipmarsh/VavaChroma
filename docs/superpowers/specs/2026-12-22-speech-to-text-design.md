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
| Languages | Kroko streaming models: French, English, German, Spanish. About 57 MB each to download (Spanish 124 MB). CC-BY-SA: credit in About. Arabic, Japanese, Chinese: one shared file (folder `multi`, PengChengStarling, 259 MB to download, 330 MB on disk; licence to check); Traditional Chinese is converted by Android (`Hans-Hant`). Not covered yet: it, pt |
| Measured on the projector 2026-12-23 | Computer voices, 2 s of end silence, 2 threads: fr, en, de, es right but for one word and one plural in 14 sentences, 1.1 to 2.4 s each, 230 MB of memory (es 330). `multi`: 500 MB (peak 556), loads in 15 s, 1.1 to 1.2 times slower than the speech; ja and zh right on 1 of 2 short sentences, ar nearly |

**Model load.** 25 s as delivered: the engine loads the model twice, 12.7 s each. Fix: name the model type (one load) and
use an already optimised model (5.9 s measured for its main part). Load once in the background, then keep it.

## Order

1. Real microphone test: record through the remote, run the same test program. Stop here if the result is poor.
2. Service, then mic key and keyboard, then the language download.
3. Rows in `docs/porting-kernel-4.9.md` for the system changes.

## Not in this work

Commands ("open YouTube"), wake words, translation, replacing Alexa.
