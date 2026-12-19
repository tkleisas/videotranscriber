#!/usr/bin/env bash
# Downloads the offline model weights into ./models (gitignored).
#   models/cohere-nano/cohere-nano-Q8_0.gguf   Cohere Transcribe 2 Nano, Q8_0 (~528 MB, Apache-2.0)
#   models/silero-vad-v6.2-F32.gguf            Silero VAD v6.2 (~1 MB, MIT)
# If a local Cohere GGUF exists in a sibling LocalSpeechRecognition checkout it is
# symlinked instead of downloading. Downloads retry with backoff to tolerate
# transient HTTP 429 rate limits on shared CI IPs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODELS="$ROOT/models"
COHERE_URL="https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q8_0.gguf"
SILERO_URL="https://huggingface.co/handy-computer/silero-vad-v6.2-gguf/resolve/main/silero-vad-v6.2-F32.gguf"

download_with_retry() {
  local url="$1"
  local dest="$2"
  local label="$3"
  local attempt=1
  local max_attempts=8
  while [ "$attempt" -le "$max_attempts" ]; do
    echo "Downloading $label (attempt $attempt/$max_attempts)..."
    if curl -L --fail --connect-timeout 30 --retry 3 --retry-delay 5 -o "$dest.part" "$url"; then
      mv "$dest.part" "$dest"
      return 0
    fi
    rm -f "$dest.part"
    if [ "$attempt" -lt "$max_attempts" ]; then
      local wait_for=$(( attempt * 15 ))
      echo "Download failed (rate limit or network error); retrying in ${wait_for}s..." >&2
      sleep "$wait_for"
    fi
    attempt=$((attempt + 1))
  done
  echo "Failed to download $label from $url" >&2
  return 1
}

mkdir -p "$MODELS/cohere-nano"

cohere="$MODELS/cohere-nano/cohere-nano-Q8_0.gguf"
if [ ! -f "$cohere" ]; then
  local_src="${COHERE_MODEL_SOURCE:-}"
  if [ -z "$local_src" ]; then
    for cand in \
      "$ROOT/../LocalSpeechRecognition/models/cohere-nano/cohere-nano-Q8_0.gguf" \
      "$ROOT/../Projects/LocalSpeechRecognition/models/cohere-nano/cohere-nano-Q8_0.gguf" \
      "$HOME/Projects/LocalSpeechRecognition/models/cohere-nano/cohere-nano-Q8_0.gguf"; do
      if [ -f "$cand" ]; then
        local_src="$cand"
        break
      fi
    done
  fi
  if [ -n "$local_src" ] && [ -f "$local_src" ]; then
    ln -sf "$(readlink -f "$local_src")" "$cohere" 2>/dev/null || cp "$local_src" "$cohere"
    echo "Linked $cohere -> $(readlink -f "$local_src" 2>/dev/null || echo "$local_src")"
  else
    download_with_retry "$COHERE_URL" "$cohere" "Cohere Transcribe 2 Nano Q8_0 (~528 MB)"
  fi
fi

vad="$MODELS/silero-vad-v6.2-F32.gguf"
if [ ! -f "$vad" ]; then
  download_with_retry "$SILERO_URL" "$vad" "Silero VAD v6.2 (~1 MB)"
fi

echo "Models ready:"
ls -la "$cohere" "$vad"
