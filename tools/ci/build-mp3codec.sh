#!/usr/bin/env bash
# Builds the MP3 encoder of the remix studio: acestep.cpp's mp3-codec tool (MIT encoder, CC0 minimp3 decoder,
# no other dependency) as a static program placed in the app's jniLibs as libaimm_mp3.so (both editions).
# "host" builds it for this machine instead (JVM tests) and prints REMIX_MP3CODEC=<path>.
# Usage: build-mp3codec.sh <work dir> <abi|host> [...]
set -euo pipefail
ACE_COMMIT=973517be024ff8b6bbd50e0adc9e308ab2ed71b3   # same sources as the singing engine (build-acestep.sh)
work=$1; shift
root=$(cd "$(dirname "$0")/../.." && pwd)
NDK=${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}
mkdir -p "$work"; cd "$work"
if [ ! -d mp3src/.git ]; then
  git init -q mp3src
  git -C mp3src remote add origin https://github.com/ServeurpersoCom/acestep.cpp
fi
git -C mp3src fetch -q --depth 1 origin $ACE_COMMIT
git -C mp3src checkout -q FETCH_HEAD
# minimp3 is a submodule of acestep.cpp; only that one is needed
git -C mp3src submodule update --init --depth 1 vendor/minimp3 > /dev/null 2>&1 || git -C mp3src submodule update --init vendor/minimp3
mkdir -p gen && printf '#pragma once\n#define ACE_VERSION "%s"\n' "${ACE_COMMIT:0:7}" > gen/version.h
src="mp3src/tools/mp3-codec.cpp"; inc="-Imp3src/src -Imp3src -Igen"
for abi in "$@"; do
  if [ "$abi" = host ]; then
    c++ -O2 -std=c++17 $inc "$src" -o "$work/mp3-codec-host" -lpthread
    echo "REMIX_MP3CODEC=$work/mp3-codec-host"
    continue
  fi
  [ -n "$NDK" ] || { echo "no NDK"; exit 1; }
  case $abi in
    arm64-v8a) target=aarch64-linux-android29; flags="-march=armv8.2-a+fp16" ;;
    x86_64) target=x86_64-linux-android29; flags="" ;;
    *) echo "unknown abi $abi"; exit 1 ;;
  esac
  bin="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
  dest="$root/android/app/src/main/jniLibs/$abi"
  mkdir -p "$dest"
  "$bin/clang++" --target=$target -O2 -std=c++17 -fPIE -pie -static-libstdc++ $flags $inc "$src" -o "$dest/libaimm_mp3.so"
  "$bin/llvm-strip" "$dest/libaimm_mp3.so"
  chmod 755 "$dest/libaimm_mp3.so"
  ls -la "$dest/libaimm_mp3.so"
done
