#!/usr/bin/env bash
set -euo pipefail

# Build the `libabwrap.so` that ships in app/src/main/jniLibs/arm64-v8a.
#
# Pinned abwrap 3.0.4 with the Deck-specific launcher and Landlock rules.
# Source changes are applied only to the exported snapshot, never to a checkout.
# NDK r27d release, 16 KiB compatible. Remove debug paths before hashing.

# Usage:
#   ANDROID_NDK_HOME=/path/to/ndk DECK_ABWRAP_PROBE_DIR=/tmp/abwrap-build \
#     tools/device-probes/abwrap/build-arm64.sh [--install]
#
#   --install   also copy the verified library to
#               app/src/main/jniLibs/arm64-v8a/libabwrap.so

: "${ANDROID_NDK_HOME:?Point ANDROID_NDK_HOME to Android NDK r27d}"
: "${DECK_ABWRAP_PROBE_DIR:?Provide the scratch directory for the Android probe build}"

expected_sha256=${DECK_ABWRAP_EXPECTED_SHA256:-dd33af83f99e434241dc4d92830e6641ab6316904a99441d4e9efb72beceb9a0}
install_library=false
for argument in "$@"; do
    case "$argument" in
        --install) install_library=true ;;
        *) printf 'Unknown argument: %s\n' "$argument" >&2; exit 2 ;;
    esac
done

source_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd -- "$source_dir/../../.." && pwd)
output_dir=$(mkdir -p -- "$DECK_ABWRAP_PROBE_DIR" && cd -- "$DECK_ABWRAP_PROBE_DIR" && pwd)
revision=2134e0b1ac571db0bb54b7c6a695686c35d43092
expected_ndk=27.3.13750724
# The prefix-map targets are the canonical build coordinates of the artifact
# that was verified on the Redmi. They are not a local path dependency: the
# compiler rewrites its own paths into these strings.
canonical_root=/home/meixu/.cache/deck/abwrap-aligned-20261128
canonical_checkout=$canonical_root/upstream
canonical_build=$canonical_root/build

if ! grep -Fxq "Pkg.Revision = $expected_ndk" "$ANDROID_NDK_HOME/source.properties"; then
    printf 'Expected Android NDK r27d (%s)\n' "$expected_ndk" >&2
    exit 1
fi

mirror=${DECK_ABWRAP_REPOSITORY:-$output_dir/source.git}
if [ ! -d "$mirror" ]; then git init -q --bare "$mirror"; fi
if ! git -C "$mirror" cat-file -e "$revision^{commit}" 2>/dev/null; then
    git -C "$mirror" fetch --depth=1 https://github.com/dukmu/abwrap-android.git "$revision"
fi
checkout="$output_dir/deck-source"
mkdir -p "$checkout"
git -C "$mirror" archive "$revision" | tar xf - -C "$checkout"
patch --no-backup-if-mismatch --fuzz=0 -d "$checkout" -p1 < "$source_dir/deck-android.patch"
cp "$source_dir"/deck-*.inc "$checkout/src/"

cmake -S "$checkout" -B "$output_dir/build" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DBUILD_TESTING=OFF \
    "-DCMAKE_C_FLAGS=-ffile-prefix-map=$checkout=$canonical_checkout -fdebug-prefix-map=$output_dir/build=$canonical_build"
cmake --build "$output_dir/build" --target abwrap --parallel 2
"$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-debug "$output_dir/build/abwrap"
install -D -m 755 "$output_dir/build/abwrap" "$output_dir/jni/arm64-v8a/libabwrap_probe.so"
cp -R "$source_dir/java" "$output_dir/"

actual_sha256=$(sha256sum "$output_dir/jni/arm64-v8a/libabwrap_probe.so" | awk '{print $1}')
printf 'libabwrap.so sha256: %s\n' "$actual_sha256"
if [ "$actual_sha256" != "$expected_sha256" ]; then
    printf 'Reproducibility check failed: expected %s\n' "$expected_sha256" >&2
    printf 'The DWARF prefix maps must match the canonical coordinates of the verified artifact.\n' >&2
    printf 'Check the upstream revision, the NDK revision (%s) and the CMake/Ninja flags.\n' "$expected_ndk" >&2
    exit 1
fi

if [ "$install_library" = true ]; then
    install -D -m 755 "$output_dir/jni/arm64-v8a/libabwrap_probe.so" \
        "$repo_root/app/src/main/jniLibs/arm64-v8a/libabwrap.so"
    installed_sha256=$(sha256sum "$repo_root/app/src/main/jniLibs/arm64-v8a/libabwrap.so" | awk '{print $1}')
    if [ "$installed_sha256" != "$expected_sha256" ]; then
        printf 'Installed library digest mismatch: %s\n' "$installed_sha256" >&2
        exit 1
    fi
    printf 'Installed %s\n' "$repo_root/app/src/main/jniLibs/arm64-v8a/libabwrap.so"
fi
