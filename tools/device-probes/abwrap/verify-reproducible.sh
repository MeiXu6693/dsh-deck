#!/usr/bin/env bash
set -euo pipefail

# Prove that the shipped libabwrap.so is reproducible from a clean checkout.
# Two independent build directories must both produce
# dd33af83f99e434241dc4d92830e6641ab6316904a99441d4e9efb72beceb9a0.
#
#   ANDROID_NDK_HOME=/path/to/ndk tools/device-probes/abwrap/verify-reproducible.sh
#
# Network access is required for the first checkout fetch.

: "${ANDROID_NDK_HOME:?Point ANDROID_NDK_HOME to Android NDK r27d}"

source_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd -- "$source_dir/../../.." && pwd)
expected=dd33af83f99e434241dc4d92830e6641ab6316904a99441d4e9efb72beceb9a0
work=$(mktemp -d "${TMPDIR:-/tmp}/deck-abwrap-repro.XXXXXX")
trap 'rm -rf -- "$work"' EXIT

for name in first second; do
    printf 'Building in %s\n' "$work/$name"
    DECK_ABWRAP_PROBE_DIR="$work/$name" \
        DECK_ABWRAP_EXPECTED_SHA256="$expected" \
        bash "$source_dir/build-arm64.sh"
done

first=$(sha256sum "$work/first/jni/arm64-v8a/libabwrap_probe.so" | awk '{print $1}')
second=$(sha256sum "$work/second/jni/arm64-v8a/libabwrap_probe.so" | awk '{print $1}')
if [ "$first" != "$second" ] || [ "$first" != "$expected" ]; then
    printf 'Not reproducible: first=%s second=%s expected=%s\n' "$first" "$second" "$expected" >&2
    exit 1
fi

shipped="$repo_root/app/src/main/jniLibs/arm64-v8a/libabwrap.so"
if [ -f "$shipped" ]; then
    packaged=$(sha256sum "$shipped" | awk '{print $1}')
    if [ "$packaged" != "$expected" ]; then
        printf 'Packaged library differs: %s\n' "$packaged" >&2
        exit 1
    fi
    printf 'Packaged library matches: %s\n' "$shipped"
else
    printf 'Packaged library is absent; run build-arm64.sh --install to create it.\n'
fi

printf 'Reproducible: both clean builds produced %s\n' "$expected"
