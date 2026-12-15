#!/usr/bin/env python3
"""Recreate the historical pnpm ZIP for offline inspection, outside APK assets."""

import base64
import hashlib
import io
from pathlib import Path
import sys
import tarfile
from urllib.request import urlopen
import zipfile

VERSION = "11.29.0"
SHA512 = "2RP5s3zV/meABS6Al3Ttq7e9z2mm5tm4/Ts4vAUvqKfYkbbCAaOPtQSgf/zi5ejCYu9U+49X22LyLTU6MLyKlg=="
OUTPUT = Path(__file__).resolve().parents[2] / "build/legacy/pnpm.zip"


def main():
    if len(sys.argv) > 1:
        package = Path(sys.argv[1]).read_bytes()
    else:
        url = f"https://registry.npmjs.org/pnpm/-/pnpm-{VERSION}.tgz"
        with urlopen(url, timeout=30) as response:
            package = response.read()
    if hashlib.sha512(package).digest() != base64.b64decode(SHA512):
        raise ValueError("pnpm package checksum mismatch")

    with tarfile.open(fileobj=io.BytesIO(package), mode="r:gz") as source:
        with zipfile.ZipFile(OUTPUT, "w", compression=zipfile.ZIP_DEFLATED) as output:
            for entry in source:
                if entry.isdir():
                    continue
                path = entry.name.split("/")
                if not entry.isfile() or path[0] != "package" or any(part in {"", ".", ".."} for part in path[1:]):
                    raise ValueError(f"Unexpected pnpm package entry: {entry.name}")
                info = zipfile.ZipInfo("/".join(path[1:]))
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = (entry.mode & 0o777) << 16
                with source.extractfile(entry) as data:
                    output.writestr(info, data.read())


if __name__ == "__main__":
    main()
