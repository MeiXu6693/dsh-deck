#!/usr/bin/env python3
"""Stage only the reviewed arm64 Janux binary. The Oronix APK is never installed or bundled."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

from runtime_contract import ABI, ROOT, inputs, require
HERE = Path(__file__).resolve().parent


def verify(path, lib):
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Expected a regular file at {path}")
    if path.stat().st_size != lib["bytes"]:
        raise ValueError(f"Janux size mismatch at {path}")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    if digest.hexdigest() != lib["sha256"]:
        raise ValueError(f"Janux digest mismatch at {path}")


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
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=".janux-", delete=False) as temp:
        staged = Path(temp.name)
    try:
        writer(staged)
        verify(staged, lib)
        os.replace(staged, path)
    finally:
        staged.unlink(missing_ok=True)


def prepare(pins, target, source=None, check=False):
    verify(HERE / "bwrap", pins["bwrap"])
    verify(ROOT / "app/src/janux/assets/janux/closure.json", pins["closure"])
    pin = pins["libjanux"]

    def stage(output):
        if source is not None:
            shutil.copyfile(source, output)
            return
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "oronix.apk"
            download(pins["oronix"], apk)
            verify(apk, pins["oronix"])
            with zipfile.ZipFile(apk) as archive:
                path = f"lib/{ABI}/{target.name}"
                require(archive.namelist().count(path) == 1 and archive.getinfo(path).file_size == pin["bytes"],
                        "Unexpected Janux binary")
                output.write_bytes(archive.read(path))

    if source is not None:
        verify(source, pin)
    ensure(target, pin, None if check else stage)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--inputs", default=os.environ.get("DECK_JANUX_INPUTS"))
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    pins, _ = inputs()
    target = ROOT / "artifacts/janux/libjanux.so"
    source = Path(args.inputs) / target.name if args.inputs else None
    prepare(pins, target, source, args.check)
    print("Verified", target.name, pins["libjanux"]["sha256"])


if __name__ == "__main__":
    main()
