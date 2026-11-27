#!/usr/bin/env bash
set -euo pipefail
dir=$(cd "$(dirname "$0")" && pwd)
bash "$dir/mika-push-sidebar.sh"
python3 "$dir/mika-stage-settings.py"
