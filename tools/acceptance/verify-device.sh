#!/usr/bin/env bash
# 真机验收：把能自动检查的项跑成一张表，UI 相关的项打印出来让人按。
# 用法: tools/acceptance/verify-device.sh [serial]
set -u

PKG=com.meixu6693.dshdeck
pass=0; fail=0; skip=0
ok()   { printf '  \033[32mOK\033[0m   %s\n' "$1"; pass=$((pass+1)); }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$1"; fail=$((fail+1)); }
note() { printf '  \033[33mSKIP\033[0m %s\n' "$1"; skip=$((skip+1)); }

# 单包化判据：纯文本函数，设备的 run-as 输出和本地快照都能喂，方便自测。
deck_names() { printf '%s' "$1" | grep -oE '"dsh-deck-[a-z0-9-]+"' | tr -d '"' | sort -u; }

check_manifest() {
  local text bundles deck
  text=$1
  if printf '%s' "$text" | grep -qE '"dsh-deck-(touch|phone)"'; then
    bad "F1 package.json 仍有 touch/phone 条目: $(deck_names "$text" | grep -E 'touch|phone' | tr '\n' ' ')"
  else
    ok 'F1 package.json 里 deck 相关只剩 dsh-deck-bridge（无 touch/phone 依赖或 bundles）'
  fi
  bundles=$(printf '%s' "$text" | tr -d '\n' | sed -n 's/.*"bundles"[[:space:]]*:[[:space:]]*\[\([^]]*\)\].*/\1/p')
  if [ -z "$bundles" ]; then
    bad 'F2 package.json 里没有 dsh.profile.bundles'
    return 1
  fi
  deck=$(printf '%s' "$bundles" | grep -oE '"dsh-deck-[a-z0-9-]+"' | tr -d '"' | sort -u)
  if [ "$deck" = 'dsh-deck-bridge' ]; then
    ok 'F2 bundles 里 deck 条目只有 dsh-deck-bridge'
  else
    bad "F2 bundles 里 deck 条目是: $(printf '%s' "$deck" | tr '\n' ' ')"
  fi
}

