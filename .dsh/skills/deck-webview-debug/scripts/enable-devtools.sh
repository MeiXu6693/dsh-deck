#!/usr/bin/env bash
# 正式包开/关 WebView 调试：写或删 App 外部目录里的开关文件，再重启 Deck 生效。
# 用法：bash enable-devtools.sh [on|off]
set -euo pipefail

ACTION="${1:-on}"
ADB="${ADB:-adb}"
PKG="${PKG:-com.meixu6693.dshdeck}"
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
  || echo "（还没看到调试 socket，再等几秒或重启一次 App）"
