"""Verify runtime packaging. Release identity and signature are checked separately by CI."""
import argparse
import hashlib
import zipfile
from pathlib import Path

from runtime_contract import ABI, LOCK, RUNTIME_ASSETS, inputs, require

RUNTIME_PREFIXES = tuple(f"assets/{directory}/" for directory in RUNTIME_ASSETS) + ("assets/janux/", "assets/appine/")
NATIVE = f"lib/{ABI}/libjanux.so"
JANUX_ASSETS = {"assets/janux/bwrap": "bwrap", "assets/janux/closure.json": "closure"}
# The public suffix database is a compressed resource in okhttp-4.12.0.jar.
PUBLIC_SUFFIX = "okhttp3/internal/publicsuffix/publicsuffixes.gz"
PUBLIC_SUFFIX_PIN = {
    "bytes": 41394,
    "sha256": "9af43e9995ec749e7a30eec4e5a87770d7e2027847084a07cca82060eff0c791",
}
BLOCKED = {"node", "npm", "pnpm", "npx", "npm-cli.js", "package.json", "package-lock.json", "npm-shrinkwrap.json",
           "libappine.so", "libproot.so", "libproot_loader.so", "libnode.so", "libnodebionic.so"}
CACHES = {"node_modules", ".npm", ".npm-cli", "_cacache", ".pnpm-store", "deck-npm"}
MAGIC = (b"\x1f\x8b\x08", b"\xfd7zXZ\x00", b"PK\x03\x04", b"\x7fELF")


def verify_engine(apk, engine):
    # Built from the pinned geckoview-arm64-v8a AAR. No downloaded engine or nested APK.
    pins = {name: digest for digest, name in
            (line.split() for line in Path(__file__).with_name("gecko-arm64.sha256").read_text().splitlines())}
    names = set(apk.namelist())
    engine = engine or ("gecko" if "assets/omni.ja" in names else "standard")
    scripts = {"assets/manifest.json", "assets/deck/content.js", "assets/deck/controller.html",
               "assets/deck/controller.js", "assets/deck/background.js"}
    expected = set(pins) | scripts
    require(names & expected == (expected if engine == "gecko" else set()), "Unexpected or incomplete engine")
    if engine == "gecko":
        for name, digest in pins.items():
            with apk.open(name) as stream:
                sha = hashlib.sha256()
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    sha.update(chunk)
            require(sha.hexdigest() == digest, f"GeckoView input changed: {name}")
    print("VERIFIED_ENGINE", engine)


def verify_pin(apk, path, pin):
    require(path in apk.namelist() and apk.getinfo(path).file_size == pin["bytes"] and
            hashlib.sha256(apk.read(path)).hexdigest() == pin["sha256"], f"Wrong runtime input: {path}")


def verify_contents(apk, recipe, expected):
    names = set(apk.namelist())
    require(len(names) == len(apk.infolist()), "Duplicate APK entries")
    verify_pin(apk, NATIVE, recipe["libjanux"])
    for path, key in JANUX_ASSETS.items():
        verify_pin(apk, path, recipe[key])
    allowed = set(expected) | JANUX_ASSETS.keys()
    managed = {n for n in names if n.lower().startswith(RUNTIME_PREFIXES)}
    require(managed == allowed,
            f"Runtime assets differ from reviewed inputs: missing={sorted(allowed - managed)}, "
            f"unexpected={sorted(managed - allowed)}")
    for name, data in expected.items():
        require(apk.getinfo(name).file_size == len(data) and apk.read(name) == data, f"Mismatch: {name}")
    for name in names:
        require((apk.getinfo(name).external_attr >> 16) & 0o170000 != 0o120000, "Symlink in APK")
        parts = name.lower().split("/")
        require(not {"", ".", ".."}.intersection(parts) and "\\" not in name, "Ambiguous APK path")
        leaf = parts[-1]
        if name == PUBLIC_SUFFIX:
            verify_pin(apk, name, PUBLIC_SUFFIX_PIN)
            continue
        if name == LOCK or name in JANUX_ASSETS:
            continue  # Already verified byte for byte.
        require(not CACHES.intersection(parts) and leaf not in BLOCKED and not leaf.startswith("rootfs.")
                and not leaf.endswith((".node", ".tgz", ".tar", ".tar.gz", ".tar.xz", ".apk", ".deb", ".gz", ".xz"))
                and leaf not in {"npm.zip", "pnpm.zip"}, f"Unexpected runtime payload: {name}")
        if parts[0] == "lib":
            require(len(parts) == 3 and name.startswith(f"lib/{ABI}/"), f"Unexpected native library path: {name}")
        if leaf == "libjanux.so":
            require(name == NATIVE, "Unexpected guest binary")
        if parts[0] == "assets":
            require(not leaf.endswith((".so", ".mjs", ".cjs", ".sh")) or name in expected,
                    f"Unexpected executable asset: {name}")
            with apk.open(name) as stream:
                require(not stream.read(6).startswith(MAGIC), f"Binary payload in assets: {name}")


def verify(path, engine=None):
    recipe, expected = inputs()
    with zipfile.ZipFile(path) as apk:
        verify_contents(apk, recipe, expected)
        verify_engine(apk, engine)
    print("NO_NPM_PAYLOADS NO_ROOTFS VERIFIED_LOCK", recipe["installLock"]["sha256"], "janux")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--engine", choices=("standard", "gecko"))
    args = parser.parse_args()
    verify(args.apk, args.engine)
