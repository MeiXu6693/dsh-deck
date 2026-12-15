#!/usr/bin/env bash
# Reproducible bionic (Termux) Node + toolchain runtime for Deck's arm64-v8a jniLibs.
#
# Why this shape:
#  * targetSdk 35 forbids execve() of app-data ELFs, so the host binary, rg and the
#    packaged libraries must live in nativeLibraryDir (apk_data_file). That dir is
#    filled from the APK's lib/arm64-v8a/ entries (useLegacyPackaging=true).
#  * Android's packaging step only merges jniLibs entries whose name ends in ".so".
#    Termux libraries carry versioned SONAMEs (libz.so.1, libcrypto.so.3, ...), so
#    each file is shipped under a lib*.so name and every consumer's DT_NEEDED entry
#    is patched with patchelf. Renaming alone would break the linker lookup.
#
# Inputs are pinned in tools/harness/bionic-runtime.json (Termux package version,
# pool path and SHA-256). Requires: curl, sha256sum, dpkg-deb, readelf (binutils),
# node (build host only, for JSON), and patchelf (downloaded into the build cache
# when the host has no copy).
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
manifest="$root/tools/harness/bionic-runtime.json"
out="$root/app/src/main/jniLibs/arm64-v8a"
cache="${DECK_BIONIC_CACHE:-$root/build/bionic}"
mirror="${TERMUX_MIRROR:-$(node -e "process.stdout.write(require('$manifest').mirror)" 2>/dev/null || echo https://packages.termux.dev/apt/termux-main)}"
work="$cache/work"
toolchain="$cache/toolchain"
mkdir -p "$cache/downloads" "$work" "$out" "$toolchain"

sha() { sha256sum "$1" | cut -d' ' -f1; }
jq_node() { node -e "const m=require('$manifest');const v=process.argv[1].split('.').reduce((o,k)=>o[+k>=0?+k:k],m);process.stdout.write(typeof v==='object'?JSON.stringify(v):String(v))" "$1"; }

deb_for() {
  local deb="$1" expected="$2" file
  file="$cache/downloads/$(basename "${deb//:/%3A}" | sed 's/%3A/:/g')"
  if [[ ! -f "$file" || "$(sha "$file")" != "$expected" ]]; then
    rm -f "$file"
    curl -fL --retry 3 --max-time 600 -o "$file" "$mirror/${deb//:/%3A}"
  fi
  [[ "$(sha "$file")" == "$expected" ]] || { echo "sha256 mismatch: $file" >&2; exit 1; }
  printf '%s\n' "$file"
}

# Remove layout names from earlier spikes so only the packaged names remain.
rm -f "$out/libz.so.1" "$out/libz.so.1.4" "$out/libcrypto.so.3" "$out/libssl.so.3" \
  "$out/libicui18n.so.79" "$out/libicuuc.so.79" "$out/libicudata.so.79" "$out/libicuio.so.79" "$out/libicutu.so.79" "$out/libicutest.so.79" "$out/libffi.so"

echo "== node $(jq_node node.package) $(jq_node node.version)"
node_deb=$(deb_for "$(jq_node node.deb)" "$(jq_node node.sha256)")
rm -rf "$work/node"; mkdir -p "$work/node"; dpkg-deb -x "$node_deb" "$work/node"
install -m 0755 "$work/node/data/data/com.termux/files/usr/bin/node" "$out/libnodebionic.so"

echo "== libraries"
count=$(node -e "process.stdout.write(String(require('$manifest').packages.length))")
for i in $(seq 0 $((count - 1))); do
  name=$(jq_node "packages.$i.package"); version=$(jq_node "packages.$i.version")
  debfile=$(deb_for "$(jq_node "packages.$i.deb")" "$(jq_node "packages.$i.sha256")")
  rm -rf "$work/pkg-$i"; mkdir -p "$work/pkg-$i"; dpkg-deb -x "$debfile" "$work/pkg-$i"
  files=$(node -e "process.stdout.write(String(require('$manifest').packages[$i].files.length))")
  for j in $(seq 0 $((files - 1))); do
    from=$(jq_node "packages.$i.files.$j.from"); to=$(jq_node "packages.$i.files.$j.to")
    install -m 0755 "$work/pkg-$i/$from" "$out/$to"
    echo "  $to <- $name $version"
  done
done

# Data assets that must ship with the APK (currently the Mozilla CA bundle the host
# needs because Termux Node was built against Termux's own OpenSSL CA paths).
assets=$(node -e "const m=require('$manifest');process.stdout.write(String((m.assetPackages||[]).length))")
for i in $(seq 0 $((assets - 1))); do
  debfile=$(deb_for "$(jq_node "assetPackages.$i.deb")" "$(jq_node "assetPackages.$i.sha256")")
  rm -rf "$work/asset-$i"; mkdir -p "$work/asset-$i"; dpkg-deb -x "$debfile" "$work/asset-$i"
  files=$(node -e "process.stdout.write(String(require('$manifest').assetPackages[$i].files.length))")
  for j in $(seq 0 $((files - 1))); do
    from=$(jq_node "assetPackages.$i.files.$j.from"); to=$(jq_node "assetPackages.$i.files.$j.to")
    mkdir -p "$(dirname "$root/$to")"
    install -m 0644 "$work/asset-$i/$from" "$root/$to"
    echo "  $to <- $(jq_node "assetPackages.$i.package") $(jq_node "assetPackages.$i.version")"
  done
done

echo "== patchelf DT_NEEDED rewrites (versioned SONAME -> lib*.so packaging names)"
rewrites=$(node -e "process.stdout.write(String(require('$manifest').neededRewrites.length))")
for i in $(seq 0 $((rewrites - 1))); do
  lib=$(jq_node "neededRewrites.$i.lib")
  pairs=$(node -e "const r=require('$manifest').neededRewrites[$i].replace;process.stdout.write(Object.entries(r).map(([a,b])=>a+'='+b).join(' '))")
  args=()
  for pair in $pairs; do args+=("$pair"); done
  python3 "$root/tools/harness/elf-replace-needed.py" "$out/$lib" "${args[@]}"
done

# Closure check: every DT_NEEDED must be a produced file or an Android system library.
allowed=" libc.so libm.so libdl.so liblog.so libandroid.so libnativehelper.so libstdc++.so "
missing=0
for lib in "$out"/lib*.so; do
  for need in $(readelf -d "$lib" 2>/dev/null | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p'); do
    [[ "$allowed" == *" $need "* ]] && continue
    [[ -f "$out/$need" ]] || { echo "MISSING $lib needs $need" >&2; missing=1; }
  done
done
[[ $missing -eq 0 ]] || { echo "runtime closure incomplete" >&2; exit 2; }

echo "== installed native files"
(cd "$out" && ls -l libnodebionic.so libz.so libcares.so libsqlite3.so libcrypto.so libssl.so libicui18n.so libicuuc.so libicudata.so libc++_shared.so libdeckrg.so libpcre2-8.so)
echo "== sha256"
(cd "$out" && sha256sum libnodebionic.so libz.so libcares.so libsqlite3.so libcrypto.so libssl.so libicui18n.so libicuuc.so libicudata.so libc++_shared.so libdeckrg.so libpcre2-8.so) | tee "$cache/runtime-sha256.txt"
