"""Check the runtime bytes of the actual APK before distribution."""
import hashlib
import json
import sys
import zipfile
from pathlib import Path


def verify(path):
    recipe = Path(__file__).resolve().parents[2] / "app/src/main/assets/appine"
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        if len(set(names)) != len(names):
            raise ValueError("Duplicate entries in APK")
        expected = {"assets/appine/MANIFEST.json", "assets/appine/init.sh"}
        if {name for name in names if name.startswith("assets/appine/")} != expected:
            raise ValueError("Unexpected Appine assets")
        for name in names:
            parts = name.lower().split("/")
            if ("node_modules" in parts or parts[-1] in {"npm", "pnpm", "node", "koffi.node",
                    "package-lock.json", "pnpm.zip", "npm.zip", "npm-cli.js"} or
                    parts[-1].startswith("rootfs.") or name.endswith((".tgz", ".tar.gz", ".tar.xz", ".apk"))):
                raise ValueError(f"Unexpected package or runtime payload: {name}")
        for name in expected:
            if apk.read(name) != (recipe / Path(name).name).read_bytes():
                raise ValueError(f"Recipe mismatch: {name}")
        manifest = json.loads(apk.read("assets/appine/MANIFEST.json"))
        if manifest["schema"] != 2 or {"dsh", "pnpm", "npm"} & manifest.keys():
            raise ValueError("Unexpected runtime manifest")
        lib = manifest["libappine"]
        name = "lib/arm64-v8a/libappine.so"
        if apk.getinfo(name).file_size != lib["bytes"] or hashlib.sha256(apk.read(name)).hexdigest() != lib["sha256"]:
            raise ValueError("Wrong libappine.so")
        print("NO_NPM_PAYLOADS NO_ROOTFS", name, lib["sha256"])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: verify-apk.py path/to/app.apk")
    verify(sys.argv[1])
