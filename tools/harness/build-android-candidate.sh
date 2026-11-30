#!/usr/bin/env bash
# Build the standalone Deck candidate on the meixu host with the project's
# existing signing keystore. No secret value is printed. Pass extra Gradle tasks
# through TASKS (for example TASKS=:app:assembleDebugAndroidTest).
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
export ANDROID_HOME=${ANDROID_HOME:-/opt/android-sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME

# 工具链、Gradle home 和签名钥匙都在 deck 名下;缺了就地建,不回退旧名字。
cache_home=$HOME/.cache/deck
share_home=$HOME/.local/share/deck
mkdir -p "$cache_home/toolchain" "$cache_home/gradle" "$share_home/build-signing"
# JDK 也在 deck 工具链里;系统装了 17 就用系统的。
export JAVA_HOME=${JAVA_HOME:-$cache_home/toolchain/jdk-17.0.2}
[[ -d $JAVA_HOME ]] || export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$cache_home/gradle}
export DECK_DEBUG_KEYSTORE=${DECK_DEBUG_KEYSTORE:-$share_home/build-signing/debug.keystore}
gradle_bin=${GRADLE:-$cache_home/toolchain/gradle-8.11.1/bin/gradle}
init=${DECK_SIGNING_INIT:-$cache_home/toolchain/debug-signing.init.gradle}
key=${HARNESS_RUNTIME_PUBLIC_DER:-$root/tools/device-probes/harness-runtime-public.der}
[[ -f $key ]] || { echo "runtime public key missing: $key" >&2; exit 2; }
[[ -f $init ]] || { echo "signing init script missing: $init" >&2; exit 2; }
[[ -f $DECK_DEBUG_KEYSTORE ]] || { echo "debug keystore missing: $DECK_DEBUG_KEYSTORE" >&2; exit 2; }

pub=$(base64 -w0 "$key")
tasks=${TASKS:-:app:assembleDebug}
exec "$gradle_bin" -p "$root" $tasks -PharnessInstall "-PharnessRuntimePublicKey=$pub" -I "$init" "$@"
