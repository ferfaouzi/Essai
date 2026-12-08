#!/usr/bin/env bash
# Downloads the four ACE-Step model files the app installs and checks them against the SHA-256 the app uses.
set -euo pipefail
dir=$1; mkdir -p "$dir"
root=$(cd "$(dirname "$0")/../.." && pwd)
src="$root/android/app/src/main/java/com/aimusicmaster/app/local/offline/AceStep.kt"
grep -oE 'ModelFile\("[^"]+", [0-9_]+, "[0-9a-f]{64}"\)' "$src" | sed -E 's/ModelFile\("([^"]+)", ([0-9_]+), "([0-9a-f]+)"\)/\1 \3/' | while read -r name sha; do
  [ -f "$dir/$name" ] || curl -fL --retry 5 -o "$dir/$name" "https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/resolve/main/$name"
  echo "$sha  $dir/$name" | sha256sum -c - || { rm -f "$dir/$name"; exit 1; }
done
ls -la "$dir"; df -h /
