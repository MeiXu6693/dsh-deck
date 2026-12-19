#!/usr/bin/env python3
"""Verify the pinned Appine JNI library. Debian 13 is installed on the device."""
import argparse
import hashlib
import os
import shutil
import sys
from pathlib import Path

from runtime_contract import inputs as runtime_inputs

ROOT = Path(__file__).resolve().parent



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
    app = Path(args.app)
    inputs = Path(args.inputs)
    manifest, _ = runtime_inputs(app)
    lib = manifest["libappine"]
    target = app / "src/main/jniLibs/arm64-v8a/libappine.so"
    source = inputs / "libappine.so"
    verify(source, lib["sha256"], lib["bytes"], "libappine input")
    if not args.check:
        copy_verified(source, target, lib["sha256"], lib["bytes"], "libappine")
    verify(target, lib["sha256"], lib["bytes"], "libappine APK input")
    print("Verified libappine.so", lib["sha256"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
