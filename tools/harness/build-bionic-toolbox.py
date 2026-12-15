#!/usr/bin/env python3
"""Build the bionic GNU bash + CPython 3 toolbox that ships inside Deck's APK.

Inputs are pinned in tools/harness/bionic-toolbox.json. The script:
  1. downloads/extracts the pinned Termux packages,
  2. walks every DT_NEEDED of the two executables plus all CPython extension
     modules, copying each bionic library into app/src/main/jniLibs/arm64-v8a
     under a lib*.so packaging name (Android's APK build drops other names),
  3. rewrites DT_NEEDED/DT_SONAME in place with tools/harness/elf-replace-needed.py
     (shortening only, so file layout and size stay identical),
  4. packages the CPython standard library as an asset zip that the app extracts
     into files/sandbox/toolbox/usr at first host start.

Requirements: python3, curl, dpkg-deb, sha256sum (Linux build host).
"""
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MANIFEST = os.path.join(ROOT, "tools/harness/bionic-toolbox.json")
OUT = os.path.join(ROOT, "app/src/main/jniLibs/arm64-v8a")
CACHE = os.path.join(ROOT, "build/toolbox")
STAGE = os.path.join(CACHE, "stage")
DOWNLOADS = os.path.join(CACHE, "downloads")
PATCHER = os.path.join(ROOT, "tools/harness/elf-replace-needed.py")
SYSTEM = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libstdc++.so"}


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fetch(deb, expected, mirror):
    name = os.path.basename(deb).replace("%3A", ":")
    path = os.path.join(DOWNLOADS, name)
    if not os.path.isfile(path) or sha256(path) != expected:
        os.makedirs(DOWNLOADS, exist_ok=True)
        url = mirror + "/" + deb.replace(":", "%3A")
        subprocess.run(["curl", "-fL", "--retry", "3", "--max-time", "300", "-o", path, url], check=True)
    if sha256(path) != expected:
        raise SystemExit("sha256 mismatch: " + path)
    return path


