#!/usr/bin/env bash
# Puts the remix studio's model files in the app (both editions) as lib<name>.so "libraries", so Android extracts
# them at install and the app reads them in place (no copy at first start):
#   libaimm_demucs.so  htdemucs_6s.onnx    stem separation (Demucs v4, MIT)
#   libaimm_notes.so   nmp.onnx            note recognition (Basic Pitch, Apache 2.0)
#   libaimm_sounds.so  GeneralUser-GS.sf2  instrument samples (GeneralUser GS v2.0.3, free licence)
# They come from this repository's release "remix-models-1" (made by .github/workflows/remix-models.yml), checksums
# verified. Also unpacks the reference stems for the JVM tests and prints REMIX_MODELS=<dir> for $GITHUB_ENV.
# Usage: fetch-remix-models.sh <cache dir> <abi> [abi...]
set -euo pipefail
dir=$1; shift
root=$(cd "$(dirname "$0")/../.." && pwd)
repo=${GITHUB_REPOSITORY:-ferfaouzi/Essai}
base="https://github.com/$repo/releases/download/remix-models-1"
mkdir -p "$dir"
declare -A sums=(
  [htdemucs_6s.onnx]=4b75f8e0d8c41b383566a685bea91de66a0beb387017a41773bccda3887ee7fc
  [nmp.onnx]=2c3c1d144bfa61ad236e92e169c13535c880469a12a047d4e73451f2c059a0ec
  [GeneralUser-GS.sf2]=9575028c7a1f589f5770fccc8cff2734566af40cd26ed836944e9a5152688cfe
)
for f in htdemucs_6s.onnx nmp.onnx GeneralUser-GS.sf2 ref-htdemucs_6s.tgz; do
  [ -s "$dir/$f" ] || curl -fsSL --retry 4 -o "$dir/$f" "$base/$f"
done
(cd "$dir" && for f in "${!sums[@]}"; do echo "${sums[$f]}  $f"; done | sha256sum -c -)
[ -d "$dir/ref-htdemucs_6s" ] || tar xzf "$dir/ref-htdemucs_6s.tgz" -C "$dir"
for abi in "$@"; do
  dest="$root/android/app/src/main/jniLibs/$abi"
  mkdir -p "$dest"
  cp "$dir/htdemucs_6s.onnx" "$dest/libaimm_demucs.so"
  cp "$dir/nmp.onnx" "$dest/libaimm_notes.so"
  cp "$dir/GeneralUser-GS.sf2" "$dest/libaimm_sounds.so"
  ls -la "$dest"
done
echo "REMIX_MODELS=$dir"
