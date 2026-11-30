#!/usr/bin/env bash
set -euo pipefail
dir=$(cd "$(dirname "$0")" && pwd)
bash "$dir/deck-push-sidebar.sh"
python3 "$dir/deck-stage-settings.py"
