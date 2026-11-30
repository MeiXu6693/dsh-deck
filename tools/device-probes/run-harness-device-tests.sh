#!/usr/bin/env bash
set -euo pipefail

: "${DECK_ADB_SERIAL:?Set DECK_ADB_SERIAL to an authorized Android test device}"
: "${DECK_HARNESS_APK_SHA256:?Set the expected Harness APK SHA-256}"
: "${DECK_HARNESS_TEST_APK_SHA256:?Set the expected Harness Android test APK SHA-256}"

adb=(adb)
if (( $# > 0 )); then adb=("$@"); fi
device=("${adb[@]}" -s "$DECK_ADB_SERIAL")
pkg=com.meixu6693.dshdeck.harness
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
logs=${DECK_HARNESS_TEST_LOG_DIR:-$(mktemp -d)}
mkdir -p "$logs"
printf 'Device logs at %s\n' "$logs"

runner_args=()
host_timeout=210
if [[ ${DECK_VERIFY_RUNTIME_MIGRATION:-false} == true ]]; then
    [[ ${DECK_REQUIRE_DSH_SHELL:-false} == true ]]
    host_timeout=600
    runner_args+=(-e verifyRuntimeMigration true)
fi
if [[ ${DECK_REQUIRE_DSH_SHELL:-false} == true ]]; then
    : "${DECK_HARNESS_RUNTIME_VERSION:?Set the candidate's npm version}"
    : "${DECK_HARNESS_RUNTIME_PAYLOAD_SHA256:?Set the signed inner runtime payload's SHA-256}"
    : "${DECK_HARNESS_ABWRAP_SHA256:?Set the packaged libabwrap.so SHA-256}"
    DECK_HARNESS_ABWRAP_VERSION=${DECK_HARNESS_ABWRAP_VERSION:-3.0.4}
    [[ $DECK_HARNESS_RUNTIME_PAYLOAD_SHA256 =~ ^[a-f0-9]{64}$ ]]
    [[ $DECK_HARNESS_ABWRAP_SHA256 =~ ^[a-f0-9]{64}$ ]]
    [[ $DECK_HARNESS_RUNTIME_VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.-]+)?$ ]]
    [[ $DECK_HARNESS_ABWRAP_VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
    rm -f -- "$logs/verified-sha256.txt" "$logs/verified-device.txt"
    runner_args+=(-e requireDshShell true -e expectedRuntimeVersion "$DECK_HARNESS_RUNTIME_VERSION"
        -e expectedRuntimeDigest "$DECK_HARNESS_RUNTIME_PAYLOAD_SHA256"
        -e expectedAbwrapVersion "$DECK_HARNESS_ABWRAP_VERSION"
        -e expectedAbwrapDigest "$DECK_HARNESS_ABWRAP_SHA256")
fi

verify_apk() {
    local package=$1 expected=$2 path digest
    [[ $expected =~ ^[a-f0-9]{64}$ ]]
    path=$("${device[@]}" shell -n pm path "$package" | sed -n '1s/^package://p')
    [[ $path == /data/app/*/base.apk ]]
    digest=$("${device[@]}" shell -n sha256sum "$path" | awk '{print $1}')
    if [ "$digest" != "$expected" ]; then
        printf 'Installed APK digest differs for %s\n' "$package" >&2
        return 1
    fi
}

verify_native() {
    local package=$1 expected=$2 apk dir candidate digest
    [[ $expected =~ ^[a-f0-9]{64}$ ]]
    apk=$("${device[@]}" shell -n pm path "$package" | sed -n '1s/^package://p')
    dir=${apk%/*}
    for candidate in "$dir/lib/arm64" "$dir/lib/arm64-v8a"; do
        digest=$("${device[@]}" shell -n sha256sum "$candidate/libabwrap.so" 2>/dev/null | awk '{print $1}')
        [ -n "$digest" ] || continue
        if [ "$digest" != "$expected" ]; then
            printf 'Installed libabwrap.so digest differs\n' >&2
            return 1
        fi
        return 0
    done
    printf 'Installed libabwrap.so was not found beside %s\n' "$apk" >&2
    return 1
}

run_case() {
    local test=$1 focus=$2 log="$logs/$1.log" run attempt result=0 deadline=210
    local activity="$pkg/com.meixu6693.dshdeck.ui.MainActivity"
    if [ "$focus" = before ]; then
        "${device[@]}" shell -n am start -W -n "$activity" >/dev/null
    fi
    if [ "$test" = HarnessHostDeviceTest ]; then deadline=$host_timeout; fi
    if [ "$test" = HarnessBashDeviceTest ]; then deadline=360; fi
    timeout "$deadline" "${device[@]}" shell -n am instrument -w -r -e class "$pkg.$test" "${runner_args[@]}" "$runner" >"$log" 2>&1 &
    run=$!
    if [ "$focus" = after ]; then
        for ((attempt=0; attempt<30; attempt++)); do
            if grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 1' "$log"; then
                # HyperOS freezes host tests if the APK stays in the background.
                "${device[@]}" shell -n am start -W -n "$activity" >/dev/null || break
                break
            fi
            kill -0 "$run" 2>/dev/null || break
            sleep 1
        done
    fi
    wait "$run" || result=$?
    cat "$log"
    # -4 is an assumption skip (e.g. the opt-in live model case); only true ignores (-3) fail the gate.
    [ "$result" -eq 0 ] && grep -Eq '^OK \([1-9][0-9]* tests?\)$' "$log" &&
        ! grep -Eq '^INSTRUMENTATION_STATUS_CODE: -3$' "$log"
}

# MIUI/HyperOS blocks background activity starts, which the shared-session cases need.
# Enable it only for the run and restore the previous value on exit.
original_bal=""
if [[ ${DECK_MANAGE_BACKGROUND_ACTIVITY_STARTS:-true} == true ]]; then
    original_bal=$("${device[@]}" shell -n settings get global enable_background_activity_starts 2>/dev/null || true)
    "${device[@]}" shell -n settings put global enable_background_activity_starts 1 >/dev/null
    restore_bal() {
        if [[ $original_bal == null || -z $original_bal ]]; then
            "${device[@]}" shell -n settings delete global enable_background_activity_starts >/dev/null 2>&1 || true
        else
            "${device[@]}" shell -n settings put global enable_background_activity_starts "$original_bal" >/dev/null 2>&1 || true
        fi
    }
    trap restore_bal EXIT
fi

[[ $("${device[@]}" get-state) == device ]]
verify_apk "$pkg" "$DECK_HARNESS_APK_SHA256"
verify_apk "$pkg.test" "$DECK_HARNESS_TEST_APK_SHA256"
run_case HarnessShareGrantDeviceTest before
run_case HarnessHostDeviceTest after
run_case HarnessSharedSessionDeviceTest after
run_case HarnessBashDeviceTest after
if [[ ${DECK_REQUIRE_DSH_SHELL:-false} == true ]]; then
    sdk=$("${device[@]}" shell -n getprop ro.build.version.sdk)
    abi=$("${device[@]}" shell -n getprop ro.product.cpu.abi)
    [[ $sdk =~ ^[0-9]+$ && $abi == arm64-v8a ]]
    verify_native "$pkg" "$DECK_HARNESS_ABWRAP_SHA256"
    printf 'sdk=%s\nabi=%s\n' "$sdk" "$abi" >"$logs/verified-device.txt"
    printf '%s  %s\n' "$DECK_HARNESS_APK_SHA256" target-apk \
        "$DECK_HARNESS_TEST_APK_SHA256" test-apk \
        "$DECK_HARNESS_RUNTIME_PAYLOAD_SHA256" runtime-payload \
        "$DECK_HARNESS_ABWRAP_SHA256" abwrap-native >"$logs/verified-sha256.txt"
fi
