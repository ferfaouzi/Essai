#!/usr/bin/env bash
# Runs the app's real prompts and grammars (exported by OfflineWriterTest) through the same C++ engine on Linux,
# so every CI run shows what the bundled model writes and how fast. Usage: llm-smoke.sh <model.gguf> <prompt_dir>
set -euo pipefail
MODEL="$1"; DIR="$2"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
COMMIT=$(grep -oE '[0-9a-f]{40}' "$ROOT/android/llm/src/main/cpp/CMakeLists.txt" | head -1)
SRC="$RUNNER_TEMP/llama.cpp"
if [ ! -d "$SRC/.git" ]; then
  git init -q "$SRC" && git -C "$SRC" remote add origin https://github.com/ggml-org/llama.cpp
  git -C "$SRC" fetch -q --depth 1 origin "$COMMIT" && git -C "$SRC" checkout -q FETCH_HEAD
fi
cmake -S "$ROOT/tools/llm-cli" -B "$RUNNER_TEMP/llm-cli" -DLLAMA_SRC_DIR="$SRC" -DCMAKE_BUILD_TYPE=Release > /dev/null
cmake --build "$RUNNER_TEMP/llm-cli" -j"$(nproc)" > /dev/null
for p in "$DIR"/*.prompt.txt; do
  name=$(basename "$p" .prompt.txt)
  echo "================ $name ================"
  "$RUNNER_TEMP/llm-cli/llm_cli" "$MODEL" "$p" "$DIR/$name.grammar.txt" 1100 11
done
