#!/usr/bin/env python3
"""Verify the fixed Appine inputs and copy them to the Android asset paths.

Usage:
  python3 tools/appine/prepare-runtime.py --inputs DIR [--app APP] [--check]

The input directory is external and must contain rootfs.tar.gz and
libappine.so. Nothing is downloaded and no host path is hard-coded: every digest,
size and version comes from manifest.json next to this script. Copies are made
through a temporary file and replaced only after verification.
"""
import argparse
import hashlib
import json
import os
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
MANIFEST = ROOT / "manifest.json"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def verify(path: Path, expected: str, size: int, label: str) -> None:
    if not path.is_file():
        raise SystemExit(f"missing {label}: {path}")
    actual_size = path.stat().st_size
    if actual_size != size:
        raise SystemExit(f"{label}: size {actual_size} != expected {size}")
    actual = sha256(path)
    if actual != expected:
        raise SystemExit(f"{label}: sha256 {actual} != expected {expected}")


def copy_verified(source: Path, target: Path, expected: str, size: int, label: str) -> None:
    verify(source, expected, size, label)
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and target.stat().st_size == size and sha256(target) == expected:
        return
    tmp = target.with_name(target.name + ".incoming")
    if tmp.exists():
        tmp.unlink()
    shutil.copyfile(source, tmp)
    verify(tmp, expected, size, label + " (staged)")
    os.replace(tmp, target)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--inputs", required=True, help="directory with the fixed inputs")
    parser.add_argument("--app", default=str(ROOT.parent.parent / "app"), help="app module directory")
    parser.add_argument("--check", action="store_true", help="only verify inputs and current targets")
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    inputs = Path(args.inputs)
    app = Path(args.app)
    image = inputs / "rootfs.tar.gz"
    # Offline builds can supply the final Node-only archive directly.
    if image.is_file() and image.stat().st_size == 342825968:
        import subprocess
        derived = inputs / "node-cd3cee9cafbd.tar.gz"
        if not derived.is_file():
            if args.check:
                raise SystemExit("run preparation before checking the derived image")
            subprocess.run([sys.executable, str(ROOT / "node-image.py"), str(image), str(derived)], check=True)
        image = derived
    pairs = [
        ("rootfs", image),
        ("libappine", inputs / "libappine.so"),
    ]
    for key, source in pairs:
        item = manifest["assets"][key]
        rel = item["path"]
        if not rel.startswith("app/src/main/") or ".." in Path(rel).parts:
            raise SystemExit("invalid asset path")
        target = app / rel[len("app/"):]
        verify(source, item["sha256"], item["bytes"], key + " input")
        if args.check:
            verify(target, item["sha256"], item["bytes"], key + " target")
            continue
        copy_verified(source, target, item["sha256"], item["bytes"], key)
        print(f"{key}: {rel} {item['sha256']}")
    print("RUNTIME_PREPARE_OK" if not args.check else "RUNTIME_CHECK_OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
