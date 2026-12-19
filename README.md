# VideoTranscriber

Offline audio/video transcription and subtitle generation for **Linux**, **Windows**
and **Android**, built with Kotlin / Compose Multiplatform on top of
**Cohere Transcribe 2 Nano** (GGUF via `transcribe.cpp` + JNI).

Pick an audio or video file, detect speech with **Silero VAD**, transcribe each
speech segment with word-level timestamps, and export:

- **Plain transcript** (`.txt`) — paragraphs grouped by pauses and length
- **Transcript with timestamps** (`.timestamps.txt`) — `[HH:MM:SS.mmm --> HH:MM:SS.mmm] text`
- **SRT subtitles** (`.srt`) — balanced cues (≤ 2 lines, ~42 chars/line, ≤ 6 s) split at
  punctuation and pauses
- **JSON** (`.json`) — full text, per-segment and per-word timestamps, cues and stats

Everything runs on-device; no network is needed for transcription.

![VideoTranscriber desktop](docs/screenshot-desktop.png)
![VideoTranscriber Android](docs/screenshot-android.png)

## Features

- **Cohere Transcribe 2 Nano** (450M, Q8_0 ~528 MB): 14 languages (`en`, `el`, `fr`,
  `de`, `it`, `es`, `pt`, `nl`, `pl`, `zh`, `ja`, `ko`, `vi`, `ar`), auto language mode,
  verbatim and clean transcript styles.
- **Speech detection first:** Silero VAD v6.2 (~1 MB, neural) segments the audio so only
  speech is sent to the recognizer; if the VAD model is absent an energy VAD with
  automatic noise-floor calibration is used instead. Both can also be selected explicitly.
- **Word timestamps:** Cohere's word boundary head gives 10 ms-resolution word timings;
  absolute times are reconstructed by adding each VAD segment's offset, then grouped
  into balanced subtitle cues.
- **Media decoding:** WAV files are decoded natively. On desktop, any other audio or
  video container (MP3, M4A, FLAC, OGG, MP4, MKV, MOV, WebM, …) is decoded through
  `ffmpeg`; on Android the platform `MediaExtractor`/`MediaCodec` decoders are used
  (no ffmpeg required).
- **Three front ends from one core:** CLI (`videotranscriber`), Kotlin library
  (`core`), and Compose Multiplatform UI for desktop and Android.
- **Ready-to-run releases:** release packages bundle the model weights, and desktop
  packages bundle a static LGPL `ffmpeg`.

## Repository layout

```
core/                  Transcription pipeline library (Kotlin Multiplatform, JVM + Android)
  TranscriptionPipeline.kt   decode -> VAD -> per-segment ASR -> absolute words -> cues
  CueBuilder.kt              balanced subtitle cue splitting (DP partitioner)
  Formatters.kt              plain / timestamps / SRT / JSON output
  Segmenters.kt              Silero VAD segmenter + adaptive energy VAD fallback
  MediaDecoding.kt           WAV decoder, ffmpeg locator/runner (desktop)
  AndroidMediaDecoder.kt     MediaExtractor + MediaCodec decoder (Android)
  ModelLocator.kt            model discovery (explicit path, env vars, data dirs, app resources)
  VideoTranscriberEngine.kt  high-level engine owning loaded models
cli/                   JVM command-line tool + installDist packaging
composeApp/            Compose Multiplatform UI (desktop + Android entry points)
speech/core/           Vendored Athina speech-core (PCM, WAV, resampler, energy VAD, ...)
speech/stt/            Vendored + extended speech-stt: Cohere JNI, Silero VAD JNI, native build scripts
scripts/               fetch-models.sh, fetch-ffmpeg.sh, build-local.sh
resources/common/      App icons (and bundled models/ffmpeg when fetched; gitignored)
.github/workflows/     CI (Linux/Windows/Android) and release packaging
```

## Quick start

### 1. Get the models

```bash
./scripts/fetch-models.sh
```

This puts the weights in `models/` (gitignored):

| File | Size | License |
|---|---|---|
| `models/cohere-nano/cohere-nano-Q8_0.gguf` | ~528 MB | Apache-2.0 (CohereLabs / `handy-computer` GGUF) |
| `models/silero-vad-v6.2-F32.gguf` | ~1 MB | MIT (Silero Team / `handy-computer` GGUF) |

If a sibling `LocalSpeechRecognition` checkout already has the Cohere GGUF it is
linked instead of downloaded. On Windows download the files manually into `models/`
(or run the script from Git Bash); see **Model discovery** below.

