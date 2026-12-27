#!/usr/bin/env bash
# Sign only a non-debuggable Deck development APK. The lineage contains public certificates.
set -euo pipefail
umask 077

fail() { echo "$*" >&2; exit 1; }
backend=janux
if [[ ${1:-} == --appine ]]; then backend=appine; shift; fi
janux=false
if [[ ${1:-} == --janux ]]; then janux=true; shift; fi
[[ $# == 2 && "$1" != "$2" ]] || fail "Usage: $0 [--appine|--janux] <unsigned.apk> <signed.apk>"
keys=${DECK_DEV_SIGNING_DIR:-$HOME/.local/share/deck/dev-signing}
lineage=$(dirname "$0")/deck-dev.lineage
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to your Android SDK}}
tools="$sdk/build-tools/36.0.0"
expected=71c3cc4dc4f7b6943cafd8c0397f79db21472438d2e1c3120970164bb2717314

badging=$("$tools/aapt2" dump badging "$1")
if "$janux"; then
    [[ $backend == janux ]] || fail "The lab package requires Janux"
    grep -Eq "^package: name='com\.meixu6693\.dshdeck\.jx' .*versionName='[0-9]+\.[0-9]+\.[0-9]+-dev\.[0-9]+'" <<< "$badging" ||
        fail "Expected a versioned com.meixu6693.dshdeck.jx APK"
    grep -Fxq "application-label:'Deck Janux'" <<< "$badging" || fail "Expected Deck Janux"
else
    grep -Eq "^package: name='com\.meixu6693\.dshdeck\.dev' .*versionName='[0-9]+\.[0-9]+\.[0-9]+-dev\.[0-9]+'" <<< "$badging" ||
        fail "Expected a versioned com.meixu6693.dshdeck.dev APK"
fi
if grep -q '^application-debuggable' <<< "$badging"; then
    fail "Refusing to sign a debuggable APK"
fi
python3 "$(dirname "$0")/../appine/verify-apk.py" --backend "$backend" "$1"
cert=$(keytool -exportcert -keystore "$keys/deck-dev.p12" -alias deck-dev \
    -storepass:file "$keys/password" | sha256sum | cut -d' ' -f1)
[[ "$cert" == "$expected" ]] || fail "Unexpected development certificate"

# minSdk 29 supports v3. Signing with v1/v2 would require the previous private key.
"$tools/apksigner" sign --v1-signing-enabled false --v2-signing-enabled false \
    --v3-signing-enabled true --v4-signing-enabled false --rotation-min-sdk-version 28 \
    --lineage "$lineage" --ks "$keys/deck-dev.p12" --ks-key-alias deck-dev \
    --ks-pass "file:$keys/password" --out "$2" "$1"
"$tools/zipalign" -c 4 "$2"
history=$("$tools/apksigner" lineage --in "$2" --print-certs)
[[ "$history" == "$("$tools/apksigner" lineage --in "$lineage" --print-certs)" ]] ||
    fail "Signed APK does not carry the expected signing history"
verified=$("$tools/apksigner" verify --print-certs "$2")
grep -Fx "Signer #1 certificate SHA-256 digest: $expected" <<< "$verified" ||
    fail "Signed APK failed development certificate verification"
