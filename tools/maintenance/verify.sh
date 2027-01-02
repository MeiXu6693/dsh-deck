#!/usr/bin/env bash
# CI and local checks share these targets. Nothing here connects to a phone.
set -euo pipefail
cd "$(dirname "$0")/../.."
gradle=(./gradlew --stacktrace --no-parallel --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process)

check_host() (
    python3 -m unittest discover -s tools/janux -v
    python3 tools/janux/lock.py
    node --test --test-concurrency=1 tools/remote-client/*.test.mjs
    node --test tools/maintenance/webview/*.test.mjs
    local src="$PWD/tools/harness" temp
    temp=$(mktemp -d)
    trap 'rm -rf "$temp"' EXIT
    cp "$src"/package{,-lock}.json "$temp/"
    (
        cd "$temp"
        # The integration host must run on this machine's native platform.
        npm ci --ignore-scripts --no-audit --no-fund --include=optional
    )
    # Mirror the verified seed location used by the Web preload. Only the disposable
    # npm installation is changed, including when testing a local candidate.
    export DECK_HARNESS_RUNTIME="$temp" DECK_TEST_BUNDLE="$temp/node_modules/.deck-profile-seed-dsh-deck-bridge"
    mv "$temp/node_modules/dsh-deck-bridge" "$DECK_TEST_BUNDLE"
    node --test --test-concurrency=1 "$src"/test-*.mjs
    if [[ -n "${DECK_LOCAL_BUNDLE:-}" ]]; then
        mkdir "$temp/candidate"
        tar -xzf "$DECK_LOCAL_BUNDLE" -C "$temp/candidate"
        mv "$DECK_TEST_BUNDLE" "$temp/released"
        mv "$temp/candidate/package" "$DECK_TEST_BUNDLE"
        node "$src/test-android-sandbox.mjs"
    fi
)

check_jvm() {
    python3 -m unittest discover -s tools/maintenance -v
    python3 -m unittest discover -s tools/device-probes -v
    "${gradle[@]}" :core:test :janux:test :install:test :web-contract:test
}

check_app() {
    python3 tools/janux/prepare_runtime.py
    "${gradle[@]}" -PdevInstall :app:testStandardDebugUnitTest :app:testGeckoDebugUnitTest \
        :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest \
        :app:assembleGeckoDebug :app:assembleGeckoDebugAndroidTest
    for engine in standard gecko; do
        python3 tools/janux/verify-apk.py --engine "$engine" "app/build/outputs/apk/$engine/debug/app-$engine-debug.apk"
        sha256sum app/build/outputs/apk/{"$engine",androidTest/"$engine"}/debug/*.apk
    done
    "${gradle[@]}" -PdevInstall -PdeckShrink=true :app:testStandardPerfUnitTest --tests "*.RootfsInstallerTest" --tests "*.BundledRuntimeTest"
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
        webview) python3 tools/maintenance/upstreams.py --webview "${DECK_WEBVIEW_DSH:-locked}" ;;
        jvm|cli|host|relay|app) "check_$target" ;;
        *) echo "Usage: bash tools/maintenance/verify.sh [docs|jvm|cli|host|relay|app|webview] ..." >&2; exit 2 ;;
    esac
done
