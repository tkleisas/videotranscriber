#!/usr/bin/env bash
# Downloads a static LGPL ffmpeg binary into resources/common/bin
# (gitignored). Used for release packages so desktop builds are ready to run
# without a system ffmpeg. ffprobe is optional (only used for duration/progress
# hints); a system ffprobe is picked up automatically when present.
#   scripts/fetch-ffmpeg.sh [linux|windows]
# Defaults to the host platform.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/resources/common/bin"
TMP="$ROOT/.cache/ffmpeg-dl"

PLATFORM="${1:-}"
if [ -z "$PLATFORM" ]; then
  case "$(uname -s)" in
    Linux*) PLATFORM="linux" ;;
    MINGW*|MSYS*|CYGWIN*) PLATFORM="windows" ;;
    *) echo "Unsupported host platform for bundled ffmpeg: $(uname -s)" >&2; exit 2 ;;
  esac
fi

mkdir -p "$OUT" "$TMP"

if [ "$PLATFORM" = "linux" ]; then
  URL="https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-linux64-lgpl.tar.xz"
  ARCHIVE="$TMP/ffmpeg-linux.tar.xz"
  echo "Downloading static ffmpeg (Linux x64, LGPL)..."
  curl -L --fail --retry 3 -o "$ARCHIVE" "$URL"
  rm -rf "$TMP/linux" && mkdir -p "$TMP/linux"
  tar -xJf "$ARCHIVE" -C "$TMP/linux" --strip-components=1
  FFMPEG="$(find "$TMP/linux" -maxdepth 2 -type f -name ffmpeg | head -1)"
  if [ -z "$FFMPEG" ]; then
    echo "ffmpeg not found in archive" >&2
    exit 1
  fi
  cp "$FFMPEG" "$OUT/ffmpeg"
  chmod +x "$OUT/ffmpeg"
  rm -f "$OUT/ffprobe"
elif [ "$PLATFORM" = "windows" ]; then
  URL="https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-win64-lgpl.zip"
  ARCHIVE="$TMP/ffmpeg-win.zip"
  echo "Downloading static ffmpeg (Windows x64, LGPL)..."
  curl -L --fail --retry 3 -o "$ARCHIVE" "$URL"
  rm -rf "$TMP/win" && mkdir -p "$TMP/win"
  if command -v unzip >/dev/null 2>&1; then
    unzip -q "$ARCHIVE" -d "$TMP/win"
  elif command -v cygpath >/dev/null 2>&1; then
    powershell.exe -NoProfile -Command "Expand-Archive -Force -LiteralPath '$(cygpath -w "$ARCHIVE")' -DestinationPath '$(cygpath -w "$TMP/win")'"
  else
    echo "unzip (or PowerShell) is required to extract $ARCHIVE" >&2
    exit 1
  fi
  FFMPEG="$(find "$TMP/win" -type f -name ffmpeg.exe | head -1)"
  if [ -z "$FFMPEG" ]; then
    echo "ffmpeg.exe not found in archive" >&2
    exit 1
  fi
  cp "$FFMPEG" "$OUT/ffmpeg.exe"
  chmod +x "$OUT/ffmpeg.exe"
  rm -f "$OUT/ffprobe.exe"
else
  echo "Usage: $0 [linux|windows]" >&2
  exit 2
fi

echo "Bundled media tools ready in $OUT:"
ls -la "$OUT"
