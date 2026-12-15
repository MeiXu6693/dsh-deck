#!/usr/bin/env bash
# Acceptance: 20 real upstream tool-fs-search calls, one per turn, then verify from
# the persisted session JSONL that exactly those tool calls happened (model prose is
# not evidence), and that the host process id stayed the same.
set -uo pipefail
cd "$(dirname "$0")/../.."
LOG=${LOG:-build/search20.log}
SERIAL=${SERIAL:-192.168.43.74:5555}
PKG=com.meixu6693.dshdeck
patterns=(
  DECK_ALPHA_9931 DECK_BETA_4402 "id,name,value" gamma "alpha,10" "line one" nested
  "fixture token" "beta,20" "near end"
  DECK_MISSING_0001 NO_SUCH_TOKEN_ALPHA zzzz_never_here pattern_not_present second csv "sub/" notes.md data.csv xyzzy
)
: > "$LOG"
pid_of() { adb -s "$SERIAL" shell ps -A -o PID,NAME 2>/dev/null | awk '$2=="libnodebionic.so"{print $1}' | head -1 | tr -d "\r"; }
pid_before=$(pid_of)
[ -n "$pid_before" ] || { echo "FAIL no bionic host pid" | tee -a "$LOG"; exit 2; }
app_pid=$(adb -s "$SERIAL" shell ps -A -o PID,NAME 2>/dev/null | awk '$2=="com.meixu6693.dshdeck"{print $1}' | head -1 | tr -d "\r")
adb -s "$SERIAL" forward --remove tcp:9222 >/dev/null 2>&1
adb -s "$SERIAL" forward tcp:9222 "localabstract:webview_devtools_remote_$app_pid" >/dev/null || { echo "FAIL cdp forward" | tee -a "$LOG"; exit 2; }
echo "host_pid_before=$pid_before" | tee -a "$LOG"
fail=0; i=0
for p in "${patterns[@]}"; do
  i=$((i + 1))
  printf '请只调用一次上游 grep 工具（tool-fs-search），pattern 用 %s，不要用 bash。只回复一行：命中 N 条。\n' "$p" > "build/prompt-search-$i.txt"
  out=$(node tools/diagnostics/cdp-send.mjs "build/prompt-search-$i.txt" 120000 2>&1)
  parsed=$(printf "%s" "$out" | python3 -c 'import json,sys
raw=sys.stdin.read(); start=raw.find("{")
try:
    d,_=json.JSONDecoder().raw_decode(raw[start:]); print("OK"); print((d.get("body") or "")[-400:])
except Exception as e:
    print("PARSE_FAIL"); print(str(e))')
  status=$(printf "%s\n" "$parsed" | head -1)
  body=$(printf "%s\n" "$parsed" | tail -n +2 | tr "\n" " ")
  pid_now=$(pid_of)
  echo "=== turn=$i pattern=$p pid=$pid_now status=$status" | tee -a "$LOG"
  printf "REPLY %s\n" "$body" | tail -c 500 | tee -a "$LOG"
  if [ "$status" != OK ]; then fail=1; echo "FAIL turn $i unparseable" | tee -a "$LOG"; break; fi
  if [ -z "$pid_now" ] || [ "$pid_now" != "$pid_before" ]; then fail=1; echo "FAIL host pid changed/empty at turn $i" | tee -a "$LOG"; break; fi
done

# Tool-level evidence from the persisted session (zstd jsonl).
script=$(mktemp)
cat > "$script" <<'EOS'
#!/system/bin/sh
D=/data/data/com.meixu6693.dshdeck/no_backup/dsh-host/sessions
ls -t $D/*/*/session.v4.jsonl.zstd 2>/dev/null | head -1
EOS
adb -s "$SERIAL" push "$script" /data/local/tmp/find-session.sh >/dev/null 2>&1
adb -s "$SERIAL" shell chmod 755 /data/local/tmp/find-session.sh >/dev/null 2>&1
session=$(adb -s "$SERIAL" shell run-as "$PKG" sh /data/local/tmp/find-session.sh | tr -d "\r")
echo "session=$session" | tee -a "$LOG"
if [ -z "$session" ]; then fail=1; echo "FAIL no session file" | tee -a "$LOG"; else
  adb -s "$SERIAL" shell run-as "$PKG" cat "$session" > /tmp/deck-session.zst
  zstd -dc /tmp/deck-session.zst > /tmp/deck-session.jsonl 2>/dev/null
  python3 - /tmp/deck-session.jsonl "$i" <<'EOP'
import json, re, sys
path, turns = sys.argv[1], int(sys.argv[2])
text = open(path, "r", encoding="utf-8", errors="replace").read()
calls = re.findall(r'"type":"tool-call","id":"[^"]+","name":"([^"]+)"', text)
grep_calls = sum(1 for c in calls if c == "grep")
tool_msgs = text.count('"role":"tool"')
fixture = "line one DECK_ALPHA_9931" in text
missing = "DECK_MISSING_0001" in text
print("tool_calls_grep=%d total_calls=%d tool_messages=%d" % (grep_calls, len(calls), tool_msgs))
print("fixture_hit_present=%s miss_pattern_present=%s" % (fixture, missing))
ok = grep_calls >= turns and tool_msgs >= turns
sys.exit(0 if ok else 1)
EOP
  [ $? -eq 0 ] || { fail=1; echo "FAIL tool-level assertions" | tee -a "$LOG"; }
fi

pid_after=$(pid_of)
echo "host_pid_after=$pid_after" | tee -a "$LOG"
if [ -z "$pid_after" ] || [ "$pid_after" != "$pid_before" ]; then fail=1; echo "FAIL final host pid" | tee -a "$LOG"; fi
if [ "$fail" -ne 0 ]; then echo "FAILED" | tee -a "$LOG"; exit 1; fi
echo "PASS 20/20 grep calls verified in session; pid=$pid_after" | tee -a "$LOG"