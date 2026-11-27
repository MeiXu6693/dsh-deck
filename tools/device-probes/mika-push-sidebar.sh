#!/usr/bin/env bash
set -euo pipefail
serial=${MIKA_ADB_SERIAL:-192.168.3.33:34801}
[[ $serial =~ ^[0-9.]+:[0-9]+$ ]]
if [[ -r /data/git/.ssh/config ]]; then
    tower=(ssh -F /data/git/.ssh/config -o BatchMode=yes unraid)
else
    tower=(ssh -o BatchMode=yes root@100.122.93.11)
fi
"${tower[@]}" bash -s -- "$serial" <<'TOWER'
set -euo pipefail
pid=$(ss -ltnp | sed -n 's/.*127\.0\.0\.1:5037 .*pid=\([0-9]*\).*/\1/p' | head -1)
apk=/mnt/cache/mika-dev/build-app/outputs/apk/debug/app-debug.apk
test -n "$pid"
test -s "$apk"
/proc/"$pid"/root/opt/platform-tools/adb -s "$1" push "$apk" /sdcard/Download/Mika-Harness-dev.apk
TOWER
