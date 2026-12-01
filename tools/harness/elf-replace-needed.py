#!/usr/bin/env python3
"""Rewrite DT_NEEDED/DT_SONAME strings in place (ELF64 LE) without moving anything.

Deck ships Termux libraries under lib*.so names because Android's APK build only
merges jniLibs files whose name ends in ".so". The linker still looks up the names
recorded in DT_NEEDED, so each consumer's dynamic string table is edited in place.
Every replacement is strictly shorter than the original, so the layout, segment
offsets and file size stay identical (no patchelf relocation/bloat).

Usage: elf-replace-needed.py <elf> <old>=<new> [<old>=<new> ...]
Exit 1 on an unknown/missing NEEDED or a replacement that does not fit.
"""
import struct
import sys


def u64(b, o):
    return struct.unpack_from("<Q", b, o)[0]


def u32(b, o):
    return struct.unpack_from("<I", b, o)[0]


def u16(b, o):
    return struct.unpack_from("<H", b, o)[0]


def main():
    if len(sys.argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    path = sys.argv[1]
    renames = {}
    for spec in sys.argv[2:]:
        old, _, new = spec.partition("=")
        if not old or not new:
            print("bad rename: " + spec, file=sys.stderr)
            return 2
        renames[old] = new

    with open(path, "r+b") as f:
        data = bytearray(f.read())
        if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
            print(path + ": not ELF64 little-endian", file=sys.stderr)
            return 1
        phoff, phentsize, phnum = u64(data, 0x20), u16(data, 0x36), u16(data, 0x38)
        loads, dynamic = [], None
        for i in range(phnum):
            base = phoff + i * phentsize
            p_type, p_offset, p_vaddr = u32(data, base), u64(data, base + 0x08), u64(data, base + 0x10)
            p_filesz = u64(data, base + 0x20)
            if p_type == 1:
                loads.append((p_vaddr, p_offset, p_filesz))
            elif p_type == 2:
                dynamic = (p_offset, p_filesz)
        if dynamic is None:
            print(path + ": no PT_DYNAMIC", file=sys.stderr)
            return 1

        def to_offset(vaddr):
            for v, off, size in loads:
                if v <= vaddr < v + size:
                    return off + (vaddr - v)
            return None

        strtab = strsz = None
        needed = []
        off, size = dynamic
        for i in range(size // 16):
            tag, val = u64(data, off + i * 16), u64(data, off + i * 16 + 8)
            if tag == 0:
                break
            if tag == 5:
                strtab = val
            elif tag == 10:
                strsz = val
            elif tag in (1, 14):  # DT_NEEDED, DT_SONAME
                needed.append(val)
        if strtab is None or strsz is None:
            print(path + ": no DT_STRTAB/DT_STRSZ", file=sys.stderr)
            return 1
        strtab_off = to_offset(strtab)
        if strtab_off is None:
            print(path + ": DT_STRTAB is not file-backed", file=sys.stderr)
            return 1

        changed = 0
        for value in needed:
            start = strtab_off + value
            end = data.index(b"\x00", start)
            old = bytes(data[start:end]).decode("utf-8", "replace")
            new = renames.get(old)
            if new is None:
                continue
            if len(new) >= len(old):
                print(path + ": replacement does not fit: " + old + " -> " + new, file=sys.stderr)
                return 1
            data[start:end] = new.encode() + b"\x00" * (end - start - len(new))
            changed += 1
            print("  " + path.split("/")[-1] + ": " + old + " -> " + new)
        if changed == 0:
            print(path + ": no matching DT_NEEDED", file=sys.stderr)
        f.seek(0)
        f.write(data)
    return 0


if __name__ == "__main__":
    sys.exit(main())
