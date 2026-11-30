#!/usr/bin/env python3
"""Build Deck's signed Android ARM64 Harness runtime from published artifacts."""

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
# 每个架构的 Node 发行包(unofficial-builds 的 musl 版,在 Alpine 根文件系统里直接跑)。
NODES = {
    "arm64": ("node-v24.22.3-linux-arm64-musl",
              "8f4a3003252ea38c48465ebffd61432f7e4f34e4574c4edd6d07fe4293ae00b0"),
    "x86_64": ("node-v24.22.3-linux-x64-musl",
               "f44568163cd3671fe8273f47f10a9e8b3117c5a2c7add40d53d01a89c13e6095"),
}
# Native packages used by the ACP profile on Alpine. Their tarballs come from the npm lockfile.
NATIVES = {
    "arm64": (
        "node-addon-require-builtin-linux-arm64-musl",
        "@deepseek-ai/node-addon-system-linux-arm64",
        "@koromix/koffi-linux-arm64",
        "@vscode/ripgrep-linux-arm64",
        "@img/sharp-linuxmusl-arm64",
        "@img/sharp-libvips-linuxmusl-arm64",
    ),
    "x86_64": (
        "node-addon-require-builtin-linux-x64-musl",
        "@deepseek-ai/node-addon-system-linux-x64",
        "@koromix/koffi-linux-x64",
        "@vscode/ripgrep-linux-x64",
        "@img/sharp-linuxmusl-x64",
        "@img/sharp-libvips-linuxmusl-x64",
    ),
}
NODE_ARCHIVE, NODE_HASH = NODES["arm64"]
NATIVE = NATIVES["arm64"]
REGISTRY = "https://registry.npmjs.org"
# Pinned from https://registry.npmjs.org/pnpm/10.18.3.
PNPM_VERSION = "10.18.3"
PNPM_INTEGRITY = "sha512-u9FubXKG/X4B9rPAs8kyzaKWXAapCDKPdGY/EKmupR8RKe6mFRNL+ZKDGwCeq+Fn7LcAi1l/QP+bx1lGqt+wjQ=="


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


def pnpm_shim():
    return (
        "#!/system/bin/sh\n"
        'exec /opt/deck-harness/bin/node /opt/deck-harness/node_modules/pnpm/bin/pnpm.cjs "$@"\n'
    )


def install_pnpm(root):
    algorithm, b64 = PNPM_INTEGRITY.split("-", 1)
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / "pnpm.tgz"
        download(f"{REGISTRY}/pnpm/-/pnpm-{PNPM_VERSION}.tgz", archive, algorithm, base64.b64decode(b64))
        target = root / "node_modules" / "pnpm"
        target.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive) as tar:
            for member in tar:
                parts = Path(member.name).parts
                if not parts or parts[0] != "package" or len(parts) < 2 or ".." in parts:
                    raise ValueError("Unexpected pnpm archive path")
                if member.isdir():
                    target.joinpath(*parts[1:]).mkdir(parents=True, exist_ok=True)
                elif member.isfile():
                    output = target.joinpath(*parts[1:])
                    output.parent.mkdir(parents=True, exist_ok=True)
                    with tar.extractfile(member) as source, output.open("wb") as destination:
                        shutil.copyfileobj(source, destination)
                else:
                    raise ValueError("Unexpected pnpm archive entry")
    (root / "bin").mkdir(exist_ok=True)
    shim = root / "bin" / "pnpm"
    shim.write_text(pnpm_shim())
    shim.chmod(0o755)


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
    install_pnpm(root)

    if node_distribution is None:
        archive = root.parent / "node.tar.xz"
        local = os.environ.get("DECK_NODE_ARCHIVE")
        if local:
            # 复用已下好的官方包(慢源或离线构建):先按同一个 SHA-256 校验,不通过就失败。
            source = Path(local)
            with source.open("rb") as handle:
                actual = hashlib.file_digest(handle, "sha256").hexdigest()
            if actual != NODE_HASH:
                raise ValueError(f"DECK_NODE_ARCHIVE digest mismatch: {source} is {actual}, want {NODE_HASH}")
            shutil.copyfile(source, archive)
        else:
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
    shutil.copy2(HERE.parent.parent / "app/src/main/assets/harness/deck-acp.yml", root)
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
    parser.add_argument("--arch", choices=("arm64", "x86_64"), default="arm64",
                        help="Runtime architecture: arm64 (phone, default) or x86_64 (emulator)")
    parser.add_argument("--channel", choices=("latest", "alpha"))
    parser.add_argument("--build-info", type=Path, help="Record the bundle and lock digests for compatibility verification")
    args = parser.parse_args()
    if args.build_info and args.build_info.resolve() == args.out.resolve():
        parser.error("--build-info must use a different path from --out")
    global NODE_ARCHIVE, NODE_HASH, NATIVE
    NODE_ARCHIVE, NODE_HASH = NODES[args.arch]
    NATIVE = NATIVES[args.arch]
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp) / "runtime"
        root.mkdir()
        modules = Path(os.environ["DECK_NODE_MODULES"]) if os.environ.get("DECK_NODE_MODULES") else None
        version = stage(root, modules, None, lock_dir=args.lock_dir)
        pack(root, args.key, args.out)
        if args.build_info:
            with zipfile.ZipFile(args.out) as bundle, bundle.open("runtime.zip") as payload:
                payload_digest = hashlib.file_digest(payload, "sha256").hexdigest()
            with args.out.open("rb") as artifact, (root / "package-lock.json").open("rb") as lock:
                data = {
                    "runtimeVersion": version,
                    "channel": args.channel,
                    "nodeVersion": NODE_VERSION,
                    "pnpmVersion": PNPM_VERSION,
                    "bundleSha256": hashlib.file_digest(artifact, "sha256").hexdigest(),
                    "payloadSha256": payload_digest,
                    "bundleBytes": args.out.stat().st_size,
                    "lockSha256": hashlib.file_digest(lock, "sha256").hexdigest(),
                }
            args.build_info.write_text(json.dumps(data, indent=2) + "\n")


if __name__ == "__main__":
    main()
