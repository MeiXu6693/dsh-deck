#!/usr/bin/env bash
# Rebuild the executable used for package.json bin entries in the bionic toolbox.
set -euo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
ndk=${ANDROID_NDK:-${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/android-sdk}/ndk/28.2.13676358}}
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang"
"$cc" -std=c11 -D_XOPEN_SOURCE=700 -Wall -Wextra -Werror -Os -fPIE -pie -s \
    -Wl,--build-id=none,-z,max-page-size=16384 \
    "$repo/tools/harness/node-cli-launcher.c" -o "$repo/app/src/main/jniLibs/arm64-v8a/libdecknodecli.so"
