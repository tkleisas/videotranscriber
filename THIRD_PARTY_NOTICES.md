# Third-party notices

VideoTranscriber's original source code and documentation are licensed under the
GNU General Public License, version 3 (GPL-3.0; see `LICENSE` and `NOTICE`). This file
lists third-party components that are included in, built by, or required to run the
project. Each component remains under its own license; nothing here changes those
terms. All listed third-party licenses are compatible with distributing the combined
work under GPL-3.0.

## Vendored code

| Component | License | Where / notes |
|---|---|---|
| **speech-core** and **speech-stt** (originally written by the same author for the Athina / LocalSpeechRecognition project) | GPL-3.0 as part of this repository (originally Apache-2.0) | Vendored under `speech/core` and `speech/stt`; `speech/stt` is extended here with word/segment timestamps and Silero VAD JNI bindings |

## Build-time source (not committed)

| Component | License | Where / notes |
|---|---|---|
| **transcribe.cpp** (handy-computer, release 0.6.0, commit `fcdf11ce393741db1bf7a84c9d3b6d74c6684866`) | MIT | Cloned into `.cache/transcribe.cpp` by `speech/stt/scripts/build-native.sh` / `build-native.ps1` (or taken from `TRANSCRIBE_CPP_DIR`); upstream: https://github.com/handy-computer/transcribe.cpp |
| **ggml** (part of the transcribe.cpp source tree) | MIT | Built as static libraries together with transcribe.cpp and linked into `libcohere_jni` |

## Runtime and build dependencies (resolved by Gradle)

| Component | License | Notes |
|---|---|---|
| **Kotlin** and **kotlinx.coroutines** | Apache-2.0 | Kotlin Multiplatform / JVM / Android |
| **Compose Multiplatform** and **Jetpack Compose / Material 3** | Apache-2.0 | Desktop (Linux, Windows) and Android UI |
| **AndroidX** (`core-ktx`, `activity-compose`) and Android Gradle Plugin | Apache-2.0 | Android app |
| **Gradle** (wrapper) | Apache-2.0 | Build tooling |

## Models (not committed; downloaded by `scripts/fetch-models.sh`)

| Model / asset | License / terms | Notes |
|---|---|---|
| **Cohere Transcribe 2 Nano** (`cohere-transcribe-2.0-nano-Q8_0.gguf`, saved as `cohere-nano-Q8_0.gguf`) | Apache-2.0 | Upstream: https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano ; GGUF conversion: https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf |
| **Silero VAD v6.2** (`silero-vad-v6.2-F32.gguf`) | MIT | Ported in transcribe.cpp (MIT); weights: https://huggingface.co/handy-computer/silero-vad-v6.2-gguf ; upstream Silero VAD by the Silero Team |

Release artifacts may bundle these weights so the packages run out of the box.
Their licenses permit redistribution with attribution and license notices.

## Media decoding tools

| Component | License | Notes |
|---|---|---|
| **FFmpeg / ffprobe** (static "lgpl" builds from https://github.com/BtbN/FFmpeg-Builds) | LGPL (per FFmpeg's license; the BtbN `-lgpl` builds avoid GPL-only components) | Not committed. `scripts/fetch-ffmpeg.sh` downloads a static FFmpeg build into `resources/common/bin/` for ready-to-run desktop/CLI release packages. FFmpeg source is available at https://ffmpeg.org and the build scripts at https://github.com/BtbN/FFmpeg-Builds. A system-installed `ffmpeg` on `PATH` can be used instead. |

Android uses the platform `MediaExtractor`/`MediaCodec` decoders and does not bundle
FFmpeg.
