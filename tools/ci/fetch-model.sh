#!/usr/bin/env bash
# Downloads the on-device lyrics model (Qwen3-1.7B, Q4_K_M GGUF, Apache 2.0) once, checks its SHA-256 against the
# value Hugging Face publishes for the file, and places it where the offline edition packages it.
# Usage: fetch-model.sh <cache_dir> <abi> [<abi>...]
set -euo pipefail
REPO="unsloth/Qwen3-1.7B-GGUF"
FILE="Qwen3-1.7B-Q4_K_M.gguf"
CACHE="${1:?cache dir}"; shift
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
mkdir -p "$CACHE"
EXPECTED=$(curl -sfL "https://huggingface.co/api/models/$REPO/tree/main" | python3 -c "
import json,sys
for f in json.load(sys.stdin):
    if f['path'] == '$FILE': print(f['lfs']['oid'])")
[ -n "$EXPECTED" ] || { echo "cannot read the model checksum from Hugging Face"; exit 1; }
if [ ! -f "$CACHE/$FILE" ] || [ "$(sha256sum "$CACHE/$FILE" | cut -d' ' -f1)" != "$EXPECTED" ]; then
  curl -fL --retry 5 -o "$CACHE/$FILE.part" "https://huggingface.co/$REPO/resolve/main/$FILE"
  mv "$CACHE/$FILE.part" "$CACHE/$FILE"
fi
ACTUAL=$(sha256sum "$CACHE/$FILE" | cut -d' ' -f1)
[ "$ACTUAL" = "$EXPECTED" ] || { echo "checksum mismatch: $ACTUAL != $EXPECTED"; exit 1; }
head -c 4 "$CACHE/$FILE" | grep -q GGUF || { echo "not a GGUF file"; exit 1; }
echo "model ok: $FILE $(stat -c %s "$CACHE/$FILE") bytes sha256=$ACTUAL"
for ABI in "$@"; do
  DST="$ROOT/android/app/src/offline/jniLibs/$ABI"
  mkdir -p "$DST"
  ln -f "$CACHE/$FILE" "$DST/libaimm_model.so" 2>/dev/null || cp "$CACHE/$FILE" "$DST/libaimm_model.so"
done
echo "MODEL_PATH=$CACHE/$FILE" >> "${GITHUB_ENV:-/dev/null}"