def elf_names(path):
    """Return (needed list, soname) for an ELF64 LE file, or (None, None)."""
    try:
        with open(path, "rb") as handle:
            data = handle.read()
    except OSError:
        return None, None
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return None, None
    u64 = lambda o: struct.unpack_from("<Q", data, o)[0]
    u32 = lambda o: struct.unpack_from("<I", data, o)[0]
    u16 = lambda o: struct.unpack_from("<H", data, o)[0]
    phoff, phentsize, phnum = u64(0x20), u16(0x36), u16(0x38)
    loads, dyn = [], None
    for index in range(phnum):
        base = phoff + index * phentsize
        kind, offset, vaddr, filesz = u32(base), u64(base + 0x08), u64(base + 0x10), u64(base + 0x20)
        if kind == 1:
            loads.append((vaddr, offset, filesz))
        elif kind == 2:
            dyn = (offset, filesz)
    if dyn is None:
        return None, None

    def to_offset(vaddr):
        for start, offset, size in loads:
            if start <= vaddr < start + size:
                return offset + (vaddr - start)
        return None

    strtab, soname, needed = None, None, []
    offset, size = dyn
    for index in range(size // 16):
        tag, value = struct.unpack_from("<QQ", data, offset + index * 16)
        if tag == 0:
            break
        if tag == 5:
            strtab = value
        elif tag == 1:
            needed.append(value)
        elif tag == 14:
            soname = value
    if strtab is None:
        return None, None
    base = to_offset(strtab)
    if base is None:
        return None, None

    def text(at):
        end = data.index(b"\x00", base + at)
        return data[base + at:end].decode("utf-8", "replace")

    return [text(value) for value in needed], (text(soname) if soname is not None else None)


def packaged_name(name):
    if re.fullmatch(r"lib[^/]*\.so", name):
        return name
    match = re.fullmatch(r"(lib[^.]+)\.so(\..*)?", name)
    if not match:
        raise SystemExit("cannot derive a lib*.so name from " + name)
    return match.group(1) + ".so"


def main():
    manifest = json.load(open(MANIFEST))
    mirror = manifest["mirror"]
    if os.path.isdir(STAGE):
        shutil.rmtree(STAGE)
    os.makedirs(STAGE)

    for package in manifest["packages"]:
        deb = fetch(package["deb"], package["sha256"], mirror)
        subprocess.run(["dpkg-deb", "-x", deb, STAGE], check=True)

    providers, by_name = {}, {}
    for base, _, files in os.walk(STAGE):
        for name in files:
            path = os.path.join(base, name)
            needed, soname = elf_names(path)
            if needed is None:
                continue
            by_name.setdefault(name, path)
            if soname:
                providers.setdefault(soname, path)

    prefix = "data/data/com.termux/files/usr/"
    roots = [os.path.join(STAGE, item["from"]) for item in manifest["executables"]]
    stdlib = os.path.join(STAGE, manifest["stdlib"]["from"])
    for base, _, files in os.walk(stdlib):
        for name in files:
            if ".so" in name:
                roots.append(os.path.join(base, name))

    renames = {}  # stage path -> {old: new}
    shipped = {}  # packaged name -> stage provider path
    queue = list(roots)
    seen = set()
    while queue:
        path = queue.pop()
        if path in seen:
            continue
        seen.add(path)
        needed, soname = elf_names(path)
        if needed is None:
            continue
        mapping = renames.setdefault(path, {})
        for name in needed:
            if name in SYSTEM:
                continue
            provider = providers.get(name) or by_name.get(name)
            if provider is None:
                raise SystemExit("missing provider for DT_NEEDED %s (consumer %s)" % (name, path))
            new = packaged_name(name)
            if new not in shipped:
                shipped[new] = provider
                target = os.path.join(OUT, new)
                # Always refresh: earlier ad-hoc pushes may have left older builds behind.
                shutil.copy2(provider, target)
                queue.append(provider)
            if name != new:
                mapping[name] = new
            providers.setdefault(new, provider)

    # Consumers: roots stay in the stage (stdlib zip / executables copy) and are patched in place.
    for path, mapping in renames.items():
        if mapping:
            args = [sys.executable, PATCHER, path] + ["%s=%s" % (old, new) for old, new in mapping.items()]
            subprocess.run(args, check=True)

    # Shipped libraries: patch their own SONAME and any DT_NEEDED renames.
    for packaged, provider in shipped.items():
        target = os.path.join(OUT, packaged)
        _, soname = elf_names(target)
        mapping = dict(renames.get(provider, {}))
        if soname and soname != packaged:
            mapping[soname] = packaged
        if mapping:
            args = [sys.executable, PATCHER, target] + ["%s=%s" % (old, new) for old, new in mapping.items()]
            subprocess.run(args, check=True)
        renames[target] = mapping

    # Executables -> jniLibs names (patched copies of the stage roots).
    for item in manifest["executables"]:
        source = os.path.join(STAGE, item["from"])
        target = os.path.join(OUT, item["to"])
        shutil.copy2(source, target)
        os.chmod(target, 0o755)

    # CPython standard library asset zip: entries are relative to the usr prefix so the
    # app can extract straight into files/sandbox/toolbox/usr.
    asset = os.path.join(ROOT, manifest["stdlib"]["asset"])
    os.makedirs(os.path.dirname(asset), exist_ok=True)
    with zipfile.ZipFile(asset, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for base, _, files in os.walk(stdlib):
            for name in files:
                path = os.path.join(base, name)
                archive.write(path, os.path.relpath(path, os.path.join(STAGE, "data/data/com.termux/files/usr")))

    print("== shipped libraries")
    total = 0
    for name in sorted(shipped):
        size = os.path.getsize(os.path.join(OUT, name))
        total += size
        print("  %-28s %d" % (name, size))
    print("== executables")
    for item in manifest["executables"]:
        target = os.path.join(OUT, item["to"])
        print("  %-28s %d" % (item["to"], os.path.getsize(target)))
    print("== stdlib asset %s %d bytes" % (os.path.relpath(asset, ROOT), os.path.getsize(asset)))
    print("== total jniLibs bytes %d" % total)


if __name__ == "__main__":
    main()
