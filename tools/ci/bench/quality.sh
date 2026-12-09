#!/usr/bin/env bash
# Same plan (melody codes) rendered by the engine before and after: the singing/decoder changes alone.
# A second render by the old engine gives the noise floor (how much two runs of the same engine differ).
# Usage: quality.sh <baseline bin> <optimised bin> <models> <out>
set -euo pipefail
base=$1; opt=$2; models=$3; out=$4
here=$(cd "$(dirname "$0")" && pwd)
for c in ar30 instr30; do
  plan="$out/base-t4-$c/song0.json"
  [ -f "$plan" ] || continue
  for v in base-again:$base opt-same-plan:$opt; do
    name=${v%%:*}; bin=${v#*:}
    d="$out/q-$c-$name"; mkdir -p "$d"; cp "$plan" "$d/song0.json"
    (cd "$d" && ACE_THREADS=4 "$bin/ace-synth" --models "$models" --request song0.json --vae-chunk 256 --vae-overlap 8 > synth.log 2>&1)
  done
  python3 "$here/compare.py" --pair "$out/base-t4-$c/song00.mp3" "$out/q-$c-base-again/song00.mp3" "$c: old engine twice"
  python3 "$here/compare.py" --pair "$out/base-t4-$c/song00.mp3" "$out/q-$c-opt-same-plan/song00.mp3" "$c: old vs new engine"
done
