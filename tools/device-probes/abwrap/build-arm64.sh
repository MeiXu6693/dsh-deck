#!/usr/bin/env bash
set -euo pipefail

# Build the `libabwrap.so` that ships in app/src/main/jniLibs/arm64-v8a.
#
# The shipped binary is byte-identical to an abwrap build with these exact
# properties:
#
#   upstream  https://github.com/dukmu/abwrap-android.git
#   revision  2134e0b1ac571db0bb54b7c6a695686c35d43092
#   NDK       r27d, Pkg.Revision 27.3.13750724
#   flags     Release + ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
#   sha256    74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18
#
# NDK Release builds keep DWARF, so the absolute source and build directories
# leak into `.debug_info`/`.debug_line`/`.debug_str`. Two prefix maps pin those
# strings to the canonical paths the verified artifact was built with, which
# makes the digest independent of where this script runs:
#
#   arbitrary dir, no maps        -> c93cc26a999697a2a7d07f7738a6dcb7f74ab368d6cd215c0927e8e8e8199850
#   arbitrary dir, source map only-> 71f5bd04f9c6d031651050a4a6ec4f632b1804938726229dbbb57fdd3e719500
#   canonical dir                 -> 74bb0232... (verified)
#   arbitrary dir, both maps      -> 74bb0232... (verified)
#
# Usage:
#   ANDROID_NDK_HOME=/path/to/ndk DECK_ABWRAP_PROBE_DIR=/tmp/abwrap-build \
#     tools/device-probes/abwrap/build-arm64.sh [--install]
#
#   --install   also copy the verified library to
#               app/src/main/jniLibs/arm64-v8a/libabwrap.so

: "${ANDROID_NDK_HOME:?Point ANDROID_NDK_HOME to Android NDK r27d}"
: "${DECK_ABWRAP_PROBE_DIR:?Provide the scratch directory for the Android probe build}"

expected_sha256=${DECK_ABWRAP_EXPECTED_SHA256:-74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18}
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

checkout="$output_dir/upstream"
if [ ! -d "$checkout/.git" ]; then git init -q "$checkout"; fi
if ! git -C "$checkout" cat-file -e "$revision^{commit}" 2>/dev/null; then
    git -C "$checkout" fetch --depth=1 https://github.com/dukmu/abwrap-android.git "$revision"
fi
git -C "$checkout" checkout --detach "$revision"

cmake -S "$checkout" -B "$output_dir/build" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DBUILD_TESTING=OFF \
    "-DCMAKE_C_FLAGS=-ffile-prefix-map=$checkout=$canonical_checkout -fdebug-prefix-map=$output_dir/build=$canonical_build"
cmake --build "$output_dir/build" --target abwrap --parallel 2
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
