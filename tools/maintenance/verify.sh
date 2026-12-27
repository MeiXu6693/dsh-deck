#!/usr/bin/env bash
# CI and local checks share these targets. Nothing here connects to a phone.
set -euo pipefail
cd "$(dirname "$0")/../.."
gradle=(./gradlew --stacktrace --no-parallel --max-workers=1)

check_host() (
    python3 -m unittest discover -s tools/appine -v
    python3 tools/appine/lock.py
    local src="$PWD/tools/harness" temp
    temp=$(mktemp -d)
    trap 'rm -rf "$temp"' EXIT
    cp "$src"/package{,-lock}.json "$temp/"
    (
        cd "$temp"
        # The integration host must run on this machine's native platform.
        npm ci --ignore-scripts --no-audit --no-fund --include=optional
        mv node_modules/dsh-deck-bridge released
    )
    export DECK_HARNESS_RUNTIME="$temp" DECK_TEST_BUNDLE="$temp/released"
    node --test --test-concurrency=1 "$src"/test-*.mjs
    if [[ -n "${DECK_LOCAL_BUNDLE:-}" ]]; then
        mkdir "$temp/candidate"
        tar -xzf "$DECK_LOCAL_BUNDLE" -C "$temp/candidate"
        DECK_TEST_BUNDLE="$temp/candidate/package" node "$src/test-android-sandbox.mjs"
    fi
)

check_jvm() {
    python3 -m unittest discover -s tools/maintenance -v
    python3 -m unittest discover -s tools/device-probes -v
    "${gradle[@]}" :core:test :appine:test :install:test :web-contract:test
}

check_app() {
    python3 tools/janux/prepare_runtime.py
    "${gradle[@]}" -PdevInstall :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
    python3 tools/appine/verify-apk.py app/build/outputs/apk/debug/app-debug.apk
    sha256sum app/build/outputs/apk/{debug,androidTest/debug}/*.apk
    # Preserve all Appine installer regressions, including legacy Debian receipts.
    python3 tools/appine/prepare_runtime.py --inputs "${DECK_APPINE_INPUTS:-}"
    "${gradle[@]}" -PdevInstall -PdeckRuntime=appine :app:testPerfUnitTest --tests "*.RootfsInstallerTest" --tests "*.BundledRuntimeTest"
}

check_cli() {
    "${gradle[@]}" :core:cliTest -PdeckPython=python3
    python3 -m unittest discover -s tools/i18n -v
    # 缺翻译不阻塞发布：先打印清单（warning），翻译补齐后再改回阻塞。
    python3 tools/i18n/translations.py check || true
    python3 -m unittest discover -s tools -p 'test_pull_logs.py' -v
}

check_relay() {
    (cd companions/relay && go test ./...)
    "${gradle[@]}" :core:relayTest
}

if (( !$# )); then set -- jvm cli host relay app; fi
for target in "$@"; do
    case "$target" in
        docs) "${gradle[@]}" :core:docsTest ;;
        jvm|cli|host|relay|app) "check_$target" ;;
        *) echo "Usage: bash tools/maintenance/verify.sh [docs|jvm|cli|host|relay|app] ..." >&2; exit 2 ;;
    esac
done
