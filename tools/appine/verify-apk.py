"""Verify runtime packaging. Release identity and signature are checked separately by CI."""
import argparse
import hashlib
import json
import zipfile

from runtime_contract import ABI, ROOT, LOCK, RUNTIME_ASSETS, inputs, require

RUNTIME_PREFIXES = tuple(f"assets/{directory}/" for directory in RUNTIME_ASSETS) + ("assets/janux/",)
NATIVE = f"lib/{ABI}/libappine.so"
JANUX_NATIVE = f"lib/{ABI}/libjanux.so"
JANUX_ASSETS = {"assets/janux/bwrap": "bwrap", "assets/janux/closure.json": "closure"}
BLOCKED = {"node", "npm", "pnpm", "npx", "npm-cli.js", "package.json", "package-lock.json", "npm-shrinkwrap.json",
           "libproot.so", "libproot_loader.so", "libnode.so", "libnodebionic.so"}
CACHES = {"node_modules", ".npm", ".npm-cli", "_cacache", ".pnpm-store", "deck-npm"}
MAGIC = (b"\x1f\x8b\x08", b"\xfd7zXZ\x00", b"PK\x03\x04", b"\x7fELF")


def verify_pin(apk, path, pin):
    require(path in apk.namelist() and apk.getinfo(path).file_size == pin["bytes"] and
            hashlib.sha256(apk.read(path)).hexdigest() == pin["sha256"], f"Wrong runtime input: {path}")


def verify_contents(apk, recipe, expected, janux=None):
    names = set(apk.namelist())
    require(len(names) == len(apk.infolist()), "Duplicate APK entries")
    if janux is not None:
        verify_pin(apk, JANUX_NATIVE, janux["libjanux"])
        for path, key in JANUX_ASSETS.items():
            verify_pin(apk, path, janux[key])
    else:
        verify_pin(apk, NATIVE, recipe["libappine"])
    allowed = set(expected)
    if janux is not None:
        allowed.update(JANUX_ASSETS)
    managed = {n for n in names if n.lower().startswith(RUNTIME_PREFIXES)}
    require(managed == allowed,
            f"Runtime assets differ from reviewed inputs: missing={sorted(allowed - managed)}, "
            f"unexpected={sorted(managed - allowed)}")
    for name, data in expected.items():
        require(apk.getinfo(name).file_size == len(data) and apk.read(name) == data, f"Mismatch: {name}")
    for name in names:
        parts = name.lower().split("/")
        require(not {"", ".", ".."}.intersection(parts) and "\\" not in name, "Ambiguous APK path")
        leaf = parts[-1]
        if name == LOCK or (janux is not None and name in JANUX_ASSETS):
            continue  # Only the byte-verified metadata file above.
        require(not CACHES.intersection(parts) and leaf not in BLOCKED and not leaf.startswith("rootfs.")
                and not leaf.endswith((".node", ".tgz", ".tar", ".tar.gz", ".tar.xz", ".apk", ".deb"))
                and leaf not in {"npm.zip", "pnpm.zip"}, f"Unexpected runtime payload: {name}")
        if parts[0] == "lib":
            require(len(parts) == 3 and name.startswith(f"lib/{ABI}/"), f"Unexpected native library path: {name}")
        if leaf in {"libappine.so", "libjanux.so"}:
            require(name == (JANUX_NATIVE if janux is not None else NATIVE), "Unexpected guest binary")
        if parts[0] == "assets":
            require(not leaf.endswith((".so", ".mjs", ".cjs", ".sh")) or name in expected,
                    f"Unexpected executable asset: {name}")
            with apk.open(name) as stream:
                require(not stream.read(6).startswith(MAGIC), f"Binary payload in assets: {name}")


def verify(path, backend):
    recipe, expected = inputs()
    pins = json.loads((ROOT / "tools/janux/runtime.json").read_text()) if backend == "janux" else None
    with zipfile.ZipFile(path) as apk:
        verify_contents(apk, recipe, expected, pins)
    print("NO_NPM_PAYLOADS NO_ROOTFS VERIFIED_LOCK", recipe["installLock"]["sha256"], backend)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--backend", choices=("janux", "appine"), default="janux")
    parser.add_argument("apk")
    args = parser.parse_args()
    verify(args.apk, args.backend)
