#!/usr/bin/env bash
# 校验一个已发布的 DSH Deck 版本：
#   - release 存在、不是 draft/prerelease；
#   - 有应用内更新能识别的 APK：`Deck-Harness-<tag>-arm64.apk`
#     （应用 HARNESS_PRODUCT=true；Releases.pickAsset 只认 Deck-Harness- 前缀 + ABI 后缀 -arm64.apk）；
#   - 有 SHA256SUMS，且里面的 sha256 与该 APK 附件在 GitHub 上的 digest 一致。
#
# 用法: scripts/verify-release.sh <version> [--download]
#   --download  额外下载 APK 复核 sha256（约 185 MiB）
set -euo pipefail

usage() { echo "usage: $0 <version> [--download]" >&2; exit 2; }
die() { echo "verify: $*" >&2; exit 1; }

version=""
download=0
for arg in "$@"; do
  case "$arg" in
    --download) download=1 ;;
    -h|--help) usage ;;
    -*) echo "unknown option: $arg" >&2; usage ;;
    *) [ -z "$version" ] || usage; version=$arg ;;
  esac
done
[ -n "$version" ] || usage
tag="v$version"

repo_root=$(git rev-parse --show-toplevel 2>/dev/null) || die "not inside a git checkout"
cd "$repo_root"
command -v gh >/dev/null || die "gh is required"
gh auth status >/dev/null 2>&1 || die "gh is not logged in (run: gh auth login)"
slug=$(git config --get remote.origin.url | sed -E 's#(git@|https://)github\.com[:/]##; s#\.git$##')

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

json=$tmp/release.json
gh api "repos/$slug/releases/tags/$tag" >"$json" 2>/dev/null || die "release $tag not found on $slug"

read -r draft prerelease < <(python3 - "$json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
print(str(d.get("draft")).lower(), str(d.get("prerelease")).lower())
PY
)
[ "$draft" = false ] || die "$tag is a draft release"
[ "$prerelease" = false ] || die "$tag is a prerelease"

python3 - "$json" >"$tmp/assets.tsv" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
for a in d.get("assets", []):
    print("\t".join([a.get("name", ""), str(a.get("size", 0)), a.get("digest") or "", a.get("browser_download_url") or ""]))
PY

apk=$(awk -F'\t' '$1 ~ /^Deck-Harness-.*-arm64\.apk$/ { print $1; exit }' "$tmp/assets.tsv")
[ -n "$apk" ] || {
  echo "verify: $tag has no asset the in-app updater accepts; assets:" >&2
  cut -f1 "$tmp/assets.tsv" >&2
  die "expected an asset named Deck-Harness-*-arm64.apk"
}
apk_size=$(awk -F'\t' -v n="$apk" '$1 == n { print $2 }' "$tmp/assets.tsv")
apk_digest=$(awk -F'\t' -v n="$apk" '$1 == n { print $3 }' "$tmp/assets.tsv")
sums_url=$(awk -F'\t' '$1 == "SHA256SUMS" { print $4 }' "$tmp/assets.tsv")
[ -n "$sums_url" ] || die "$tag has no SHA256SUMS asset"

echo "verify: $tag"
echo "  apk    $apk ($((apk_size / 1048576)) MiB)"
echo "  digest ${apk_digest:-<none>}"

sums_hex=$(curl -sSL --fail "$sums_url" | awk -v n="$apk" '$2 == n || $2 == "./" n { print tolower($1); exit }')
[ -n "$sums_hex" ] || die "SHA256SUMS has no line for $apk"
[ -n "$apk_digest" ] || die "GitHub reports no digest for $apk"

digest_hex=${apk_digest#sha256:}
[ "$digest_hex" = "$sums_hex" ] ||
  die "SHA256SUMS says $sums_hex but the upload digest is $digest_hex"
echo "  sha256  $sums_hex (matches SHA256SUMS and the upload digest)"

if [ "$download" = 1 ]; then
  gh release download "$tag" --repo "$slug" --pattern "$apk" --dir "$tmp" --clobber
  if command -v sha256sum >/dev/null; then
    actual=$(sha256sum "$tmp/$apk" | awk '{ print $1 }')
  else
    actual=$(shasum -a 256 "$tmp/$apk" | awk '{ print $1 }')
  fi
  [ "$actual" = "$sums_hex" ] || die "downloaded APK hash $actual != $sums_hex"
  echo "  download verified ($(( $(wc -c <"$tmp/$apk") / 1048576 )) MiB)"
fi

echo "verify: ok"
