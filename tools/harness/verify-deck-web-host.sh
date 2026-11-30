#!/usr/bin/env bash
# 25053（violin）上验收 Deck DSH Web host 的「动态端口 + 常驻通知 + 意外退出自动恢复」。
#
# 前提：宿主生命周期改动已编译安装。
# 用法：SERIAL=192.168.82.95:34019 bash tools/harness/verify-deck-web-host.sh
# 只做只读检查 + 强停/冷启 + kill host；不安装、不改设置。
set -uo pipefail

ADB=${ADB:-adb}
SERIAL=${SERIAL:-192.168.82.95:34019}
PKG=com.meixu6693.dshdeck.harness
ACT=$PKG/com.meixu6693.dshdeck.ui.MainActivity
fail=0

ok() { printf 'PASS %s\n' "$*"; }
bad() { printf 'FAIL %s\n' "$*"; fail=1; }
say() { printf '\n== %s ==\n' "$*"; }
sh_() { "$ADB" -s "$SERIAL" shell "$@" 2>/dev/null; }
ready_count() { sh_ logcat -d -s DeckWebShellHost:I | grep -c 'dsh web ready on http://127.0.0.1:'; }

"$ADB" connect "$SERIAL" >/dev/null 2>&1 || true

say '1. 冷启'
sh_ am force-stop "$PKG"
sh_ logcat -c
sh_ am start -W -n "$ACT" >/dev/null

say '2. 等 host 打出访问地址'
port=""
for _ in $(seq 1 60); do
  sleep 1
  line=$(sh_ logcat -d -s DeckWebShellHost:I | grep -o 'dsh web ready on http://127.0.0.1:[0-9]*' | tail -1)
  if [ -n "$line" ]; then port=${line##*:}; break; fi
done
if [ -n "$port" ]; then ok "host 就绪，端点端口=$port"; else bad '60s 内没有就绪日志'; fi

say '2b. 常驻通知必须是「服务运行中」'
if sh_ dumpsys notification --noredact 2>/dev/null | grep -q '服务运行中'; then
  ok '通知栏有「服务运行中」'
else
  bad '没有找到含「服务运行中」的常驻通知'
fi

say '3. 启动参数必须是 --port 0（不再固定 43199）'
node_pid=$(sh_ ps -A -o PID,NAME | awk '$2=="node" {print $1}' | head -1)
if [ -n "${node_pid:-}" ]; then
  cmdline=$(sh_ run-as "$PKG" cat /proc/"$node_pid"/cmdline | tr '\0' ' ')
  case "$cmdline" in
    *'--port 0'*) ok 'node 启动参数含 --port 0' ;;
    *'--port 43199'*) bad '仍然是固定端口 43199' ;;
    *) bad "启动参数里没有 --port 0：$cmdline" ;;
  esac
else
  bad '没有找到 host 的 node 进程'
fi

say '4. 意外退出后自动恢复一次（先让宿主跑满 30s，避免刚启动就杀）'
sleep 30
before=$(ready_count)
node_pid=$(sh_ ps -A -o PID,NAME | awk '$2=="node" {print $1}' | head -1)
if [ -n "${node_pid:-}" ]; then
  sh_ run-as "$PKG" kill -TERM "$node_pid" >/dev/null 2>&1 || sh_ kill -TERM "$node_pid" >/dev/null 2>&1 || true
fi
exited=0
for _ in $(seq 1 15); do
  sleep 1
  if sh_ logcat -d -s DeckWebShellHost:I | grep -q 'dsh web exited code='; then exited=1; break; fi
done
[ "$exited" = 1 ] && ok '记录到 host 退出码' || bad '15s 内没有退出日志'
recovered=0
for _ in $(seq 1 30); do
  sleep 1
  if [ "$(ready_count)" -gt "$before" ]; then recovered=1; break; fi
done
[ "$recovered" = 1 ] && ok '意外退出后自动恢复了一次' || bad '30s 内没有自动恢复'

say '5. 第二次意外退出只提示、不再自动重启'
before=$(ready_count)
sleep 5
node_pid=$(sh_ ps -A -o PID,NAME | awk '$2=="node" {print $1}' | head -1)
if [ -n "${node_pid:-}" ]; then
  sh_ run-as "$PKG" kill -9 "$node_pid" >/dev/null 2>&1 || sh_ kill -9 "$node_pid" >/dev/null 2>&1 || true
fi
exited=0
for _ in $(seq 1 15); do
  sleep 1
  if sh_ logcat -d -s DeckWebShellHost:I | grep -q 'dsh web exited code=137'; then exited=1; break; fi
done
[ "$exited" = 1 ] && ok '记录到 code=137 退出' || bad '没有记录到 code=137'
sleep 8
if [ "$(ready_count)" -gt "$before" ]; then bad '第二次退出后又自动重启了（应当交回用户重试）'; else ok '没有再次自动重启'; fi

say '结论'
if [ "$fail" = 0 ]; then echo '全部通过'; else echo '有失败项，见上面 FAIL'; fi
exit "$fail"