check_patch() {
  local text blocks ids expected
  text=$1
  blocks=$(printf '%s\n' "$text" | grep -cE '^[[:space:]]*-[[:space:]]*insert:')
  ids=$(printf '%s\n' "$text" | awk '
    /^[[:space:]]*-?[[:space:]]*id:[[:space:]]*/ {
      line = $0
      sub(/^[[:space:]]*-?[[:space:]]*id:[[:space:]]*/, "", line)
      gsub(/[^A-Za-z0-9._-]/, "", line)
      print line
    }' | sort | tr '\n' ' ')
  expected='dsh-deck-bridge dsh-deck-phone dsh-deck-touch '
  if [ "$blocks" = 1 ] && [ "$ids" = "$expected" ]; then
    ok 'F3 bridge cordis.patch.yml：一个 insert 块，恰好 bridge/touch/phone 三条 id'
  else
    bad "F3 patch insert 块=$blocks，id=[${ids}]（期望 1 块 + bridge/touch/phone 三条）"
  fi
}

check_module_list() {  # $1=标签 $2=ls -1 输出
  local label list name
  label=$1
  list=$2
  for name in dsh-deck-phone dsh-deck-touch; do
    if printf '%s\n' "$list" | grep -qx "$name"; then
      bad "$label 顶层仍有 $name"
    else
      ok "$label 顶层无 $name"
    fi
  done
}

# 只加载判据函数做自测：DECK_ACCEPTANCE_LIB=1 source 本脚本
[ -n "${DECK_ACCEPTANCE_LIB:-}" ] && return 0 2>/dev/null || true

SERIAL=${1:-$(adb devices | awk 'NR==2{print $1}')}
ADB="adb -s $SERIAL"


echo "device: $SERIAL"
$ADB get-state >/dev/null 2>&1 || { echo "设备不可用"; exit 1; }
MODEL=$($ADB shell getprop ro.product.model | tr -d '\r')
VER=$($ADB shell dumpsys package $PKG 2>/dev/null | grep -m1 versionName | tr -d ' \r')
echo "model: $MODEL   $VER"

echo '== A. 插件依赖'
MANIFEST=/data/data/$PKG/no_backup/dsh-host/profiles/web/package.json
DEPS=$($ADB shell run-as $PKG cat $MANIFEST 2>/dev/null | tr -d '\r')
if [ -z "$DEPS" ]; then note 'A2 profile 还没生成（先打开一次会话）'
else
  echo "$DEPS" | grep -q '"dsh-deck-bridge": *"file:node_modules/dsh-deck-bridge"' \
    && ok 'A2 bridge 依赖是 file:' || bad 'A2 bridge 依赖不是 file:'
  # 顶层 touch/phone 依赖已随单包化删除，是否残留由 F1 判定。
fi
PNPM=$($ADB shell run-as $PKG sh -c "grep -rl NO_MATCHING_VERSION /data/data/$PKG/no_backup/dsh-host/profiles/web/.plugin-manager/logs 2>/dev/null" | tr -d '\r')
[ -z "$PNPM" ] && ok 'A4 pnpm 日志没有 NO_MATCHING_VERSION' || bad "A4 日志里仍有: $PNPM"

echo '== B. 沙箱镜像'
ROOTFS=/data/data/$PKG/files/sandbox/rootfs
LIST=$($ADB shell run-as $PKG ls $ROOTFS/usr/bin 2>/dev/null | tr -d '\r')
if [ -z "$LIST" ]; then note 'B 沙箱还没解压（先跑一次命令）'
else
  for t in bash git node npm python3 rg curl wget ssh; do
    if [ "$t" = bash ]; then P=$ROOTFS/bin/bash; else P=$ROOTFS/usr/bin/$t; fi
    $ADB shell run-as $PKG test -e $P && ok "B2 $t" || bad "B2 缺 $t"
  done
fi

echo '== F. 组合包单包化'
PROFILE=/data/data/$PKG/no_backup/dsh-host/profiles/web
PATCH=$PROFILE/node_modules/dsh-deck-bridge/cordis.patch.yml
if [ -z "$DEPS" ]; then
  note 'F1/F2 profile 还没生成（先打开一次会话）'
else
  check_manifest "$DEPS"
fi
PATCHTEXT=$($ADB shell run-as $PKG cat $PATCH 2>/dev/null | tr -d '\r')
if [ -z "$PATCHTEXT" ]; then
  bad 'F3 缺 node_modules/dsh-deck-bridge/cordis.patch.yml'
else
  check_patch "$PATCHTEXT"
fi
NM=$($ADB shell run-as $PKG ls $PROFILE/node_modules 2>/dev/null | tr -d '\r')
if [ -z "$NM" ]; then
  note 'F4 profile/node_modules 还没生成'
else
  check_module_list 'F4 profile' "$NM"
  printf '%s\n' "$NM" | grep -qx 'dsh-deck-bridge' \
    && ok 'F4 profile 顶层有组合包 dsh-deck-bridge' || bad 'F4 profile 顶层缺组合包 dsh-deck-bridge'
fi
HASH=$($ADB shell run-as $PKG cat /data/data/$PKG/no_backup/harness/active 2>/dev/null | tr -d '\r')
if [ -z "$HASH" ]; then
  note 'F5 运行时还没装（no_backup/harness/active 为空）'
else
  RNM=$($ADB shell run-as $PKG ls /data/data/$PKG/no_backup/harness/$HASH/node_modules 2>/dev/null | tr -d '\r')
  if [ -z "$RNM" ]; then
    note "F5 读不到运行时 node_modules（$HASH）"
  else
    check_module_list 'F5 运行时' "$RNM"
  fi
fi
echo '== E. 交互（需要人点，打印清单）'
cat <<'TXT'
  E1 授权卡片点「允许一次」→ 卡片更新，工具继续执行
  E2 点「拒绝」→ agent 收到拒绝
  E3 过期后再点「允许一次」→ 按钮复位并提示已失效
  E4 强行接管抢不到时点击 → 复位并提示未成功
  E5 运行结束后点「我来操作」→ 弹 Toast 说明原因
  E6 让 agent 列应用 → 只报相关项
TXT

echo "== 结果: OK=$pass FAIL=$fail SKIP=$skip"
[ $fail -eq 0 ]