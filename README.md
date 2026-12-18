# μολύβι (Molibi) — Kotlin / Compose Multiplatform

A distraction-free prose editor for **Android**, **Linux** and **Windows**, rewritten
from the Avalonia prototype in **Kotlin + Compose Multiplatform**. Runs fully offline:
Cohere Transcribe 2 Nano for dictation, Supertonic 3 for read-aloud, Greek + English
spell check, Wiktionary/WordNet dictionaries, and four paper-and-ink themes.

![μολύβι on Android](docs/screenshot-android.png)

## Features

- **Custom editor surface** (Compose `Canvas` + `TextMeasurer`): grapheme-aware
  editing (`EditSession`), 80-character word wrap (configurable 40–120), dynamic font
  scaling so the wrap column fits the window, centered column, block caret, selection,
  paragraph focus dimming, current-line highlight, typewriter scrolling, virtual pages.
- **Native text input**: an invisible `BasicTextField` IME proxy gives soft-keyboard
  input and composition on Android; hardware keyboard shortcuts work on desktop and
  Android (arrows, Home/End, PageUp/Down, Ctrl+arrows, selection, clipboard, undo/redo).
- **Offline speech-to-text**: Cohere Transcribe 2 Nano (GGUF via `transcribe.cpp` JNI),
  live VAD chunked dictation (energy VAD, pre-roll, silence cutoff), clean transcript
  mode, auto Greek/English per chunk. `F7` or **Υπαγόρευση**.
- **Offline read-aloud**: Supertonic 3 (ONNX Runtime, fp32 desktop / int8 Android),
  10 voices (F1–F5, M1–M5, default F2), speed 0.75–1.5×, per-chunk Greek/English
  detection, sentence chunking, speaker playback. `F8` or **Ανάγνωση**. Reads the
  selection, or the paragraph at the caret.
- **Offline language tools**: Hunspell-compatible Greek/English spell checker with
  squiggles and context-menu suggestions; Greek Wiktionary lexicon + English WordNet
  3.1 lookup card (NFC/lowercase/accent-insensitive).
- **Documents**: autosave + caret/scroll restore (`settings.json`, `autosave.txt`),
  `Ctrl+N/O/S`, Android SAF pickers, desktop file dialogs, UTF-8.
- **Themes**: Χαρτί, Σκοτάδι, Σέπια, Δάσος (WCAG-tested palettes); `Ctrl+Shift+T`.

## Keyboard shortcuts

| Action | Shortcut |
|---|---|
| Dictation | `F7` |
| Read aloud | `F8` |
| Dictionary lookup | `Ctrl+L` |
| Save / Open / New | `Ctrl+S` / `Ctrl+O` / `Ctrl+N` |
| Undo / Redo | `Ctrl+Z` / `Ctrl+Shift+Z` (or `Ctrl+Y`) |
| Copy / Cut / Paste / Select all | `Ctrl+C/X/V/A` |
| Cycle theme | `Ctrl+Shift+T` |
| Toggle typewriter scrolling | `Ctrl+Shift+Y` |
| Fullscreen | `F11` (desktop) |
| Word / line / page navigation | `Ctrl+←/→`, `Shift+arrows`, `Ctrl+Home/End`, `Home/End`, `PageUp/Down` |

## Project layout

```
core/                UI-agnostic Kotlin engine (jvmCommonMain + desktopTest)
  Text.kt            Grapheme, TextDocument, EditSession, DocumentStore, DocumentStats
  Layout.kt          WrapEngine, FontScaler, EditorLayoutEngine, VisualDocument, ViewportMath
  Theming.kt         ColorSchemes, AppSettings, VersionDisplay
  Lexicon.kt         JsonLexicon (Greek Wiktionary), WordNetLexicon, CombinedLexicon
  SpellCheck.kt      Hunspell-compatible dictionary checker + misspelling scanner
  SpeechLogic.kt     SpeechText helpers + live VAD SttService (coroutines/Channel)
composeApp/          Compose Multiplatform UI + Android and desktop entry points
  jvmCommonMain/     App, EditorView (custom editor), Theme, Platform/Speech contracts
  androidMain/       MainActivity (SAF, clipboard, assets), AndroidSpeechController (AudioRecord/AudioTrack)
  desktopMain/       Main (Compose Window), DesktopPlatform (AWT dialogs/clipboard), DesktopSpeechController (Java Sound)
  src/androidMain/res/mipmap-* — launcher icon
speech/              Vendored Athina speech libraries
  core/              PcmAudio, Resampler, WavCodec, EnergyVad, TextChunker, SpeechLanguages
  stt/               CohereSpeechRecognizer + JNI bridge over transcribe.cpp
  tts/               SupertonicSynthesizer (ONNX Runtime)
resources/common/    data/ (lexicons, dictionaries, licenses) + app icons
docs/                screenshots
scripts/             build-local.sh
.github/workflows/   ci.yml + release.yml (Linux, Windows, Android artifacts + GitHub Release)
```

## Building

Prerequisites: JDK 21 for Gradle (JDK 17+ with `jpackage` for desktop packages),
Android SDK + NDK 27.x + CMake for Android, cmake/g++ for desktop native STT.

