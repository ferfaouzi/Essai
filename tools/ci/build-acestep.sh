#!/usr/bin/env bash
# Builds the ACE-Step singing engine (acestep.cpp, MIT) for Android as two static programs and places them in the
# offline flavour's jniLibs as libace_lm.so / libace_synth.so, so Android extracts them as executables.
# Usage: build-acestep.sh <work dir> <abi> [abi...]
set -euo pipefail
ACE_COMMIT=973517be024ff8b6bbd50e0adc9e308ab2ed71b3
work=$1; shift
root=$(cd "$(dirname "$0")/../.." && pwd)
NDK=${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}
[ -n "$NDK" ] || [ "$*" = host ] || { echo "no NDK"; exit 1; }
mkdir -p "$work"; cd "$work"
if [ ! -d acecpp/.git ]; then
  git clone --filter=blob:none https://github.com/ServeurpersoCom/acestep.cpp acecpp
fi
cd acecpp
git fetch --depth 1 origin $ACE_COMMIT 2>/dev/null || true
git checkout -q $ACE_COMMIT
git submodule update --init --depth 1 --recursive
# Thread count from the app (ACE_THREADS): on phones "logical cores / 2" would put half the work on slow cores.
python3 - <<'PY'
import re
p = "src/backend.h"
s = open(p).read()
old = "int n = (int) std::thread::hardware_concurrency() / 2;"
if old in s:
    s = s.replace(old, 'const char * env = getenv("ACE_THREADS");\n    int n = env ? atoi(env) : (int) std::thread::hardware_concurrency() / 2;')
    if "#include <cstdlib>" not in s:
        s = "#include <cstdlib>\n" + s
    open(p, "w").write(s)
else:
    raise SystemExit("backend.h changed: thread patch not applied")
PY
for abi in "$@"; do
  if [ "$abi" = host ]; then
    # Linux build on the CI machine, for timing the engine (ACE_HOST_FLAGS: e.g. the phone's instruction set)
    flags="${ACE_HOST_FLAGS:-}"
    cmake -B b-host -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF \
      -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" > cmake-host.log
    cmake --build b-host -j"$(nproc)" --target ace-lm ace-synth > build-host.log || { tail -50 build-host.log; exit 1; }
    mkdir -p "$work/host-bin" && cp b-host/ace-lm b-host/ace-synth "$work/host-bin/"
    continue
  fi
  flags=""; [ "$abi" = arm64-v8a ] && flags="-march=armv8.2-a+dotprod+fp16"
  cmake -B "b-$abi" -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM=android-29 -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF \
    -DGGML_NATIVE=OFF -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" > "cmake-$abi.log"
  cmake --build "b-$abi" -j"$(nproc)" --target ace-lm ace-synth > "build-$abi.log" || { tail -50 "build-$abi.log"; exit 1; }
  dest="$root/android/app/src/offline/jniLibs/$abi"
  mkdir -p "$dest"
  strip="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
  "$strip" -o "$dest/libace_lm.so" "b-$abi/ace-lm"
  "$strip" -o "$dest/libace_synth.so" "b-$abi/ace-synth"
  chmod 755 "$dest"/libace_*.so
  ls -la "$dest"
done
