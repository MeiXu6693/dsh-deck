#!/usr/bin/env bash
# 只在支持隐藏开关的构建上开/关 WebView 调试：写或删 App 外部目录里的开关文件，再重启 App。
# 不是所有非 debug 构建都有该开关；没有开关时不会产生 socket（见 SKILL.md 第 1 节）。
# 用法：PKG=<已授权包名> ADB=/path/to/adb bash enable-devtools.sh [on|off]
set -euo pipefail

ACTION="${1:-on}"
ADB="${ADB:-adb}"
PKG="${PKG:?set PKG to the authorized package name}"
DIR="/sdcard/Android/data/${PKG}/files"
FLAG="${DIR}/enable-webview-devtools"

case "${ACTION}" in
  on)
    "$ADB" shell mkdir -p "$DIR"
    "$ADB" shell touch "$FLAG"
    ;;
  off)
    "$ADB" shell rm -f "$FLAG"
    ;;
  *)
    echo "用法：bash enable-devtools.sh [on|off]" >&2
    exit 2
    ;;
esac

"$ADB" shell am force-stop "$PKG"
sleep 1
"$ADB" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
sleep 5
echo "已 ${ACTION} WebView 调试并重启 ${PKG}"
"$ADB" shell cat /proc/net/unix 2>/dev/null | grep -o 'webview_devtools_remote_[0-9]*' | head -1 \
  || echo "（没有看到调试 socket：确认该包是 debuggable 或源码含 enable-webview-devtools 开关）"