```bash
# Core unit tests
./gradlew :core:desktopTest

# Android debug APK
bash speech/stt/scripts/build-native.sh android arm64-v8a
./gradlew :composeApp:assembleDebug
# -> composeApp/build/outputs/apk/debug/composeApp-debug.apk

# Linux packages (needs jpackage + fakeroot/dpkg)
bash speech/stt/scripts/build-native.sh desktop
./gradlew :composeApp:packageDeb :composeApp:createDistributable
# -> composeApp/build/compose/binaries/main/deb/molibi_<ver>-1_amd64.deb
# -> composeApp/build/compose/binaries/main/app/Molibi/

# Local release script (Android + Linux)
./scripts/build-local.sh
```

`speech/stt/scripts/build-native.sh` builds `transcribe.cpp` (pinned commit
`fcdf11ce...`, cloned into `.cache/` if needed) and the JNI wrapper
`libcohere_jni.so`. On Windows the JNI bridge is skipped at build time; TTS,
editor, spell check and dictionaries work, while dictation reports that the native
bridge is unavailable.

## Speech models

Models are large and are **not** committed. Put them in:

- **Android:** app storage (`files/models/` for debug builds via `run-as`, or
  `/sdcard/Android/data/gr.molibi.editor/files/models/` for release builds with
  `adb push` followed by `adb shell chmod -R 777 /sdcard/Android/data/gr.molibi.editor/files/models`),
  or the device's `Documents/Molibi/models/` folder. Android reads the int8 Supertonic export.
- **Desktop:** `resources/common/models/` (bundled app resources),
  `~/.config/Molibi/models/`, or `../editor/data/models` (development checkout).
- **Overrides:** `MOLIBI_STT_MODEL=/path/cohere-nano-Q8_0.gguf`,
  `MOLIBI_TTS_DIR=/path/supertonic-3-int8` (or `supertonic-3`).

Expected layouts:

```
models/cohere-nano/cohere-nano-Q8_0.gguf             # Cohere Transcribe 2 Nano Q8_0 (~528 MB)
models/supertonic-3-int8/                            # flat int8 export (~141 MB)
  duration_predictor.int8.onnx  text_encoder.int8.onnx
  vector_estimator.int8.onnx    vocoder.int8.onnx
  tts.json  unicode_indexer.json  voice_styles/*.json
models/supertonic-3/                                 # upstream fp32 layout (~383 MB)
  onnx/*.onnx  onnx/tts.json  onnx/unicode_indexer.json  voice_styles/*.json
```

Local test paths used during development (from the sibling LocalSpeechRecognition
workspace):

```bash
MOLIBI_STT_MODEL=/home/tkleisas/Projects/LocalSpeechRecognition/models/cohere-nano/cohere-nano-Q8_0.gguf \
MOLIBI_TTS_DIR=/home/tkleisas/Projects/LocalSpeechRecognition/models/tts/supertonic-3-int8 \
./gradlew :composeApp:run
```

## CI/CD & releases

- **CI** (`.github/workflows/ci.yml`): core tests + desktop compile on every push/PR.
- **Release** (`.github/workflows/release.yml`): on a `v*` tag (or manual dispatch)
  builds in parallel:
  - Android release APK (arm64-v8a, signed with the release key from
    `~/.molibi/release.keystore` / repository secrets, or the debug keystore fallback),
  - Linux `.deb` + portable app-image `.tar.gz`,
  - Windows portable `.zip` + best-effort `.msi`,
  - publishes all artifacts on the GitHub Release with generated notes.
- **Android signing key:** the release keystore lives in `~/.molibi/release.keystore`
  with credentials in `~/.molibi/keystore.properties` (both `chmod 600`; gitignored).
  Local release builds pick it up automatically. For CI, the same keystore and
  credentials are stored as repository secrets (`MOLIBI_KEYSTORE_BASE64`,
  `MOLIBI_KEYSTORE_PASSWORD`, `MOLIBI_KEY_ALIAS`, `MOLIBI_KEY_PASSWORD`).
- Version and short commit hash are embedded at build time from the nearest git tag
  (`-PappVersion=vX.Y.Z` override supported). Tag a release with:

```bash
git tag -a v0.7.0 -m "μολύβι v0.7.0 — Kotlin/Compose Multiplatform port"
git push origin v0.7.0
```

## Data licenses & attribution

See `resources/common/data/LICENSES.md` and the in-app About dialog:

- Greek/English spell dictionaries — LibreOffice dictionaries (LGPL/MPL, SCOWL)
- Greek lexicon — Greek Wiktionary (CC BY-SA 4.0)
- English dictionary/thesaurus — WordNet 3.1, Princeton University
- Cohere Transcribe 2 Nano — Apache-2.0 (Cohere Labs)
- transcribe.cpp — MIT (handy-computer)
- Supertonic 3 — model weights OpenRAIL-M (Supertone Inc.), runtime/example code MIT
- ONNX Runtime — MIT; Compose Multiplatform / Skiko — Apache-2.0
