#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
cache="${1:-${XDG_CACHE_HOME:-$HOME/.cache}/deck/runtime-5a5e5a04d12e}"
mkdir -p "$cache"
base=https://github.com/MeiXu6693/dsh-deck/releases/download/runtime-5a5e5a04d12e
for asset in rootfs.tar.gz libappine.so; do
    if [[ ! -f "$cache/$asset" ]]; then
        curl --fail --location --proto '=https' --retry 4 --retry-all-errors --silent --show-error \
             --output "$cache/$asset.part" "$base/$asset"
        mv "$cache/$asset.part" "$cache/$asset"
    fi
done
cp app/src/main/assets/harness/pnpm.zip "$cache/pnpm.zip"
python3 tools/appine/prepare-runtime.py --inputs "$cache"
python3 tools/appine/prepare-runtime.py --inputs "$cache" --check
