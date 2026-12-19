"""Verify runtime packaging. Release identity and signature are checked separately by CI."""
import argparse
import hashlib
import zipfile

from runtime_contract import ABI, LOCK, RUNTIME_ASSETS, inputs, require

RUNTIME_PREFIXES = tuple(f"assets/{directory}/" for directory in RUNTIME_ASSETS)
NATIVE = f"lib/{ABI}/libappine.so"
BLOCKED = {"node", "npm", "pnpm", "npx", "npm-cli.js", "package.json", "package-lock.json", "npm-shrinkwrap.json",
           "libproot.so", "libproot_loader.so", "libnode.so", "libnodebionic.so"}
CACHES = {"node_modules", ".npm", ".npm-cli", "_cacache", ".pnpm-store", "deck-npm"}
MAGIC = (b"\x1f\x8b\x08", b"\xfd7zXZ\x00", b"PK\x03\x04", b"\x7fELF")


def verify_contents(apk, recipe, expected, release):
    names = set(apk.namelist())
    require(len(names) == len(apk.infolist()), "Duplicate APK entries")
    managed = {n for n in names if n.lower().startswith(RUNTIME_PREFIXES)}
    require(managed == expected.keys(),
            f"Runtime assets differ from reviewed inputs: missing={sorted(expected.keys() - managed)}, "
            f"unexpected={sorted(managed - expected.keys())}")
    for name, data in expected.items():
        require(apk.getinfo(name).file_size == len(data) and apk.read(name) == data, f"Mismatch: {name}")
    for name in names:
        parts = name.lower().split("/")
        require(not {"", ".", ".."}.intersection(parts) and "\\" not in name, "Ambiguous APK path")
        leaf = parts[-1]
        if name == LOCK:
            continue  # Only the byte-verified metadata file above.
        require(not CACHES.intersection(parts) and leaf not in BLOCKED and not leaf.startswith("rootfs.")
                and not leaf.endswith((".node", ".tgz", ".tar", ".tar.gz", ".tar.xz", ".apk", ".deb"))
                and leaf not in {"npm.zip", "pnpm.zip"}, f"Unexpected runtime payload: {name}")
        if parts[0] == "lib" and release:
            require(len(parts) == 3 and parts[1] == ABI, f"Unexpected release ABI: {name}")
        if leaf == "libappine.so":
            require(name == NATIVE, "Unexpected Appine binary")
        if parts[0] == "assets":
            require(not leaf.endswith((".so", ".mjs", ".cjs", ".sh")) or name in expected,
                    f"Unexpected executable asset: {name}")
            with apk.open(name) as stream:
                require(not stream.read(6).startswith(MAGIC), f"Binary payload in assets: {name}")
    lib = recipe["libappine"]
    require(NATIVE in names and apk.getinfo(NATIVE).file_size == lib["bytes"] and
            hashlib.sha256(apk.read(NATIVE)).hexdigest() == lib["sha256"], "Wrong libappine.so")


def verify(path, release=False):
    recipe, expected = inputs()
    with zipfile.ZipFile(path) as apk:
        verify_contents(apk, recipe, expected, release)
    print("NO_NPM_PAYLOADS NO_ROOTFS VERIFIED_LOCK", recipe["installLock"]["sha256"], NATIVE)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--release", action="store_true", help="require arm64-only native libraries")
    args = parser.parse_args()
    verify(args.apk, args.release)
