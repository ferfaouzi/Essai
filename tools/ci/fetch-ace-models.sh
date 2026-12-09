#!/usr/bin/env bash
# Downloads the four ACE-Step 1.5 model files the app downloads (same names, sizes and SHA-256 as AceStep.kt).
# Usage: fetch-ace-models.sh <dir>
set -euo pipefail
dir=${1:?dir}; mkdir -p "$dir"
url=https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/resolve/main
while read -r name sha; do
  f="$dir/$name"
  if [ ! -f "$f" ] || [ "$(sha256sum "$f" | cut -d' ' -f1)" != "$sha" ]; then
    curl -fL --retry 5 -o "$f.part" "$url/$name" && mv "$f.part" "$f"
  fi
  [ "$(sha256sum "$f" | cut -d' ' -f1)" = "$sha" ] || { echo "checksum mismatch: $name"; exit 1; }
  echo "ok $name"
done <<'LIST'
Qwen3-Embedding-0.6B-Q8_0.gguf 972f23255e46adfe744a0eb9a0039f3c63988f65753b0968d776e8b27168c321
acestep-5Hz-lm-0.6B-Q8_0.gguf bdaf9e292d4470f31c19cafeaca1b74936a114667e3a85e5d33b65247e9908ec
acestep-v15-turbo-Q4_K_M.gguf 55b4d8514850f3d0f82536f37e99673aaf48df802b5ae5b153eea32a2e2daa5e
vae-BF16.gguf 0599862ac5d15cd308e1d2e368373aea6c02e25ebd1737ad4a4562a0901b0ef8
LIST
