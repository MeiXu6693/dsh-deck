#!/usr/bin/env bash
# 24 项真机验收统一入口：自动组（A/B/F + C）一次跑完，最后列出需要人工确认的项。
# 用法: tools/acceptance/run-all.sh [adb-serial]
set -uo pipefail

SERIAL=${1:-$(adb devices | awk 'NR==2 {print $1}')}
if [ -z "${SERIAL:-}" ]; then
  echo '没有可用设备；先 adb connect <ip:port>'
  exit 2
fi

cd "$(dirname "$0")/../.."
echo "device: $SERIAL"
$ADB_CMD adb -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | sed 's/^/model: /'

fail=0
echo
echo '### A/B/F 组（verify-device.sh）'
bash tools/acceptance/verify-device.sh "$SERIAL" || fail=1

echo
echo '### C 组（phone-approval.sh）'
bash tools/acceptance/phone-approval.sh "$SERIAL" || fail=1

cat <<'EOS'

### 仍需人工确认（D/E 组）
  D1 普通对话/工具调用无回归；D2 聊天输入与发送正常；D3 设置页可打开
  E1 授权卡片点「允许一次」→ 卡片消失、工具继续
  E2 点「拒绝」→ agent 收到拒绝、不反复追问
  E3 卡片与原生 ask-user 卡片视觉一致（截图留档）
  E4 冷启动第一次手机调用不卡 110 秒（观察 1 次冷启动）
  E5 插件列表只有一条 Deck，版本显示 0.3.11
  E6 插件更新页能把组合包升到最新
EOS

echo
if [ $fail -eq 0 ]; then echo '自动组全部通过'; else echo '自动组存在失败项'; fi
exit $fail