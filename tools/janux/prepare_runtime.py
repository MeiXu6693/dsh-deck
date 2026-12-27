#!/usr/bin/env python3
"""Stage only the reviewed arm64 Janux binary. The Oronix APK is never installed or bundled."""
import argparse
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "appine"))
from runtime_contract import ABI, ROOT, inputs, require
# Use the same atomic verification and https-only transport as the Appine build.
from prepare_runtime import download, ensure, verify


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--inputs", default=os.environ.get("DECK_JANUX_INPUTS"))
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    inputs()
    pins = json.loads((HERE / "runtime.json").read_text())
    verify(HERE / "bwrap", pins["bwrap"])
    verify(ROOT / "app/src/janux/assets/janux/closure.json", pins["closure"])
    target = ROOT / "artifacts/janux/libjanux.so"
    pin = pins["libjanux"]

    def stage(output):
        if args.inputs:
            source = Path(args.inputs) / target.name
            verify(source, pin)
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

    if args.inputs:
        verify(Path(args.inputs) / target.name, pin)
    ensure(target, pin, None if args.check else stage)
    print("Verified", target.name, pin["sha256"])


if __name__ == "__main__":
    main()
