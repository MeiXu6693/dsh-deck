#!/usr/bin/env bash
set -euo pipefail
if [[ -r /data/git/.ssh/config ]]; then
    tower=(ssh -F /data/git/.ssh/config -o BatchMode=yes unraid)
else
    tower=(ssh -o BatchMode=yes root@100.122.93.11)
fi
"${tower[@]}" 'docker exec -w /src mika-dev bash -ceu '\''
key=$(base64 -w0 tools/device-probes/harness-runtime-public.der)
./gradlew :app:assembleDebug -PdevInstall "-PharnessRuntimePublicKey=$key" --max-workers=2
'\'''
