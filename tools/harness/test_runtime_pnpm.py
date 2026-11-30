#!/usr/bin/env python3
"""Pinned checks for the pnpm tooling baked into the Android runtime."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_runtime

assert build_runtime.PNPM_VERSION == "10.18.3"
assert build_runtime.PNPM_INTEGRITY.startswith("sha512-")
shim = build_runtime.pnpm_shim()
assert shim.startswith("#!/system/bin/sh\n")
assert "/opt/deck-harness/bin/node" in shim
assert "node_modules/pnpm/bin/pnpm.cjs" in shim
assert shim.endswith('"$@"\n')
print("pnpm runtime tooling: ok")
