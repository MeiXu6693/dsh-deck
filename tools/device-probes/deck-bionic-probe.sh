#!/usr/bin/env bash
# Read-only + cold-start probe for the bionic direct-run host.
# Usage: SERIAL=192.168.3.37:5555 bash tools/device-probes/deck-bionic-probe.sh [--launch]
# It never uninstalls, never clears app data, and only creates the debug marker
# files/sandbox/bionic-node when --launch is passed.
set -uo pipefail
ADB=${ADB:-adb}
SERIAL=${SERIAL:-192.168.3.37:5555}
PKG=${PKG:-com.meixu6693.dshdeck}
ACT=$PKG/com.meixu6693.dshdeck.ui.MainActivity
LAUNCH=${1:-}

"$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
d() { "$ADB" -s "$SERIAL" "$@"; }
say() { printf '\n== %s ==\n' "$*"; }
fail() { printf 'FAIL %s\n' "$*"; }

say 'device'
d shell -n getprop ro.product.model; d shell -n getprop ro.build.version.sdk
d shell -n dumpsys package "$PKG" | grep -E 'versionName|versionCode' | head -2

APK=$(d shell -n pm path "$PKG" | sed -n '1s/^package://p')
DIR=${APK%/*}
NATIVE=$DIR/lib/arm64
[[ -d $NATIVE ]] || NATIVE=$DIR/lib/arm64-v8a
say "nativeLibraryDir=$NATIVE"
d shell -n "ls -l $NATIVE" 2>/dev/null | sed -n '1,30p'

say 'installed native digests'
for f in libnodebionic.so libz.so libicrypto.so libcrypto.so libssl.so libicuuc.so libicui18n.so libicudata.so libcares.so libsqlite3.so libc++_shared.so libdeckrg.so libpcre2-8.so; do
  d shell -n "sha256sum $NATIVE/$f 2>/dev/null" | awk '{print $1"  "$2}'
done

say 'node probe (run-as, no app change)'
d shell -n "run-as $PKG sh -c 'export LD_LIBRARY_PATH=$NATIVE; $NATIVE/libnodebionic.so -e \"console.log(JSON.stringify({v:process.version,p:process.platform,a:process.arch,e:process.execPath}))\"' " 2>&1 | tail -5

say 'rg probe (run-as, no app change)'
d shell -n "run-as $PKG $NATIVE/libdeckrg.so --version" 2>&1 | head -3

if [[ $LAUNCH == --launch ]]; then
  say 'enable bionic marker + cold start'
  d shell -n "run-as $PKG touch files/sandbox/bionic-node" || fail 'marker'
  d shell -n am force-stop "$PKG"
  d shell -n logcat -c
  d shell -n am start -W -n "$ACT" >/dev/null
  for i in $(seq 1 90); do
    sleep 1
    if d shell -n logcat -d -s DeckWebShellHost:I | grep -q 'dsh web ready on http://127.0.0.1:'; then
      printf 'PASS host ready after %ss\n' "$i"; break
    fi
    if (( i == 90 )); then printf 'FAIL no ready log in 90s\n'; fi
  done
  say 'node processes'
  d shell -n ps -A -o PID,PPID,RSS,NAME | grep -E 'node|dshdeck' | head -10
  say 'host stderr tail'
  d shell -n run-as "$PKG" tail -60 files/sandbox/host-stderr.log 2>&1 | tail -60
  say 'logcat host lines'
  d shell -n logcat -d | grep -E 'DeckDirect|DeckWebShellHost|HarnessHost|libnodebionic|CANNOT LINK' | tail -40
fi
