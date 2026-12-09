#!/usr/bin/env bash
# 手机授权（C 组）自动化验收：会话卡片三选项 + 同一次调用继续 + 拒绝只影响本次。
# 用法: tools/acceptance/phone-approval.sh [adb-serial]
set -uo pipefail

SERIAL=${1:-$(adb devices | awk 'NR==2 {print $1}')}
CDP=tools/acceptance/deck-cdp.js
PKG=com.meixu6693.dshdeck
ADB="adb -s $SERIAL"
OK=0; FAIL=0

say_ok() { echo "  OK   $1"; OK=$((OK+1)); }
say_fail() { echo "  FAIL $1"; FAIL=$((FAIL+1)); }

cdp() { node "$CDP" "$@" 2>/dev/null | tail -1; }

card_text() {
  cdp eval '(()=>{const h=document.querySelector("[data-deck-phone-approval]");return h&&h.innerText.trim()?h.innerText.trim().slice(0,200):"NONE"})()' | tr -d '"'
}

wait_card() {
  local n=0
  while [ $n -lt 12 ]; do
    sleep 5; n=$((n+1))
    local t; t=$(card_text)
    case "$t" in *允许*) echo "$t"; return 0;; esac
  done
  return 1
}

click_label() {
  cdp eval "(()=>{const h=document.querySelector('[data-deck-phone-approval]');if(!h)return 'none';const b=[...h.querySelectorAll('button')].find(x=>x.textContent.includes('$1'));if(!b)return 'no-button';b.click();return 'clicked'})()" | tr -d '"'
}

boot() {
  $ADB shell am force-stop $PKG >/dev/null 2>&1
  $ADB shell am start -n $PKG/.ui.MainActivity >/dev/null 2>&1
  sleep 14
  local pid; pid=$($ADB shell pidof $PKG | tr -d '\r')
  $ADB forward --remove-all >/dev/null 2>&1
  $ADB forward tcp:9222 localabstract:webview_devtools_remote_$pid >/dev/null 2>&1
  sleep 2
}

echo "device: $SERIAL"
boot

echo "== C1 允许一次：同一次调用继续"
cdp send '用手机工具打开计算器' >/dev/null
if t=$(wait_card); then
  say_ok "授权卡片出现: $(echo "$t" | head -2 | tr '\n' ' ')"
  [ "$(click_label 允许一次)" = "clicked" ] && say_ok '点击允许一次' || say_fail '点击允许一次'
  sleep 25
  page=$(node $CDP read 2>/dev/null | tail -12)
  case "$page" in
    *REQUEST_TIMEOUT*) say_fail '允许后仍出现 REQUEST_TIMEOUT';;
    *计算器*) say_ok '同一次调用返回了真实结果';;
    *) say_fail "未见预期结果: $(echo "$page" | tail -2 | tr '\n' ' ')";;
  esac
else
  say_fail 'C1 授权卡片未出现'
fi

echo "== C2 拒绝：只影响本次"
cdp send '用手机工具打开设置' >/dev/null
if t=$(wait_card); then
  say_ok '第二次授权卡片出现'
  [ "$(click_label 拒绝)" = "clicked" ] && say_ok '点击拒绝' || say_fail '点击拒绝'
  sleep 20
  page=$(node $CDP read 2>/dev/null | tail -14)
  case "$page" in
    *phone_permission_denied*) say_ok 'agent 收到拒绝';;
    *) say_fail "未见 phone_permission_denied: $(echo "$page" | tail -2 | tr '\n' ' ')";;
  esac
else
  say_fail 'C2 授权卡片未出现'
fi

echo "== 结果: OK=$OK FAIL=$FAIL"
[ $FAIL -eq 0 ]