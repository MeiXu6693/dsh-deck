#!/usr/bin/env python3
"""Build Mika's signed Android ARM64 Harness runtime from published artifacts."""

import argparse
import base64
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
import zipfile

HERE = Path(__file__).resolve().parent
NODE_VERSION = "24.22.3"
NODE_HASH = "8f4a3003252ea38c48465ebffd61432f7e4f34e4574c4edd6d07fe4293ae00b0"
NODE_ARCHIVE = f"node-v{NODE_VERSION}-linux-arm64-musl"
# Native packages used by the ACP profile on Alpine. Their tarballs come from the npm lockfile.
NATIVE = (
    "node-addon-require-builtin-linux-arm64-musl",
    "@deepseek-ai/node-addon-system-linux-arm64",
    "@koromix/koffi-linux-arm64",
    "@vscode/ripgrep-linux-arm64",
    "@img/sharp-linuxmusl-arm64",
    "@img/sharp-libvips-linuxmusl-arm64",
)
REGISTRY = "https://registry.npmjs.org"


def download(url, target, algorithm, expected):
    with urllib.request.urlopen(url, timeout=90) as response, target.open("wb") as out:
        shutil.copyfileobj(response, out)
    with target.open("rb") as source:
        digest = hashlib.file_digest(source, algorithm).digest()
    if digest != expected:
        raise ValueError(f"Digest mismatch for {url}")


def install_native(root, lock, package):
    entry = lock["packages"][f"node_modules/{package}"]
    url = entry["resolved"]
    if not url.startswith(REGISTRY + "/"):
        raise ValueError(f"Unexpected registry for {package}")
    algorithm, b64 = entry["integrity"].split("-", 1)
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / "npm.tgz"
        download(url, archive, algorithm, base64.b64decode(b64))
        target = root / "node_modules" / package
        target.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive) as tar:
            for member in tar:
                parts = Path(member.name).parts
                if not parts or parts[0] != "package" or len(parts) < 2 or ".." in parts:
                    raise ValueError("Unexpected npm archive path")
                if member.isdir():
                    (target.joinpath(*parts[1:])).mkdir(parents=True, exist_ok=True)
                elif member.isfile():
                    output = target.joinpath(*parts[1:])
                    output.parent.mkdir(parents=True, exist_ok=True)
                    with tar.extractfile(member) as source, output.open("wb") as destination:
                        shutil.copyfileobj(source, destination)
                else:
                    raise ValueError("Unexpected npm archive entry")


def stage(root, modules, node_distribution, lock_dir=HERE):
    lock_path = lock_dir / "package-lock.json"
    lock_data = lock_path.read_bytes()
    manifest_data = (lock_dir / "package.json").read_bytes()
    lock = json.loads(lock_data)
    version = lock["packages"]["node_modules/@deepseek-ai/dsh"]["version"]
    declared = json.loads(manifest_data)["dependencies"]["@deepseek-ai/dsh"]
    if declared != version:
        raise ValueError("The dependency manifest must pin the exact locked Harness version")
    (root / "package-lock.json").write_bytes(lock_data)
    if modules is None:
        (root / "package.json").write_bytes(manifest_data)
        subprocess.run(["npm", "ci", "--ignore-scripts", "--omit=optional", "--no-audit", "--no-fund",
                        "--registry", REGISTRY], cwd=root, check=True)
    elif modules != root / "node_modules":
        shutil.copytree(modules, root / "node_modules", symlinks=True)
    with concurrent.futures.ThreadPoolExecutor() as executor:
        list(executor.map(lambda name: install_native(root, lock, name), NATIVE))

    if node_distribution is None:
        archive = root.parent / "node.tar.xz"
        download(f"https://unofficial-builds.nodejs.org/download/release/v{NODE_VERSION}/{NODE_ARCHIVE}.tar.xz",
                 archive, "sha256", bytes.fromhex(NODE_HASH))
        with tarfile.open(archive) as tar:
            for name in ("bin/node", "LICENSE"):
                member = tar.getmember(f"{NODE_ARCHIVE}/{name}")
                target = root / ("NODE-LICENSE" if name == "LICENSE" else name)
                target.parent.mkdir(exist_ok=True)
                with tar.extractfile(member) as source, target.open("wb") as output:
                    shutil.copyfileobj(source, output)
    else:
        (root / "bin").mkdir(exist_ok=True)
        shutil.copy2(node_distribution / "bin" / "node", root / "bin" / "node")
        shutil.copy2(node_distribution / "LICENSE", root / "NODE-LICENSE")
    (root / "version").write_text(version + "\n")
    shutil.copy2(HERE.parent.parent / "app/src/main/assets/harness/mika-acp.yml", root)
    return version


def pack(root, key, output):
    with tempfile.TemporaryDirectory() as temp:
        directory = Path(temp)
        payload = directory / "runtime.zip"
        signature = directory / "runtime.sig"
        with zipfile.ZipFile(payload, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=4) as archive:
            for path in sorted(root.rglob("*")):
                # Debug maps, type declarations and Windows native symbols are not used by ACP.
                if path.is_file() and not path.is_symlink() and not path.name.endswith(
                    (".map", ".d.ts", ".d.cts", ".d.mts", ".pdb", ".exe", ".lib")
                ):
                    archive.write(path, path.relative_to(root))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(signature), str(payload)], check=True)
        if signature.stat().st_size != 384:
            raise ValueError("The signing key must be RSA-3072")
        with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_STORED) as bundle:
            bundle.write(payload, payload.name)
            bundle.write(signature, signature.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--key", type=Path, required=True, help="RSA-3072 signing key kept outside the source tree")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--lock-dir", type=Path, default=HERE, help="Directory containing the exact candidate package.json and npm lock")
    parser.add_argument("--channel", choices=("latest", "alpha"))
    parser.add_argument("--build-info", type=Path, help="Record the bundle and lock digests for compatibility verification")
    args = parser.parse_args()
    if args.build_info and args.build_info.resolve() == args.out.resolve():
        parser.error("--build-info must use a different path from --out")
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp) / "runtime"
        root.mkdir()
        version = stage(root, None, None, lock_dir=args.lock_dir)
        pack(root, args.key, args.out)
        if args.build_info:
            with zipfile.ZipFile(args.out) as bundle, bundle.open("runtime.zip") as payload:
                payload_digest = hashlib.file_digest(payload, "sha256").hexdigest()
            with args.out.open("rb") as artifact, (root / "package-lock.json").open("rb") as lock:
                data = {
                    "runtimeVersion": version,
                    "channel": args.channel,
                    "nodeVersion": NODE_VERSION,
                    "bundleSha256": hashlib.file_digest(artifact, "sha256").hexdigest(),
                    "payloadSha256": payload_digest,
                    "bundleBytes": args.out.stat().st_size,
                    "lockSha256": hashlib.file_digest(lock, "sha256").hexdigest(),
                }
            args.build_info.write_text(json.dumps(data, indent=2) + "\n")


if __name__ == "__main__":
    main()
