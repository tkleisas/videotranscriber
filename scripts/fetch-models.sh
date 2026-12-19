#!/usr/bin/env bash
# Downloads the offline model weights into ./models (gitignored).
#   models/cohere-nano/cohere-nano-Q8_0.gguf   Cohere Transcribe 2 Nano, Q8_0 (~528 MB, Apache-2.0)
#   models/silero-vad-v6.2-F32.gguf            Silero VAD v6.2 (~1 MB, MIT)
# If a local Cohere GGUF exists in a sibling LocalSpeechRecognition checkout it is
# symlinked instead of downloading.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODELS="$ROOT/models"
COHERE_URL="https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q8_0.gguf"
SILERO_URL="https://huggingface.co/handy-computer/silero-vad-v6.2-gguf/resolve/main/silero-vad-v6.2-F32.gguf"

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
    ln -sf "$(readlink -f "$local_src")" "$cohere"
    echo "Linked $cohere -> $(readlink -f "$local_src")"
  else
    echo "Downloading Cohere Transcribe 2 Nano Q8_0 (~528 MB)..."
    curl -L --fail --retry 3 -o "$cohere.part" "$COHERE_URL"
    mv "$cohere.part" "$cohere"
  fi
fi

vad="$MODELS/silero-vad-v6.2-F32.gguf"
if [ ! -f "$vad" ]; then
  echo "Downloading Silero VAD v6.2 (~1 MB)..."
  curl -L --fail --retry 3 -o "$vad.part" "$SILERO_URL"
  mv "$vad.part" "$vad"
fi

echo "Models ready:"
ls -la "$cohere" "$vad"
