#!/usr/bin/env bash
# 找到当前 WebView 调试 socket 并把宿主机端口转发过去（App 重启后要重跑）。
# 用法：ADB=/path/to/adb bash adb-forward-webview.sh [端口，默认 9222]
set -euo pipefail

PORT="${1:-9222}"
ADB="${ADB:-adb}"

sock="$("$ADB" shell cat /proc/net/unix 2>/dev/null | grep -o 'webview_devtools_remote_[0-9]*' | head -1 | tr -d '\r')"
if [ -z "${sock}" ]; then
  echo "找不到 webview_devtools_remote socket：先确认构建可调试、开启 WebView 调试并重启 App（见 SKILL.md 第 1 节）。" >&2
  exit 1
fi

"$ADB" forward --remove "tcp:${PORT}" >/dev/null 2>&1 || true
"$ADB" forward "tcp:${PORT}" "localabstract:${sock}" >/dev/null
echo "forwarded tcp:${PORT} -> ${sock}"
curl -s --max-time 8 "http://127.0.0.1:${PORT}/json/list"
echo
