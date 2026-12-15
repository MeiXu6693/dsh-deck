"""Check the runtime bytes of the actual APK before distribution."""
import hashlib
import json
import sys
import tarfile
import zipfile
from pathlib import Path


def verify(path):
    assets = json.loads(Path(__file__).with_name("manifest.json").read_text())["assets"]
    with zipfile.ZipFile(path) as apk:
        if len(set(apk.namelist())) != len(apk.namelist()):
            raise ValueError("Duplicate entries in APK")
        for name in apk.namelist():
            if name.startswith("assets/") and ("node_modules" in name.split("/") or
                    name.endswith(("/pnpm.zip", "/package-lock.json", "/npm.tgz", "/pnpm.tgz"))):
                raise ValueError(f"Unexpected npm asset: {name}")
        bundled = json.loads(apk.read("assets/appine/MANIFEST.json"))
        if "pnpm" in assets or "pnpm" in bundled or "dsh" in bundled:
            raise ValueError("An installed package was declared as a base asset")
        with apk.open("assets/appine/rootfs.tgz") as source, tarfile.open(fileobj=source, mode="r|gz") as image:
            for entry in image:
                name = entry.name.removeprefix("./").rstrip("/")
                if ("node_modules" in name.split("/") or name in {"usr/bin/npm", "usr/bin/npx", "usr/bin/pnpm"} or
                        name.startswith(("opt/npm", "opt/dsh", "opt/deck-pnpm", "opt/deck-bridge")) or
                        name.endswith("/koffi.node")):
                    raise ValueError(f"Unexpected npm entry: {name}")
        print("NO_NPM_PAYLOADS")
        for key, expected in assets.items():
            name = expected["path"].removeprefix("app/src/main/").replace("jniLibs/", "lib/")
            info = apk.getinfo(name)
            if key == "rootfs" and info.compress_type != zipfile.ZIP_STORED:
                raise ValueError("rootfs must be stored uncompressed")
            with apk.open(info) as source:
                digest = hashlib.sha256()
                for chunk in iter(lambda: source.read(1024 * 1024), b""):
                    digest.update(chunk)
            if (info.file_size != expected["bytes"] or digest.hexdigest() != expected["sha256"]
                    or bundled[key]["sha256"] != expected["sha256"]):
                raise ValueError(f"Wrong runtime asset: {name}")
            print(name, digest.hexdigest())


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: verify-apk.py path/to/app.apk")
    verify(sys.argv[1])
