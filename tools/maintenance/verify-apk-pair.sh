#!/usr/bin/env bash
# Same release, identity and signer, adjacent version codes. Publish only after both pass.
set -euo pipefail
shopt -s nullglob
cd "$(dirname "$0")/../.."
tag=${1:?Specify a version tag}
tools="${ANDROID_HOME:?}/build-tools/36.0.0"
package=com.meixu6693.dshdeck
stable_cert=d4cfd1eda7a057e5d269d399d481d3284efe2c9f98bf37c1e77db594359ca3ec
if [[ $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+-dev\.[0-9]+$ ]]; then
    build=perf
    package+=.dev
    prefix=DSH-Deck-$tag-dev
    cert=${EXPECTED_CERT_SHA256:?Missing dev certificate}
    [[ $cert != "$stable_cert" ]]
else
    [[ $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
    build=release
    prefix=Deck-Harness-$tag
    cert=${EXPECTED_CERT_SHA256:-$stable_cert}
fi
[[ $cert =~ ^[a-f0-9]{64}$ ]]
read_code() {
    sed -nE 's/^ *versionCode = ([0-9]+) *$/\1/p' | head -1
}
base=$(read_code < app/build.gradle.kts)
[[ $base =~ ^[0-9]+$ ]] && ((base > 0 && base % 2 == 0)) || exit 1
# A base may have shipped only to dev. Reserve its pair even if stable was skipped.
previous=$(git tag --sort=-version:refname | awk -v current="${tag%-dev.*}" '
    /^v[0-9]+\.[0-9]+\.[0-9]+(-dev\.[0-9]+)?$/ {
        base = $0; sub(/-dev\.[0-9]+$/, "", base)
        if (base != current && !found) {print; found=1}
    }')
if [[ -n "$previous" ]]; then
    old=$(git show "$previous:app/build.gradle.kts" | read_code)
    [[ $old =~ ^[0-9]+$ ]] && ((base > old)) || exit 1
fi
mkdir -p dist
links=()
for engine in standard gecko; do
    apks=(app/build/outputs/apk/"$engine"/"$build"/*.apk)
    [[ ${#apks[@]} == 1 ]] || { echo "Expected one $engine $build APK" >&2; exit 1; }
    apk=${apks[0]}
    if [[ $engine == standard ]]; then
        code=$base; max=30000000; name=$prefix-arm64.apk; label=常规版
    else
        code=$((base + 1)); max=130000000; name=$prefix-gecko-arm64.apk; label=兼容版
    fi
    size=$(stat -c%s "$apk")
    echo "$name $size bytes, versionCode $code"
    ((size <= max)) || { echo "Exceeded $max byte budget" >&2; exit 1; }
    python3 tools/janux/verify-apk.py --engine "$engine" "$apk"
    "$tools/zipalign" -c 4 "$apk"
    certs=$("$tools/apksigner" verify --print-certs "$apk")
    signer=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]+)$/\1/p' <<< "$certs")
    [[ $signer == "$cert" ]] || { echo "Unexpected signer for $name" >&2; exit 1; }
    badging=$("$tools/aapt2" dump badging "$apk")
    grep -Fq "package: name='$package' versionCode='$code' versionName='${tag#v}'" <<< "$badging"
    if grep -q '^application-debuggable' <<< "$badging"; then exit 1; fi
    manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
    grep -FA1 '"com.meixu6693.dshdeck.engine"' <<< "$manifest" | grep -F "=\"$engine\""
    cp "$apk" "dist/$name"
    links+=("[$label · $(( (size + 500000) / 1000000 )) MB](https://github.com/${GITHUB_REPOSITORY:-MeiXu6693/dsh-deck}/releases/download/$tag/$name)")
done
(cd dist && sha256sum "$prefix-arm64.apk" "$prefix-gecko-arm64.apk" > SHA256SUMS && sha256sum --check SHA256SUMS)
if [[ -n ${2:-} ]]; then
    printf '%s  ·  %s\n\n两个 arm64 安装包任选一个。常规版使用系统 WebView，旧设备可选内置 GeckoView 的兼容版。同渠道可从常规版直接覆盖安装兼容版，保留 Deck 数据。请先保存编辑内容，部分网页可能需要重新登录。\n\n' "${links[@]}" > "$2"
fi
