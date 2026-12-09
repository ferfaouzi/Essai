#!/usr/bin/env bash
# Usage: run.sh <baseline bin> <optimised bin> <models> <out>
set -uo pipefail
base=$1; opt=$2; models=$3; out=$4
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
b() { python3 "$here/ace_bench.py" --models "$models" --out "$out" "$@" || echo "FAILED: $*" | tee -a "$out/failures.txt"; }
cases=${BENCH_CASES:-"ar30:ar:30 fr30:fr:30 instr30:instrumental:30 ar120:ar:120"}
for c in $cases; do
  b --bin "$base" --label base-t4 --threads 4 "$c"
  [ "$opt" = - ] || b --bin "$opt" --label opt-t4 --threads 4 ${OPT_SYNTH_ARGS:+--synth-args "$OPT_SYNTH_ARGS"} ${OPT_REQUEST:+--request-extra "$OPT_REQUEST"} "$c"
done
# two threads: closest to the A15's two fast cores
b --bin "$base" --label base-t2 --threads 2 ar30:ar:30
[ "$opt" = - ] || b --bin "$opt" --label opt-t2 --threads 2 ${OPT_SYNTH_ARGS:+--synth-args "$OPT_SYNTH_ARGS"} ${OPT_REQUEST:+--request-extra "$OPT_REQUEST"} ar30:ar:30
python3 "$here/report.py" "$out/results.jsonl" | tee "$out/report.md" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
pip install -q numpy 2>/dev/null || pip install -q --break-system-packages numpy
echo "| different plans (the melody model's sampling differs between builds): not comparable | | |" | tee -a "$out/report.md"
python3 "$here/compare.py" "$out" | tee -a "$out/report.md" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
[ "$opt" = - ] || bash "$here/quality.sh" "$base" "$opt" "$models" "$out" | tee -a "$out/report.md" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
