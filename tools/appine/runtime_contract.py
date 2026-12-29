"""Shared source-of-truth checks for build inputs and the assembled APK."""
import base64
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOCK = "assets/harness/package-lock.json"
TOOLS = ROOT / "tools/harness"
ABI = "arm64-v8a"
# Add new execution entry points here only after reviewing the source.
RUNTIME_ASSETS = {
    "appine": {"MANIFEST.json", "init.sh"},
    "sandbox": {"deck"},
    "harness": set("""android-session-publish.cjs ca-certificates.pem deck-acp.yml
        deck-host-control.mjs deck-cua-compat.cjs deck-rescue.yml
        deck-android-terminal.mjs deck-phone-channel.cjs deck-register-bundle.cjs deck-runtime.mjs deck-sandbox-context.mjs
        deck-sdk.yml deck-settings-sessions.mjs deck-storage.py deck-store-fs.cjs deck-web.yml""".split()),
    "harness/rescue": {"client.js", "host.mjs", "manifest.json"},
}
BUNDLE = "dsh-deck-bridge"
CHILDREN = {"dsh-cua-android", "dsh-deck-touch"}
PACKAGE = r"(?:@[\w.-]+/)?[\w.-]+"
LOCK_FIELDS = set("""name version license resolved integrity dependencies peerDependencies engines
    funding optional os cpu peerDependenciesMeta libc peer optionalDependencies bin hasInstallScript
    inBundle deprecated workspaces bundleDependencies""".split())


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "Duplicate JSON key")
    return obj


def shared_dsh_graph(packages, version):
    # Boot registers profile state in a module-local WeakMap used by settings writes.
    cli = "@deepseek-ai/dsh"
    names = [path.rsplit("node_modules/", 1)[-1] for path in packages]
    return packages.get("node_modules/" + cli, {}).get("version") == version and all(
        names.count(cli + "-" + service) == 1 for service in ("app-boot", "typert-registry")
    )


def validate_lock(data):
    require(0 < len(data) <= 2 << 20, "Unexpected lock size")
    lock = json.loads(data, object_pairs_hook=unique)
    manifest = json.loads((TOOLS / "package.json").read_bytes(), object_pairs_hook=unique)
    require(set(manifest) == {"name", "private", "dependencies", "overrides"}
            and manifest["name"] == "deck-runtime" and manifest["private"] is True, "Unexpected install manifest")
    deps = manifest["dependencies"]
    require(set(deps) == {"@deepseek-ai/dsh", BUNDLE, "koffi", "pnpm"}, "Unexpected direct package")
    require(manifest["overrides"] == {"koffi": deps["koffi"]}, "Unexpected dependency overrides")
    require(set(lock) == {"name", "lockfileVersion", "requires", "packages"} and
            lock["name"] == "deck-runtime" and lock["lockfileVersion"] == 3 and lock["requires"] is True,
            "Require a v3 npm lock")
    packages = lock["packages"]
    require(packages[""] == {"name": "deck-runtime", "dependencies": deps}, "Lock input mismatch")
    for name, version in deps.items():
        require(packages["node_modules/" + name]["version"] == version, "Locked version mismatch")
    require(shared_dsh_graph(packages, deps["@deepseek-ai/dsh"]), "CLI mismatch or missing/duplicate shared DSH service")
    parent = "node_modules/" + BUNDLE
    children = packages[parent]["bundleDependencies"]
    dependencies = packages[parent].get("dependencies")
    require(isinstance(children, list) and len(children) == len(CHILDREN) and set(children) == CHILDREN
            and isinstance(dependencies, dict) and dependencies.keys() == CHILDREN, "Unexpected plugins")
    bundled = {parent + "/node_modules/" + child for child in children}
    require(bundled <= packages.keys(), "Incomplete plugin group")
    for child in children:
        require(packages[parent + "/node_modules/" + child]["version"] == dependencies[child],
                "Bundled plugin version mismatch")
    for path, entry in packages.items():
        if not path:
            continue
        require(re.fullmatch(rf"node_modules/{PACKAGE}(?:/node_modules/{PACKAGE})*", path, re.ASCII)
                and not {".", ".."}.intersection(path.split("/")), "Invalid package path")
        require(not (entry.keys() - LOCK_FIELDS) and re.fullmatch(r"[0-9][a-zA-Z0-9.+~-]*", entry["version"]),
                "Invalid package metadata")
        if path in bundled:
            require(entry.get("inBundle") is True and "resolved" not in entry and "integrity" not in entry,
                    "Bundled plugin must be covered by the bridge tarball")
            continue
        name = path.rsplit("node_modules/", 1)[1]
        url = "https://registry.npmjs.org/" + name + "/-/"
        require("inBundle" not in entry and entry.get("resolved") ==
                url + name.split("/")[-1] + "-" + entry["version"] + ".tgz", "Unexpected package URL")
        sri = entry.get("integrity", "")
        require(sri.startswith("sha512-") and len(base64.b64decode(sri[7:], validate=True)) == 64,
                "Missing package SHA-512")


def inputs(app=ROOT / "app"):
    assets = app / "src/main/assets"
    files = {}
    for directory, names in RUNTIME_ASSETS.items():
        root = assets / directory
        require(root.is_dir() and not root.is_symlink(), f"Expected source directory: {directory}")
        children = {Path(key).name for key in RUNTIME_ASSETS if Path(key).parent == Path(directory)}
        require({p.name for p in root.iterdir()} == names | children, f"Unexpected {directory} inputs")
        for name in names:
            path = root / name
            require(path.is_file() and not path.is_symlink(), f"Expected source file: {name}")
            files[f"assets/{directory}/{name}"] = path.read_bytes()
    recipe = json.loads(files["assets/appine/MANIFEST.json"], object_pairs_hook=unique)
    require(recipe["schema"] == 2 and recipe["abi"] == ABI and recipe["libc"] == "glibc"
            and recipe["distro"] == "debian-13-trixie" and recipe["node"] == "26"
            and recipe["nodeAbi"] == 147 and recipe["dshInstall"] == "npm-on-first-choice"
            and not {"dsh", "npm", "pnpm"}.intersection(recipe), "Unexpected runtime contract")
    lib = recipe["libappine"]
    require(lib["file"] == "libappine.so" and re.fullmatch(
        r"https://github\.com/MeiXu6693/dsh-deck/releases/download/runtime-[0-9a-f]+/libappine\.so", lib["url"]),
        "Appine source")
    node = recipe["nodeDist"]
    ver = node["version"]
    require(re.fullmatch(r"26\.\d+\.\d+", ver) and
            node["url"] == f"https://nodejs.org/dist/v{ver}/node-v{ver}-linux-arm64.tar.xz", "Node source")
    image = recipe["rootfs"]
    require(re.fullmatch(r"https://raw\.githubusercontent\.com/debuerreotype/docker-debian-artifacts/"
                         r"[0-9a-f]{40}/trixie/oci/blobs/rootfs\.tar\.gz", image["url"]), "Debian source")
    for item in (recipe["libappine"], node, image, image["swr"]):
        require(re.fullmatch(r"[a-f0-9]{64}", item["sha256"]) and 0 < item["bytes"] <= 128 << 20,
                "Invalid runtime pin")
    lock = (TOOLS / "package-lock.json").read_bytes()
    require(recipe["installLock"] == {"sha256": hashlib.sha256(lock).hexdigest()}, "Lock digest mismatch")
    validate_lock(lock)
    files[LOCK] = lock
    return recipe, files
