#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
# Copyright (c) 2026 Deck authors
"""Copy the built x86_64 emulator runtime into the app source set used by -Px86Runtime.

Reads build/x86-runtime (rootfs/rootfs.tar.xz + rootfs/runtime.json + lib/*.so),
verifies the recorded SHA-256 and the ELF machine, copies the asset and native
libraries into app/src/x86Runtime/, and rewrites the two variants in
BundledRuntime.kt. The arm64 values are read back from the existing Kotlin file and
copied through unchanged; nothing is downloaded and no arm64 asset is touched.

Usage:
  tools/sandbox/install-x86-runtime.py            copy and regenerate BundledRuntime.kt
  tools/sandbox/install-x86-runtime.py --check    verify sources and that copies are current
"""
import argparse
import hashlib
import importlib.util
import json
import os
import re
import shutil
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SOURCE = os.path.join(ROOT, "build", "x86-runtime")
ASSET = os.path.join(ROOT, "app", "src", "x86Runtime", "assets", "runtime", "rootfs-x86_64.tar.xz")
JNI = os.path.join(ROOT, "app", "src", "x86Runtime", "jniLibs", "x86_64")
IGNORE = os.path.join(ROOT, "app", "src", "x86Runtime", ".gitignore")
META = os.path.join(ROOT, "tools", "sandbox", "runtime", "rootfs-x86_64.json")
KOTLIN = os.path.join(ROOT, "app", "src", "main", "java", "com", "meixu6693", "dshdeck", "cap", "sandbox", "BundledRuntime.kt")
LIBS = ("libdeckrun.so", "libproot.so", "libproot_loader.so")


def die(message):
    print(f"install-x86-runtime: {message}", file=sys.stderr)
    sys.exit(1)


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as source:
        for block in iter(lambda: source.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def copy_atomic(source, target, mode):
    os.makedirs(os.path.dirname(target), exist_ok=True)
    tmp = target + ".tmp"
    shutil.copyfile(source, tmp)
    os.chmod(tmp, mode)
    os.replace(tmp, target)


def check_x86_64_elf(path):
    with open(path, "rb") as f:
        header = f.read(20)
    if header[:4] != b"\x7fELF" or header[4] != 2 or header[5] != 1:
        die(f"{os.path.relpath(path, ROOT)} is not a 64-bit little-endian ELF")
    if int.from_bytes(header[18:20], "little") != 62:
        die(f"{os.path.relpath(path, ROOT)} is not an x86_64 ELF")


def parse_arm(text):
    def string(name):
        m = re.search(r'^    const val ' + name + r' = "([^"]+)"$', text, re.MULTILINE)
        if not m:
            die(f"BundledRuntime.kt: no arm64 const val {name}; regenerate it with tools/sandbox/build-runtime.py")
        return m.group(1)

    def number(name):
        m = re.search(r"^    const val " + name + r" = (\d+)L?$", text, re.MULTILINE)
        if not m:
            die(f"BundledRuntime.kt: no arm64 const val {name}; regenerate it with tools/sandbox/build-runtime.py")
        return int(m.group(1))

    return {
        "asset": string("ASSET"),
        "version": string("VERSION"),
        "sha256": string("SHA256"),
        "bytes": number("BYTES"),
        "file_bytes": number("FILE_BYTES"),
        "entries": number("ENTRIES"),
    }


def generator():
    path = os.path.join(ROOT, "tools", "sandbox", "build-runtime.py")
    spec = importlib.util.spec_from_file_location("deck_build_runtime", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--runtime-dir", default=SOURCE, help="build/x86-runtime produced by the build scripts")
    ap.add_argument("--check", action="store_true", help="verify only; exit 1 when the app copies are stale")
    args = ap.parse_args()
    source = os.path.abspath(args.runtime_dir)
    source_asset = os.path.join(source, "rootfs", "rootfs.tar.xz")
    source_meta = os.path.join(source, "rootfs", "runtime.json")
    required = [source_asset, source_meta] + [os.path.join(source, "lib", n) for n in LIBS]
    for path in required:
        if not os.path.isfile(path):
            die(f"missing {os.path.relpath(path, ROOT)}; build the x86_64 runtime into {os.path.relpath(source, ROOT)} first")

    with open(source_meta, encoding="utf-8") as f:
        info = json.load(f)
    if info.get("arch") != "x86_64":
        die(f"{os.path.relpath(source_meta, ROOT)}: expected arch x86_64, got {info.get('arch')}")
    for field in ("version", "sha256", "bytes", "fileBytes", "entries"):
        if not info.get(field):
            die(f"{os.path.relpath(source_meta, ROOT)}: missing {field}")
    actual = sha256(source_asset)
    if actual != info["sha256"]:
        die(f"{os.path.relpath(source_asset, ROOT)}: sha256 {actual} does not match runtime.json")
    for name in LIBS:
        check_x86_64_elf(os.path.join(source, "lib", name))

    x86 = {
        "asset": "runtime/rootfs-x86_64.tar.xz",
        "version": info["version"],
        "sha256": info["sha256"],
        "bytes": info["bytes"],
        "file_bytes": info["fileBytes"],
        "entries": info["entries"],
    }
    with open(KOTLIN, encoding="utf-8") as f:
        arm = parse_arm(f.read())
    generated = generator().kotlin(arm, x86)

    if args.check:
        stale = []
        if not os.path.isfile(ASSET) or sha256(ASSET) != info["sha256"]:
            stale.append(os.path.relpath(ASSET, ROOT))
        for name in LIBS:
            target = os.path.join(JNI, name)
            if not os.path.isfile(target) or sha256(target) != sha256(os.path.join(source, "lib", name)):
                stale.append(os.path.relpath(target, ROOT))
        if not os.path.isfile(META) or json.load(open(META, encoding="utf-8")) != info:
            stale.append(os.path.relpath(META, ROOT))
        if open(KOTLIN, encoding="utf-8").read() != generated:
            stale.append(os.path.relpath(KOTLIN, ROOT))
        if stale:
            die("stale app copies: " + ", ".join(stale) + "; rerun tools/sandbox/install-x86-runtime.py")
        print(f"ok {info['version']} ({info['bytes']} bytes)")
        return

    os.makedirs(os.path.dirname(IGNORE), exist_ok=True)
    with open(IGNORE, "w", encoding="utf-8") as f:
        f.write("# Generated by tools/sandbox/install-x86-runtime.py; local emulator runtime, never committed.\n*\n!.gitignore\n")
    copy_atomic(source_asset, ASSET, 0o644)
    for name in LIBS:
        copy_atomic(os.path.join(source, "lib", name), os.path.join(JNI, name), 0o755)
    os.makedirs(os.path.dirname(META), exist_ok=True)
    with open(META + ".tmp", "w", encoding="utf-8") as f:
        f.write(json.dumps(info, indent=2, ensure_ascii=False) + "\n")
    os.replace(META + ".tmp", META)
    with open(KOTLIN + ".tmp", "w", encoding="utf-8") as f:
        f.write(generated)
    os.replace(KOTLIN + ".tmp", KOTLIN)
    print(f"installed x86_64 runtime {info['version']}: rootfs {info['bytes']} bytes, libs {len(LIBS)}")


if __name__ == "__main__":
    main()
