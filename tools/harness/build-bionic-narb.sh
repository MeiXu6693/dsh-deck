#!/usr/bin/env bash
# Build node-addon-require-builtin for Android arm64 (bionic) with the N-API backend.
#
# DSH's app boot hard-requires this addon through the platform package
# node-addon-require-builtin-<process.platform>-<arch>; upstream publishes no
# Android package. The addon is N-API v9, so one build serves every Node major
# DSH accepts (24/26); it only has to be rebuilt when the addon's own native
# sources change (i.e. when DSH bumps node-addon-require-builtin).
#
# The runtime probes Node internals by symbol lookup + AArch64 getter decoding, so
# it works with the Termux Node build (its .dynsym exports the realm accessors).
#
# Requires: bash, curl, sha256sum, tar, NDK (r28), aarch64-linux-android clang++.
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cache="${DECK_NARB_CACHE:-$root/build/narb}"
ndk="${ANDROID_NDK:-/home/meixu/android-sdk/ndk/28.2.13676358}"
api="${ANDROID_API:-29}"
work="$cache/work"
mkdir -p "$cache" "$work"

NARB_TARBALL_SHA=0aab3f3b2f2350503fe437794f26ae68cce326ee8bac3c1a644e7586b8acbcdd
HEADERS_SHA=bc93bde109befc916a62348caae708a48f9550150d786398fea2d773607c18da
ADDON_API_VERSION=8.9.0
ADDON_API_SHA=19b87e2ce3a77fec0121ac97d7db088aae28aacfff481adab50d5f61b70e68f4
NODE_VERSION=24.22.3

fetch() { # url sha dest
  local url=$1 sha=$2 dest=$3
  if [[ ! -f "$dest" || "$(sha256sum "$dest" | cut -d' ' -f1)" != "$sha" ]]; then
    rm -f "$dest"; curl -fsSL --retry 3 --max-time 300 -o "$dest" "$url"
  fi
  [[ "$(sha256sum "$dest" | cut -d' ' -f1)" == "$sha" ]] || { echo "sha256 mismatch: $dest" >&2; exit 1; }
}

fetch https://codeload.github.com/deepseek-ai/dsh-node-addon-require-builtin/tar.gz/refs/heads/master "$NARB_TARBALL_SHA" "$cache/narb.tar.gz"
fetch "https://nodejs.org/dist/v$NODE_VERSION/node-v$NODE_VERSION-headers.tar.gz" "$HEADERS_SHA" "$cache/headers.tar.gz"
fetch "https://registry.npmjs.org/node-addon-api/-/node-addon-api-$ADDON_API_VERSION.tgz" "$ADDON_API_SHA" "$cache/node-addon-api.tgz"

rm -rf "$work/src" "$work/headers" "$work/node-addon-api"
mkdir -p "$work/src" "$work/headers" "$work/node-addon-api"
tar -xzf "$cache/narb.tar.gz" -C "$work/src" --strip-components=1
tar -xzf "$cache/headers.tar.gz" -C "$work/headers" --strip-components=1
tar -xzf "$cache/node-addon-api.tgz" -C "$work/node-addon-api" --strip-components=1

cxx="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android$api-clang++"
[[ -x "$cxx" ]] || { echo "NDK clang++ missing: $cxx" >&2; exit 2; }

cd "$work/src"
mapfile -t sources < <(ls packages/native/src/*.cc packages/native/src/runtime_context/*.cc packages/native/src/runtime_probe/*.cc | grep -v runtime_compat_nodeabi.cc)
"$cxx" -std=c++17 -fPIC -shared -O2 -fno-exceptions -fvisibility=hidden   -Wno-unused-parameter -Wno-cast-function-type-mismatch   -DNAPI_VERSION=9 -DNARB_PRODUCT=1 -DNODE_ADDON_API_DISABLE_CPP_EXCEPTIONS   -I packages/native/src -I "$work/headers/include/node" -I "$work/node-addon-api"   -o "$cache/require_builtin.node" "${sources[@]}"

echo "== built $cache/require_builtin.node"
ls -l "$cache/require_builtin.node"
readelf -d "$cache/require_builtin.node" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/NEEDED \1/p'
sha256sum "$cache/require_builtin.node"

# Second product from the same build: a minimal bionic flock binding that the official
# @deepseek-ai/node-addon-system JS guard can load once its platform check allows android.
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android$api-clang"
"$cc" -shared -fPIC -O2 -I "$work/headers/include/node" \
  -o "$cache/system.node" "$root/tools/harness/android-flock-addon.c"
echo "== built $cache/system.node"
ls -l "$cache/system.node"
readelf -d "$cache/system.node" | sed -n 's/.*(NEEDED).*\(.*\)/NEEDED \1/p'
sha256sum "$cache/system.node"

# Ship both addons as APK assets: the installer materializes the platform packages
# inside the DSH runtime tree after npm install (see HostRuntimePatches.kt).
assets="$root/app/src/main/assets/harness/android"
mkdir -p "$assets"
install -m 0644 "$cache/require_builtin.node" "$assets/require_builtin.node"
install -m 0644 "$cache/system.node" "$assets/system.node"
echo "== assets" && ls -l "$assets"