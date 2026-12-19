#!/usr/bin/env bash
# Builds transcribe.cpp (if needed) and the Cohere/VAD JNI wrapper for Linux desktop or Android.
#   scripts/build-native.sh desktop
#   scripts/build-native.sh android arm64-v8a
# transcribe.cpp source: TRANSCRIBE_CPP_DIR env, a cached checkout, a sibling
# LocalSpeechRecognition checkout, otherwise cloned at the pinned commit.
set -euo pipefail

MODE="${1:-desktop}"
ABI="${2:-arm64-v8a}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MODULE_DIR/../.." && pwd)"
CACHE_DIR="$REPO_ROOT/.cache"
TRANSCRIBE_COMMIT="fcdf11ce393741db1bf7a84c9d3b6d74c6684866"
JOBS="$(nproc 2>/dev/null || echo 4)"

if [ -n "${TRANSCRIBE_CPP_DIR:-}" ] && [ -d "$TRANSCRIBE_CPP_DIR" ]; then
  TRANSCRIBE_SRC="$(cd "$TRANSCRIBE_CPP_DIR" && pwd)"
elif [ -d "$CACHE_DIR/transcribe.cpp" ]; then
  TRANSCRIBE_SRC="$CACHE_DIR/transcribe.cpp"
elif [ -d "$REPO_ROOT/../LocalSpeechRecognition/engines/transcribe.cpp" ]; then
  TRANSCRIBE_SRC="$(cd "$REPO_ROOT/../LocalSpeechRecognition/engines/transcribe.cpp" && pwd)"
elif [ -d "$REPO_ROOT/../Projects/LocalSpeechRecognition/engines/transcribe.cpp" ]; then
  TRANSCRIBE_SRC="$(cd "$REPO_ROOT/../Projects/LocalSpeechRecognition/engines/transcribe.cpp" && pwd)"
else
  mkdir -p "$CACHE_DIR"
  git clone --filter=blob:none --no-checkout https://github.com/handy-computer/transcribe.cpp.git "$CACHE_DIR/transcribe.cpp"
  git -C "$CACHE_DIR/transcribe.cpp" checkout "$TRANSCRIBE_COMMIT"
  TRANSCRIBE_SRC="$CACHE_DIR/transcribe.cpp"
fi
TRANSCRIBE_INCLUDE="$TRANSCRIBE_SRC/include"

resolve_java_home() {
  if [ -n "${JAVA_HOME:-}" ] && [ -d "$JAVA_HOME/include" ]; then
    echo "$JAVA_HOME"
    return 0
  fi
  if command -v javac >/dev/null 2>&1; then
    dirname "$(dirname "$(readlink -f "$(command -v javac)")")"
    return 0
  fi
  echo "JDK headers not found: set JAVA_HOME to a JDK." >&2
  return 1
}

build_transcribe_desktop() {
  local dir="$CACHE_DIR/desktop-transcribe"
  if [ -f "$dir/src/libtranscribe.a" ]; then
    return
  fi
  mkdir -p "$dir"
  cmake -S "$TRANSCRIBE_SRC" -B "$dir" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DGGML_NATIVE=ON \
    -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF -DTRANSCRIBE_BUILD_SHARED=OFF \
    -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF \
    -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF \
    -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF >/dev/null
  cmake --build "$dir" --target transcribe -j"$JOBS"
}

build_transcribe_android() {
  local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
  local ndk="$sdk/ndk/27.2.12479018"
  if [ ! -d "$ndk" ]; then
    ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
  fi
  if [ -z "$ndk" ] || [ ! -d "$ndk" ]; then
    echo "Android NDK not found under $sdk/ndk" >&2
    exit 1
  fi
  local dir="$CACHE_DIR/android-transcribe-$ABI"
  if [ -f "$dir/src/libtranscribe.a" ]; then
    return
  fi
  mkdir -p "$dir"
  cmake -S "$TRANSCRIBE_SRC" -B "$dir" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF \
    -DTRANSCRIBE_BUILD_SHARED=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF \
    -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_BUILD_TESTS=OFF \
    -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF \
    -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF >/dev/null
  cmake --build "$dir" --target transcribe -j"$JOBS"
}

if [ "$MODE" = "desktop" ]; then
  build_transcribe_desktop
  TRANS_DIR="$CACHE_DIR/desktop-transcribe"
  JNI_BUILD="$CACHE_DIR/wrapper-desktop"
  OUT="$MODULE_DIR/build/native-desktop/libcohere_jni.so"
  JAVA_HOME_RESOLVED="$(resolve_java_home)"
  JAVA_INC="$JAVA_HOME_RESOLVED/include"
  JAVA_INC2="${JAVA_INCLUDE_PATH2:-$JAVA_INC/linux}"
  cmake -S "$MODULE_DIR/native" -B "$JNI_BUILD" \
    -DCMAKE_BUILD_TYPE=Release \
    -DTRANSCRIBE_LIB_DIR="$TRANS_DIR" \
    -DTRANSCRIBE_INCLUDE_DIR="$TRANSCRIBE_INCLUDE" \
    -DJAVA_INCLUDE_PATH="$JAVA_INC" \
    -DJAVA_INCLUDE_PATH2="$JAVA_INC2" >/dev/null
  cmake --build "$JNI_BUILD" -j"$JOBS"
  mkdir -p "$(dirname "$OUT")"
  cp "$JNI_BUILD/libcohere_jni.so" "$OUT"
  echo "Built $OUT"
elif [ "$MODE" = "android" ]; then
  build_transcribe_android
  SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
  NDK="$SDK/ndk/27.2.12479018"
  if [ ! -d "$NDK" ]; then
    NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
  fi
  TRANS_DIR="$CACHE_DIR/android-transcribe-$ABI"
  JNI_BUILD="$CACHE_DIR/wrapper-android-$ABI"
  OUT="$MODULE_DIR/build/generated/jniLibs/$ABI/libcohere_jni.so"
  cmake -S "$MODULE_DIR/native" -B "$JNI_BUILD" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 \
    -DCMAKE_BUILD_TYPE=Release \
    -DTRANSCRIBE_LIB_DIR="$TRANS_DIR" \
    -DTRANSCRIBE_INCLUDE_DIR="$TRANSCRIBE_INCLUDE" >/dev/null
  cmake --build "$JNI_BUILD" -j"$JOBS"
  mkdir -p "$(dirname "$OUT")"
  cp "$JNI_BUILD/libcohere_jni.so" "$OUT"
  echo "Built $OUT"
else
  echo "Usage: $0 desktop | android [abi]" >&2
  exit 2
fi
