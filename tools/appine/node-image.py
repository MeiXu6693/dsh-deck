"""Derive the Node-only runtime from the verified historical toolchain archive."""
import gzip
import hashlib
import json
import os
from pathlib import Path
import sys
import tarfile


def sha(path):
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
        return digest.hexdigest()


def derive(source, target):
    if sha(source) != "5a5e5a04d12ea48b57e7c9638a3aa494e279e303de7537a5d11179e6b0113be7":
        raise ValueError("Unknown input image")
    tmp = target.with_suffix(".building")
    seen = set()
    size = 0
    try:
        with tarfile.open(source, "r|gz") as src, tmp.open("wb") as raw, \
                gzip.GzipFile(filename="", fileobj=raw, mode="wb", mtime=0, compresslevel=4) as gz, \
                tarfile.open(fileobj=gz, mode="w|", format=tarfile.GNU_FORMAT) as out:
            for member in src:
                name = member.name.rstrip("/")
                if name in {"opt/dsh", "opt/npm", "usr/bin/npm", "usr/bin/npx"} or name.startswith(("opt/dsh/", "opt/npm/")):
                    continue
                if (name.startswith("/") or ".." in name.split("/") or name in seen or
                        "node_modules" in name.split("/") or "/opt/dsh/" in member.linkname):
                    raise ValueError("Unexpected runtime entry: " + name)
                seen.add(name)
                data = src.extractfile(member) if member.isfile() else None
                member.name = name
                out.addfile(member, data)
                if member.isfile():
                    size += member.size
        if not {"usr/bin/node", "bin/tar", "etc/target"} <= seen:
            raise ValueError("Incomplete base image")
        os.replace(tmp, target)
    finally:
        tmp.unlink(missing_ok=True)
    print(json.dumps(dict(sha256=sha(target), bytes=target.stat().st_size,
                          unpackedBytes=size, entries=len(seen))))


if __name__ == "__main__":
    derive(Path(sys.argv[1]), Path(sys.argv[2]))
