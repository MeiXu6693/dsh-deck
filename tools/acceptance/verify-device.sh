#!/usr/bin/env bash
# 真机验收：把能自动检查的项跑成一张表，UI 相关的项打印出来让人按。
# 用法: tools/acceptance/verify-device.sh [serial]
set -u

SERIAL=${1:-$(adb devices | awk 'NR==2{print $1}')}
PKG=com.meixu6693.dshdeck
ADB="adb -s $SERIAL"
pass=0; fail=0; skip=0
ok()   { printf '  \033[32mOK\033[0m   %s\n' "$1"; pass=$((pass+1)); }
bad()  { printf '  \033[31mFAIL\033[0m %s\n' "$1"; fail=$((fail+1)); }
note() { printf '  \033[33mSKIP\033[0m %s\n' "$1"; skip=$((skip+1)); }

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
  echo "$DEPS" | grep -q '"dsh-deck-touch": *"file:node_modules/dsh-deck-touch"' \
    && ok 'A2 touch 依赖是 file:' || bad 'A2 touch 依赖不是 file:'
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