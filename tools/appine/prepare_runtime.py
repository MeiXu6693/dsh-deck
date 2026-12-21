#!/usr/bin/env python3
"""Verify and atomically stage the only native build input from the recipe."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import NamedTemporaryFile

from runtime_contract import ABI, ROOT, inputs


def verify(path, lib):
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Expected a regular file at {path}")
    if path.stat().st_size != lib["bytes"]:
        raise ValueError(f"Appine size mismatch at {path}")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    if digest.hexdigest() != lib["sha256"]:
        raise ValueError(f"Appine digest mismatch at {path}")


def download(lib, path):
    subprocess.run([
        "curl", "--fail", "--location", "--proto", "=https", "--retry", "4", "--retry-all-errors",
        "--silent", "--show-error", "--max-filesize", str(lib["bytes"]), "--output", str(path), lib["url"],
    ], check=True)


def ensure(path, lib, writer):
    try:
        verify(path, lib)
        return
    except ValueError:
        if writer is None:
            raise
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, prefix=".appine-", delete=False) as temp:
        staged = Path(temp.name)
    try:
        writer(staged)
        verify(staged, lib)
        os.replace(staged, path)
    finally:
        staged.unlink(missing_ok=True)


def prepare(lib, source, target, *, fetch=False, check=False):
    ensure(source, lib, (lambda p: download(lib, p)) if fetch and not check else None)
    ensure(target, lib, None if check else lambda p: shutil.copyfile(source, p))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--inputs", help="existing directory of offline inputs")
    parser.add_argument("--app", default=ROOT / "app", type=Path, help="app module directory")
    parser.add_argument("--check", action="store_true", help="verify source and APK input without writing")
    args = parser.parse_args()
    recipe, _ = inputs(args.app)
    lib = recipe["libappine"]
    cache = Path(os.getenv("XDG_CACHE_HOME") or Path.home() / ".cache")
    source = Path(args.inputs) if args.inputs else cache / "deck" / lib["sha256"]
    target = args.app / "src/main/jniLibs" / ABI / lib["file"]
    prepare(lib, source / lib["file"], target, fetch=not args.inputs, check=args.check)
    print("Verified", lib["file"], lib["sha256"])


if __name__ == "__main__":
    try:
        main()
    except ValueError as error:
        raise SystemExit(str(error)) from error
