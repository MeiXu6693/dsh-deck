#!/usr/bin/env bash
# Build node-pty for Android arm64 (bionic). DSH interactive terminals need it;
# upstream ships only linux/darwin/windows prebuilds. Output is copied into the APK
# assets and materialized as node-pty/prebuilds/android-arm64/pty.node.
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cache=${DECK_NODEPTY_CACHE:-$root/build/nodepty}
ndk=${ANDROID_NDK:-/home/meixu/android-sdk/ndk/28.2.13676358}
api=${ANDROID_API:-29}
node_headers=${DECK_NODE_HEADERS:-$root/build/narb/work/headers}
mkdir -p "$cache/work" "$cache/work/src" "$cache/work/naa" "$root/app/src/main/assets/harness/android"
fetch() {
  local url=$1 sha=$2 dest=$3
  if [[ ! -f "$dest" || "$(sha256sum "$dest" | cut -d" " -f1)" != "$sha" ]]; then rm -f "$dest"; curl -fsSL --retry 3 -o "$dest" "$url"; fi
  [[ "$(sha256sum "$dest" | cut -d" " -f1)" == "$sha" ]] || { echo "sha256 mismatch $dest" >&2; exit 1; }
}
fetch https://registry.npmjs.org/node-pty/-/node-pty-1.2.0-beta.15.tgz 114ac80c3fe075eff76217a4122d135576582695f49c03a5da3835cdfc2f89c5 "$cache/node-pty.tgz"
fetch https://registry.npmjs.org/node-addon-api/-/node-addon-api-7.1.1.tgz b10455d15a977c0cd17a1cb0eb679e03d939f8ef8d4302eb33e1f78dacc71f82 "$cache/naa.tgz"
rm -rf "$cache/work/src" "$cache/work/naa"
mkdir -p "$cache/work/src" "$cache/work/naa"
tar -xzf "$cache/node-pty.tgz" -C "$cache/work/src" --strip-components=1
tar -xzf "$cache/naa.tgz" -C "$cache/work/naa" --strip-components=1
[[ -f "$node_headers/include/node/node_api.h" ]] || { echo "node headers missing: $node_headers" >&2; exit 2; }
cxx="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android$api-clang++"
"$cxx" -std=c++17 -fPIC -shared -O2 -fvisibility=hidden -Wno-unused-parameter \
  -DNAPI_VERSION=9 -I "$node_headers/include/node" -I "$cache/work/naa" \
  -o "$cache/pty.node" "$cache/work/src/src/unix/pty.cc"
echo "== built $cache/pty.node"; ls -l "$cache/pty.node"
readelf -d "$cache/pty.node" | sed -n "s/.*(NEEDED).*\(.*\)/NEEDED \1/p"
sha256sum "$cache/pty.node"
install -m 0644 "$cache/pty.node" "$root/app/src/main/assets/harness/android/pty.node"
echo "== asset installed"