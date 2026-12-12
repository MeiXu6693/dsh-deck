#!/usr/bin/env bash
# DSH Deck 发版：预检 -> 改版本号 -> 提交 -> 打标签 -> 推送 -> 等发布 -> 校验资产。
#
# 用法:
#   scripts/release.sh <版本>              例如 scripts/release.sh 0.1.92
#   scripts/release.sh <版本> --dry-run    只做预检，不改文件、不提交、不推送
#   scripts/release.sh <版本> --wait 30    等签名发布最多 30 分钟（默认 25；0 表示不等）
#
# 前置（脚本会检查）：在 main、已跟踪文件干净、与 origin/main 一致、标签不存在、
# CHANGELOG.md 有 `## v<版本>` 段、新版本大于当前 versionName。
# 推送需要 `gh auth login` 过的账号；token 只在进程内用于一次 Basic push，不打印、不落盘。
set -euo pipefail

usage() {
  echo "usage: $0 <version> [--dry-run] [--wait <minutes>]" >&2
  exit 2
}
die() { echo "release: $*" >&2; exit 1; }

repo_root=$(git rev-parse --show-toplevel 2>/dev/null) || die "not inside a git checkout"
cd "$repo_root"
script_dir=$(cd "$(dirname "$0")" && pwd)

version=""
dry=0
wait_min=25
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) dry=1; shift ;;
    --wait) [ $# -ge 2 ] || usage; wait_min=$2; shift 2 ;;
    -h|--help) usage ;;
    -*) echo "unknown option: $1" >&2; usage ;;
    *) [ -z "$version" ] || usage; version=$1; shift ;;
  esac
done
[ -n "$version" ] || usage
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "version must be X.Y.Z (got '$version')"
tag="v$version"
gradle=app/build.gradle.kts
changelog=CHANGELOG.md

# ---- 预检 ----------------------------------------------------------------
branch=$(git rev-parse --abbrev-ref HEAD)
[ "$branch" = main ] || die "must be on main (now on $branch)"

command -v gh >/dev/null || die "gh is required (install and run: gh auth login)"
gh auth status >/dev/null 2>&1 || die "gh is not logged in (run: gh auth login)"

slug=$(git config --get remote.origin.url | sed -E 's#(git@|https://)github\.com[:/]##; s#\.git$##')
[[ "$slug" =~ ^[^/]+/[^/]+$ ]] || die "cannot derive owner/repo from origin: $(git config --get remote.origin.url)"

git fetch --tags origin >/dev/null
dirty=$(git status --porcelain --untracked-files=no || true)
if [ -n "$dirty" ]; then
  # CHANGELOG.md 允许先改好未提交，发版提交会把它一起带上；其它文件必须先提交。
  if printf '%s\n' "$dirty" | grep -qvE '^.. CHANGELOG\.md$'; then
    echo "only CHANGELOG.md may stay uncommitted before a release:" >&2
    printf '%s\n' "$dirty" >&2
    exit 1
  fi
fi
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || die "local main is not origin/main (pull first)"

if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then die "tag $tag exists locally"; fi
if git ls-remote --exit-code --tags origin "refs/tags/$tag" >/dev/null 2>&1; then die "tag $tag exists on origin"; fi

old_code=$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' "$gradle" | head -1)
old_name=$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' "$gradle" | head -1)
[ -n "$old_code" ] && [ -n "$old_name" ] || die "cannot read versionCode/versionName from $gradle"
[ "$old_name" != "$version" ] || die "$gradle already says $version"

awk -v a="$old_name" -v b="$version" 'BEGIN {
  split(a, x, "."); split(b, y, ".")
  for (i = 1; i <= 3; i++) {
    if (y[i] + 0 > x[i] + 0) exit 0
    if (y[i] + 0 < x[i] + 0) exit 1
  }
  exit 1
}' || die "new version $version is not greater than current $old_name"

grep -qE "^## v${version}([[:space:]]|$)" "$changelog" ||
  die "$changelog has no '## v$version' section (write the release notes first)"

echo "release: $old_name ($old_code) -> $version ($((old_code + 1))), tag $tag"

if [ "$dry" = 1 ]; then
  echo "release: dry run, nothing changed"
  exit 0
fi

# ---- 改版本号并提交 -------------------------------------------------------
new_code=$((old_code + 1))
sed -i.bak \
  -e "s/^\([[:space:]]*versionCode = \)$old_code\(.*\)/\1$new_code\2/" \
  -e "s/^\([[:space:]]*versionName = \)\"$old_name\"/\1\"$version\"/" \
  "$gradle"
rm -f "$gradle.bak"

grep -q "versionName = \"$version\"" "$gradle" || die "failed to write versionName"
grep -q "versionCode = $new_code" "$gradle" || die "failed to write versionCode"
git add "$gradle"
git add "$changelog"
unexpected=$(git diff --cached --name-only | grep -vE "^(app/build\.gradle\.kts|CHANGELOG\.md)$" || true)
[ -z "$unexpected" ] || die "unexpected staged files: $unexpected"

git commit -q -m "build(release): $tag"
git tag -a "$tag" -m "$tag"

# ---- 推送（token 只在进程内） --------------------------------------------
token=$(gh auth token 2>/dev/null || true)
if [ -n "$token" ]; then
  login=$(gh api user --jq .login)
  auth=$(printf '%s:%s' "$login" "$token" | base64 | tr -d '\n')
  git -c http.extraHeader="Authorization: Basic $auth" push origin main "refs/tags/$tag"
else
  git push origin main "refs/tags/$tag"
fi
sha=$(git rev-parse HEAD)

# ---- 等签名发布 -----------------------------------------------------------
if [ "$wait_min" = 0 ]; then
  echo "release: pushed $tag ($sha); not waiting for the workflow"
  exit 0
fi

echo "release: waiting for the release workflow (up to ${wait_min}m)"
deadline=$(( $(date +%s) + wait_min * 60 ))
run_url=""
while [ "$(date +%s)" -lt "$deadline" ]; do
  row=$(gh api "repos/$slug/actions/runs?head_sha=$sha&per_page=20" \
    --jq '.workflow_runs[] | select(.path | endswith("/release.yml")) | [.status, .conclusion, .html_url] | @tsv' 2>/dev/null | head -1 || true)
  if [ -n "$row" ]; then
    status=$(printf '%s' "$row" | cut -f1)
    conclusion=$(printf '%s' "$row" | cut -f2)
    run_url=$(printf '%s' "$row" | cut -f3)
    echo "release: workflow $status${conclusion:+ ($conclusion)}"
    if [ "$status" = completed ]; then
      if [ "$conclusion" != success ]; then
        echo "release: workflow failed: $run_url" >&2
        exit 1
      fi
      break
    fi
  fi
  sleep 20
done
[ -n "$run_url" ] || die "no release workflow run appeared for $sha within ${wait_min}m"
[ "$status" = completed ] || die "release workflow did not finish within ${wait_min}m (watch: $run_url)"

exec "$script_dir/verify-release.sh" "$version"
