#!/usr/bin/env bash
# Build the standalone Harness candidate on the meixu host with the project's
# existing signing keystore. No secret value is printed. Pass extra Gradle tasks
# through TASKS (for example TASKS=:app:assembleDebugAndroidTest).
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
export ANDROID_HOME=${ANDROID_HOME:-/opt/android-sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$HOME/.cache/deck/gradle}
export DECK_DEBUG_KEYSTORE=${DECK_DEBUG_KEYSTORE:-$HOME/.local/share/deck/build-signing/debug.keystore}
gradle_bin=${GRADLE:-$HOME/.cache/deck/toolchain/gradle-8.11.1/bin/gradle}
init=${DECK_SIGNING_INIT:-$HOME/.cache/deck/toolchain/debug-signing.init.gradle}
key=${HARNESS_RUNTIME_PUBLIC_DER:-$root/tools/device-probes/harness-runtime-public.der}
[[ -f $key ]] || { echo "runtime public key missing: $key" >&2; exit 2; }
[[ -f $init ]] || { echo "signing init script missing: $init" >&2; exit 2; }
[[ -f $DECK_DEBUG_KEYSTORE ]] || { echo "debug keystore missing" >&2; exit 2; }

pub=$(base64 -w0 "$key")
tasks=${TASKS:-:app:assembleDebug}
exec "$gradle_bin" -p "$root" $tasks -PharnessInstall "-PharnessRuntimePublicKey=$pub" -I "$init" "$@"
