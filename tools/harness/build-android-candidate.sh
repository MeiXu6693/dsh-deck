#!/usr/bin/env bash
# Build and sign Deck APKs with the certificate used by the installed release.
# For a local device install, use --device-apk to produce the signed release APKs.
# For the full release lifecycle, set TASKS=:app:assembleRelease.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
export ANDROID_HOME=${ANDROID_HOME:-/opt/android-sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME

cache_home=$HOME/.cache/deck
mkdir -p "$cache_home/toolchain" "$cache_home/gradle"
# JDK 也在 deck 工具链里;系统装了 17 就用系统的。
export JAVA_HOME=${JAVA_HOME:-$cache_home/toolchain/jdk-17.0.2}
[[ -d $JAVA_HOME ]] || export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$cache_home/gradle}
export DECK_ANDROID_KEYSTORE=${DECK_ANDROID_KEYSTORE:-$HOME/.android/debug.keystore}
gradle_bin=${GRADLE:-$cache_home/toolchain/gradle-8.11.1/bin/gradle}
key=${HARNESS_RUNTIME_PUBLIC_DER:-$root/tools/device-probes/harness-runtime-public.der}
[[ -f $key ]] || { echo "runtime public key missing: $key" >&2; exit 2; }
[[ -r $DECK_ANDROID_KEYSTORE ]] || { echo "Deck signing keystore unavailable: $DECK_ANDROID_KEYSTORE" >&2; exit 2; }

pub=$(base64 -w0 "$key")
if [[ ${1:-} == --device-apk ]]; then
    tasks=(:app:packageRelease)
    shift
else
    read -r -a tasks <<< "${TASKS:-:app:assembleDebug}"
fi

# Use the same lock in all Deck checkouts on this host. Keep the descriptor out
# of Gradle children so a lingering JVM cannot hold up the next build.
# Compile Kotlin in the Gradle JVM instead of retaining a separate compiler heap.
# Give GC and DEX up to four CPUs within the single build worker.
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-XX:ActiveProcessorCount=4"
jvm_args="-Xmx4g -XX:MaxMetaspaceSize=768m -XX:+UseG1GC -Dfile.encoding=UTF-8"

echo "Waiting for the Deck Android build slot..." >&2
exec flock --close "$cache_home/android-build.lock" "$gradle_bin" -p "$root" \
    "${tasks[@]}" -PharnessInstall "-PharnessRuntimePublicKey=$pub" "$@" \
    --max-workers=1 --no-parallel --no-daemon \
    "-Dorg.gradle.jvmargs=$jvm_args" -Pkotlin.compiler.execution.strategy=in-process
