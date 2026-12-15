"""Derive the Node-only runtime from the verified historical toolchain archive."""
import gzip
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile


class NodeTarInfo(tarfile.TarInfo):
    """Use the tested GNU tar encoding even when Python omits unused device fields."""

    @staticmethod
    def _create_header(info, format, encoding, errors):
        header = bytearray(tarfile.TarInfo._create_header(info, format, encoding, errors))
        if info.get("type") not in (tarfile.CHRTYPE, tarfile.BLKTYPE):
            # major and minor are octal zero in the original APK's tar headers.
            header[329:345] = b"0000000\0" * 2
            header[148:156] = b"        "
            header[148:156] = b"%06o\0 " % sum(header)
        return bytes(header)


def sha(path):
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
        return digest.hexdigest()


def verify_tar(path):
    # The decompressed tar must match the tested Node image byte for byte,
    # independently of the compressor used by the build machine.
    digest = hashlib.sha256()
    with gzip.open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    actual = digest.hexdigest()
    print("Node tar sha256", actual)
    if actual != "56d368352acb1f4db2d80f93f26b3eb1ea2719b5571a4af2c3d40ec115b9a718":
        raise ValueError("Unexpected uncompressed Node image")


def derive(source, target):
    if sha(source) != "5a5e5a04d12ea48b57e7c9638a3aa494e279e303de7537a5d11179e6b0113be7":
        raise ValueError("Unknown input image")
    tmp = target.with_suffix(".building")
    seen = set()
    size = 0
    try:
        # GNU gzip -n uses a fixed header and avoids platform zlib differences.
        with tarfile.open(source, "r|gz", tarinfo=NodeTarInfo) as src, tmp.open("wb") as raw, \
                subprocess.Popen(["gzip", "-n", "-4"], stdin=subprocess.PIPE, stdout=raw,
                                 env={k: v for k, v in os.environ.items() if k != "GZIP"}) as gzip:
            with tarfile.open(fileobj=gzip.stdin, mode="w|", format=tarfile.GNU_FORMAT) as out:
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
            gzip.stdin.close()
            if gzip.wait() != 0:
                raise RuntimeError("GNU gzip failed")
        if not {"usr/bin/node", "bin/tar", "etc/target"} <= seen:
            raise ValueError("Incomplete base image")
        verify_tar(tmp)
        os.replace(tmp, target)
    finally:
        tmp.unlink(missing_ok=True)
    print(json.dumps(dict(sha256=sha(target), bytes=target.stat().st_size,
                          unpackedBytes=size, entries=len(seen))))


if __name__ == "__main__":
    derive(Path(sys.argv[1]), Path(sys.argv[2]))
