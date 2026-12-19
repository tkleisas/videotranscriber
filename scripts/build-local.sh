#!/usr/bin/env bash
# Local build helper: runs tests, builds the CLI distribution, desktop packages
# (when jpackage is available) and the Android debug APK (when an Android SDK is
# present).
#   scripts/build-local.sh            # no bundled weights
#   scripts/build-local.sh --bundle   # bundle ./models and resources/common/bin
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

BUNDLE_FLAG=""
if [ "${1:-}" = "--bundle" ]; then
  BUNDLE_FLAG="-PbundleModels=true"
fi

export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
chmod +x gradlew speech/stt/scripts/build-native.sh scripts/*.sh 2>/dev/null || true

./gradlew :libs:speech-core:desktopTest :libs:speech-stt:desktopTest :core:desktopTest --console=plain
./gradlew :cli:installDist :composeApp:compileKotlinDesktop --console=plain $BUNDLE_FLAG
echo "CLI distribution: $ROOT/cli/build/install/videotranscriber"

if [ -x "${JAVA_HOME:-/nonexistent}/bin/jpackage" ] || command -v jpackage >/dev/null 2>&1; then
  if ./gradlew :composeApp:packageDeb :composeApp:createDistributable --console=plain $BUNDLE_FLAG; then
    echo "Desktop packages: $ROOT/composeApp/build/compose/binaries/main"
  else
    echo "Desktop packaging failed (jpackage/fakeroot missing?)" >&2
  fi
fi

if [ -d "$ANDROID_SDK_ROOT" ]; then
  ./gradlew :composeApp:assembleDebug --console=plain $BUNDLE_FLAG
  echo "Android APK: $ROOT/composeApp/build/outputs/apk/debug/composeApp-debug.apk"
fi
