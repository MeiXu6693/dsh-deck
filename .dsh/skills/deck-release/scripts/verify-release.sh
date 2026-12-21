#!/usr/bin/env bash
# 校验一个已发布的 DSH Deck 版本：
#   - release 存在、不是 draft/prerelease；
#   - 有应用内更新能识别的 APK：`Deck-Harness-<tag>-arm64.apk`
#   - 有 SHA256SUMS，且里面的 sha256 与该 APK 附件在 GitHub 上的 digest 一致。
#
# 用法: scripts/verify-release.sh <version> [--download]
#   --download  额外下载 APK 复核 sha256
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
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]] || usage
tag="v$version"

repo_root=$(git rev-parse --show-toplevel 2>/dev/null) || die "not inside a git checkout"
cd "$repo_root"
command -v gh >/dev/null || die "gh is required"
gh auth status >/dev/null 2>&1 || die "gh is not logged in (run: gh auth login)"
origin=$(git remote get-url origin)
[[ "$origin" =~ ^(https://github\.com/|git@github\.com:|ssh://git@github\.com/)([a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+)$ ]] ||
  die "origin must name a GitHub repository"
slug=${BASH_REMATCH[2]%.git}

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

api="repos/$slug/releases/tags/$tag"
state=$(gh api "$api" --jq 'if .draft then "draft" elif .prerelease then "prerelease" else "ok" end' 2>/dev/null) || state=""
[ -n "$state" ] || die "release $tag not found on $slug"
[ "$state" = ok ] || die "$tag is a $state release"

gh api "$api" --jq '.assets[] | [.name, (.size | tostring), (.digest // "")] | @tsv' >"$tmp/assets.tsv"
apk="Deck-Harness-$tag-arm64.apk"
awk -F'\t' -v name="$apk" '
  $1 ~ /\.apk$/ { apks++ }
  $1 == name && $2 ~ /^[1-9][0-9]*$/ { matches++ }
  $1 == "SHA256SUMS" { sums++ }
  END { exit !(apks == 1 && matches == 1 && sums == 1) }
' "$tmp/assets.tsv" || die "expected a single $apk and SHA256SUMS"
apk_size=$(awk -F'\t' -v n="$apk" '$1 == n { print $2 }' "$tmp/assets.tsv")
apk_digest=$(awk -F'\t' -v n="$apk" '$1 == n { print $3 }' "$tmp/assets.tsv")
[[ "$apk_digest" =~ ^sha256:[a-f0-9]{64}$ ]] || die "missing or malformed GitHub SHA-256"

echo "verify: $tag"
echo "  apk    $apk ($((apk_size / 1048576)) MiB)"
echo "  digest ${apk_digest:-<none>}"

gh release download "$tag" --repo "$slug" --pattern SHA256SUMS --dir "$tmp"
sums_hex=$(awk -v n="$apk" '$2 == n || $2 == "./" n { print tolower($1) }' "$tmp/SHA256SUMS")
[[ "$sums_hex" =~ ^[a-f0-9]{64}$ ]] || die "SHA256SUMS needs one entry for $apk"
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
