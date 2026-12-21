#!/usr/bin/env bash
# DSH Deck 稳定发布：预检 -> 创建并推送 v<version> 标签 -> 等发布 -> 校验资产。
#
# 版本号、versionCode 和更新说明先在 dev 上准备好并合入 main；本脚本不再修改文件。
# 用法:
#   scripts/release.sh <版本>              例如 scripts/release.sh 0.1.118
#   scripts/release.sh <版本> --dry-run    只做预检，不打标签、不推送
#   scripts/release.sh <版本> --wait 30    等签名发布最多 30 分钟（默认 25；0 表示不等）
#
# 前置（脚本会检查）：在 main、已跟踪文件干净、与 origin/main 一致、标签不存在、
# app/build.gradle.kts 的 versionName 已是 <版本>、CHANGELOG.md 有 `## v<版本>` 段。
# Git 使用本机已配置的认证，GitHub CLI 读取工作流状态。
set -euo pipefail

usage() {
  echo "usage: $0 <version> [--dry-run] [--wait <minutes>]" >&2
  exit 2
}
die() { echo "release: $*" >&2; exit 1; }

script_dir=$(cd "$(dirname "$0")" && pwd)
repo_root=$(git rev-parse --show-toplevel 2>/dev/null) || die "not inside a git checkout"
cd "$repo_root"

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
[[ "$wait_min" =~ ^(0|[1-9][0-9]*)$ ]] || usage
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "version must be X.Y.Z (got '$version')"
tag="v$version"
gradle=app/build.gradle.kts
changelog=CHANGELOG.md

# ---- 预检 ----------------------------------------------------------------
branch=$(git rev-parse --abbrev-ref HEAD)
[ "$branch" = main ] || die "must be on main (now on $branch)"

command -v gh >/dev/null || die "gh is required (install and run: gh auth login)"
gh auth status >/dev/null 2>&1 || die "gh is not logged in (run: gh auth login)"

origin=$(git remote get-url origin)
[[ "$origin" =~ ^(https://github\.com/|git@github\.com:|ssh://git@github\.com/)([a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+)$ ]] ||
  die "origin must name a GitHub repository"
slug=${BASH_REMATCH[2]%.git}

git fetch --no-tags origin "+refs/heads/main:refs/remotes/origin/main" >/dev/null
dirty=$(git status --porcelain --untracked-files=no)
[ -z "$dirty" ] || {
  echo "working tree has uncommitted tracked changes:" >&2
  printf '%s\n' "$dirty" >&2
  exit 1
}
[ "$(git rev-parse HEAD)" = "$(git rev-parse refs/remotes/origin/main)" ] ||
  die "local main is not origin/main (pull first)"

if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then die "tag $tag exists locally"; fi
if git ls-remote --exit-code --tags origin "refs/tags/$tag" >/dev/null 2>&1; then die "tag $tag exists on origin"; fi

code=$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' "$gradle" | head -1)
name=$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' "$gradle" | head -1)
[ -n "$code" ] && [ -n "$name" ] || die "cannot read versionCode/versionName from $gradle"
[ "$name" = "$version" ] ||
  die "app/build.gradle.kts versionName is $name; prepare version $version on dev and merge it to main first"

awk -v wanted="$tag" '$1 == "##" && $2 == wanted { hits++ } END { exit hits != 1 }' "$changelog" ||
  die "$changelog has no single '## v$version' section (write the release notes first)"

echo "release: main $(git rev-parse --short HEAD) -> $tag (versionCode $code)"

if [ "$dry" = 1 ]; then
  echo "release: dry run, nothing changed"
  exit 0
fi

# ---- 打标签并推送 ---------------------------------------------------------
[ ! -e .git/refs/tags/"$tag" ] || die "tag $tag already exists"
git tag -a "$tag" -m "$tag"
git push origin "refs/tags/$tag"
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