For non-WAV input on Linux/Windows you also need `ffmpeg` in `PATH`, or bundle one:

```bash
./scripts/fetch-ffmpeg.sh          # linux or windows: static LGPL build -> resources/common/bin
```

### 2. CLI

```bash
# Build the distribution (or use a release archive)
./gradlew :cli:installDist
export JAVA_HOME=/path/to/jdk-17+   # only needed if java is not on PATH

# Plain transcript -> movie.txt next to the input
cli/build/install/videotranscriber/bin/videotranscriber movie.mp4

# SRT subtitles in Greek
cli/build/install/videotranscriber/bin/videotranscriber movie.mp4 --format srt --lang el -o movie.srt

# Timestamped transcript to stdout, clean style, energy VAD
cli/build/install/videotranscriber/bin/videotranscriber talk.m4a -f timestamps --clean --vad energy --stdout
```

```
Usage: videotranscriber <input-audio-or-video> [options]

  -o, --output PATH        output file (default: <input-name>.<ext> next to the input)
  -f, --format FORMAT      plain | timestamps | srt | json  (default: plain)
      --stdout             print the result to stdout instead of writing a file
  -q, --quiet              suppress progress and summary output
  -l, --lang CODE          auto, en, el, fr, de, it, es, pt, nl, pl, zh, ja, ko, vi, ar (default: auto)
      --clean | --verbatim transcript style
  -m, --model PATH         Cohere GGUF file or directory (default: auto-discover)
      --vad-model PATH     Silero VAD GGUF file or directory (default: auto-discover)
      --vad BACKEND        auto | silero | energy (default: auto: Silero, else energy fallback)
  -t, --threads N          inference threads (default: 2-4 depending on CPU cores)
      --max-line-chars N   subtitle line width (default: 42)
      --max-cue-ms N       maximum subtitle cue duration (default: 6000)
      --ffmpeg PATH        ffmpeg binary for non-WAV files (default: bundled or PATH)
  -h, --help / --version
```

Progress and timing summary go to stderr; without `--stdout` the tool prints the written
file path to stdout. Example output for a 38 s Greek video (17× real time on a laptop CPU):

```
1
00:00:00,940 --> 00:00:04,860
Αρχικά, η εκπομπή παρουσιαζόταν
αποκλειστικά στον μακρόβιο

2
00:00:05,230 --> 00:00:09,190
διαδικτυακό ραδιοφωνικό
σταθμό Toginet Radio,
...
```

### 3. Library

```kotlin
val model = ModelLocator.findCohere() ?: error("Cohere model not found")
val engine = VideoTranscriberEngine(
    cohereModelFile = model,
    sileroModelFile = ModelLocator.findSileroVad(),
    decoder = DesktopMediaDecoder(),          // or AndroidMediaDecoder() on Android
)
engine.use {
    val result = engine.transcribe(
        File("movie.mp4"),
        TranscriptionOptions(language = "el", clean = false, format = OutputFormat.SRT),
    ) { progress -> println(progress.message) }
    File("movie.srt").writeText(result.render(OutputFormat.SRT))
    println(result.segments)   // absolute-time segments and words
}
```

`TranscriptionPipeline` accepts any `MediaDecoder`, `SpeechSegmenter` and
`DetailedSpeechRecognizer`, which makes the stages easy to test or reuse.

### 4. Desktop UI

```bash
# Run from source (uses ./models and ffmpeg from PATH, or bundled copies under resources/)
./gradlew :composeApp:run

# Package Linux .deb + portable app image (add -PbundleModels=true to ship weights)
./gradlew :composeApp:packageDeb :composeApp:createDistributable -PbundleModels=true

# Windows: portable app image + MSI
./gradlew :composeApp:createDistributable :composeApp:packageMsi -PbundleModels=true
```

The desktop app picks a file with the native file dialog, lets you choose language,
transcript style (Verbatim/Clean), output format and VAD backend, shows live progress,
previews the output in any format, then copies or saves it. Settings are stored in
`~/.config/VideoTranscriber/settings.properties` (`%APPDATA%\VideoTranscriber` on Windows).

### 5. Android

```bash
# Slim debug APK (~31 MB, no weights)
./gradlew :composeApp:assembleDebug

# Bundled debug APK (~560 MB, weights unpacked to app storage on first launch)
./gradlew :composeApp:assembleDebug -PbundleModels=true
adb install -r composeApp/build/outputs/apk/debug/composeApp-debug.apk
```

- The **bundled** APK carries `cohere-nano-Q8_0.gguf` and `silero-vad-v6.2-F32.gguf` as
  uncompressed assets and copies them into `files/models/` on first launch.
- For the **slim** APK, tap **Import…** in the app to pick the GGUF files (copied to
  `files/models/`), or push them ahead of time:

  ```bash
  adb push cohere-nano-Q8_0.gguf /sdcard/Android/data/com.tkleisas.videotranscriber/files/models/
  adb push silero-vad-v6.2-F32.gguf /sdcard/Android/data/com.tkleisas.videotranscriber/files/models/
  ```

- Files are chosen with the system picker (audio/* and video/*), decoded with
  `MediaExtractor`/`MediaCodec`, transcribed on-device, and saved with the system
  "create document" dialog. Only `arm64-v8a` native libraries are built.
- No storage permissions are required.

## Model discovery

Both the CLI and UI search for models in this order:

1. Explicit path: `--model` / `--vad-model` (CLI), the **Change…/Import…** button (UI), or
   the path saved in `settings.properties`
2. Environment variables: `COHERE_MODEL` / `VIDEOTRANSCRIBER_COHERE_MODEL`,
   `SILERO_VAD_MODEL` / `VIDEOTRANSCRIBER_VAD_MODEL`,
   `VIDEOTRANSCRIBER_MODELS_DIR`; system properties `videotranscriber.model` /
   `videotranscriber.vadModel`
3. Bundled app resources (`<app resources>/models`, e.g. release packages)
4. `./models`, `./resources/common/models`, and the jar/executable-relative `models/`
   directory (CLI distribution layout)
5. User data directories:
   - Linux: `~/.config/VideoTranscriber/models`, `~/.local/share/videotranscriber/models`
   - Windows: `%APPDATA%\VideoTranscriber\models`, `%LOCALAPPDATA%\VideoTranscriber\models`
   - Android: `files/models`, external `Android/data/com.tkleisas.videotranscriber/files/models`

Inside a model directory the expected layout is
`cohere-nano/cohere-nano-Q8_0.gguf` and `silero-vad-v6.2-F32.gguf`; flat files and
other quantizations (`cohere-nano-Q4_K_M.gguf`, `cohere-nano-Q6_K.gguf`) are also found.

`ffmpeg` lookup order: `--ffmpeg`, `VIDEOTRANSCRIBER_FFMPEG`, bundled app resources
(`bin/ffmpeg`), CLI distribution `bin/ffmpeg`, then `PATH`. If a bundled binary lost its
executable bit (Compose app resources, read-only installs), it is repaired or copied to
`~/.cache/VideoTranscriber/tools/` automatically.

## Building & testing

Prerequisites:

- JDK 21 for Gradle (JDK 17+ to run the CLI; the desktop/Android apps bundle their own
  runtime). Native JNI headers require a full JDK, not a JRE.
- Linux: `cmake`, `g++`/`make` (builds transcribe.cpp + the JNI wrapper)
- Windows: Visual Studio 2022 Build Tools (MSVC) + CMake (the JNI wrapper is built by
  `speech/stt/scripts/build-native.ps1`; Gradle invokes it automatically on Windows)
- Android: Android SDK with `platforms;android-36`, `build-tools;36.0.0`,
  `ndk;27.2.12479018`, `cmake;3.22.1` (set `ANDROID_SDK_ROOT` or `local.properties`)
- `transcribe.cpp` is cloned at commit `fcdf11ce…` into `.cache/` on first native build
  unless `TRANSCRIBE_CPP_DIR` points to a checkout.

```bash
./gradlew :libs:speech-core:desktopTest :libs:speech-stt:desktopTest :core:desktopTest
./gradlew :cli:installDist :composeApp:compileKotlinDesktop
./gradlew :composeApp:assembleDebug           # Android debug APK
./scripts/build-local.sh                      # tests + CLI + desktop packages + Android APK
./scripts/build-local.sh --bundle             # same with models/ and bundled ffmpeg
```

Tests (44 on desktop):

- `speech-core` 9: WAV decode/encode, resampler, G.711, energy VAD, text chunker
- `speech-stt` 4: missing-model validation, bundled resource path per OS, Silero VAD and
  detailed word-timestamp transcription against the real models when present in `models/`
- `core` 31: cue splitting (sentence/pause/duration/width limits, balanced partitioner,
  min-duration capping, CJK/punctuation joining), formatters (SRT, timestamped, plain,
  JSON), model discovery, pipeline with fake engine (absolute word offsets, fallback
  words, no-speech, language/clean options, progress), energy VAD (adaptive threshold,
  resampling), WAV/ffmpeg media decoding and bundled-tool permission repair

Note: when `models/` (and a sibling FLEURS sample clip) are absent, the two real-model
speech tests return early instead of failing; CI without weights still exercises the JNI
build/link path.

## Release packages (ready to run)

Pushing a `v*` tag (or manual dispatch) runs `.github/workflows/release.yml`, which
builds and publishes:

| Artifact | Contents |
|---|---|
| `VideoTranscriber-<ver>-linux-x64.tar.gz` | Portable desktop app image with bundled runtime, weights and static `ffmpeg` |
| `VideoTranscriber-<ver>-linux-amd64.deb` | Debian package with bundled runtime, weights and static `ffmpeg` |
| `videotranscriber-<ver>-linux-x64-cli.tar.gz` | CLI distribution (`bin/videotranscriber`, `models/`, `bin/ffmpeg`); needs Java 17+ |
| `VideoTranscriber-<ver>-windows-x64.zip` | Portable Windows app image with bundled runtime, weights, JNI DLL and `ffmpeg.exe` |
| `VideoTranscriber-<ver>-windows-x64.msi` | Windows installer (best effort; requires WiX on the runner) |
| `videotranscriber-<ver>-windows-x64-cli.zip` | Windows CLI distribution; needs Java 17+ |
| `VideoTranscriber-<ver>-android-arm64-v8a.apk` | Signed APK with bundled weights (unpacked on first launch) |
| `VideoTranscriber-<ver>-android-arm64-v8a-slim.apk` | Signed APK without weights (import or push models) |

Android release signing uses the repository secrets `VIDEOTRANSCRIBER_KEYSTORE_BASE64`,
`VIDEOTRANSCRIBER_KEYSTORE_PASSWORD`, `VIDEOTRANSCRIBER_KEY_ALIAS`,
`VIDEOTRANSCRIBER_KEY_PASSWORD` (or `~/.videotranscriber/keystore.properties` locally);
without them a debug keystore fallback is used.

## How it works

```
media file ──► MediaDecoder ──► 16 kHz mono float PCM
                                      │
                        Silero VAD (or energy fallback)
                                      │  speech spans with sample offsets
                                      ▼
                 for each span: CohereSpeechRecognizer.transcribeDetailed(
                     span PCM, language, style, timestamps = WORD)
                                      │  word t0/t1 relative to the span
                                      ▼
                 add span offset -> absolute timed words/segments
                                      │
                         CueBuilder (sentence/pause units,
                         balanced DP splitter, timing normalization)
                                      │
           plain .txt │ timestamped .txt │ .srt subtitles │ .json
```

The JNI wrapper (`speech/stt/native/cohere_jni.cpp`) exposes both transcribe.cpp APIs
used here: ASR with granular timestamps (`nativeTranscribeDetailed`) and the VAD role
(`nativeVadLoad` / `nativeVadRun`). The native library is bundled into the desktop jar
as a resource (`/native/linux-x64/libcohere_jni.so` or `/native/windows-x64/cohere_jni.dll`)
and into the Android APK as `libcohere_jni.so` (`arm64-v8a`), and loaded automatically.

## Limitations

- Windows builds are wired through MSVC scripts + CI but were not run locally during
  development (Linux and a real Android 15 device were used for end-to-end testing).
- Android supports `arm64-v8a` only; the emulator x86_64 ABI needs a separate native build.
- The CLI distribution needs a Java 17+ runtime; desktop app packages bundle their own.
- Cohere's auto language mode does not report the detected language; the result's
  language is only inferred for Greek, otherwise it stays "Auto".
- Long media is processed sequentially segment by segment (the native session is
  single-threaded); typical speed is 10–20× real time on a laptop CPU, ~1× on a low-end
  phone including model load and decoding.
- Speaker diarization, translation, batch folders, and SRT styling are not implemented.
- Weights are not stored in git; only release packages include them.

## License

VideoTranscriber is free software licensed under the **GNU General Public License
v3.0 (GPL-3.0)** — see `LICENSE` and `NOTICE`. The vendored `speech-core`/`speech-stt`
libraries were written by the same author and are distributed here under GPL-3.0.
Third-party components, model weights and bundled tools keep their own licenses
(MIT, Apache-2.0, LGPL — all GPL-3.0 compatible); see `THIRD_PARTY_NOTICES.md`.
