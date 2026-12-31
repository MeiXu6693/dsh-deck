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
    "sandbox": {"deck"},
    "harness": set("""android-session-publish.cjs ca-certificates.pem deck-acp.yml
        deck-host-control.mjs deck-bundle-layout.cjs deck-cua-compat.cjs deck-rescue.yml
        deck-android-terminal.mjs deck-phone-channel.cjs deck-register-bundle.cjs deck-runtime.mjs deck-sandbox-context.mjs
        deck-sdk.yml deck-settings-sessions.mjs deck-store-fs.cjs deck-web.yml""".split()),
    "harness/rescue": {"client.js", "host.mjs", "manifest.json"},
}
BUNDLE = "dsh-deck-bridge"
CUA_PROVIDER = "dsh-cua-android"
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
    # Only the provider is host-facing. Derive tarball coverage from the lock, not a plugin list.
    require(isinstance(children, list) and isinstance(dependencies, dict)
            and all(isinstance(c, str) and re.fullmatch(PACKAGE, c, re.ASCII) for c in children)
            and len(set(children)) == len(children) and CUA_PROVIDER in children
            and set(children) <= dependencies.keys(), "Invalid bundle declaration")
    bundled = {parent + "/node_modules/" + child for child in children}
    require(bundled <= packages.keys(), "Incomplete plugin group")
    require(packages[parent + "/node_modules/" + CUA_PROVIDER]["version"] == dependencies[CUA_PROVIDER],
            "Android CUA version mismatch")
    for path, entry in packages.items():
        if not path:
            continue
        require(re.fullmatch(rf"node_modules/{PACKAGE}(?:/node_modules/{PACKAGE})*", path, re.ASCII)
                and not {".", ".."}.intersection(path.split("/")), "Invalid package path")
        require(not (entry.keys() - LOCK_FIELDS) and re.fullmatch(r"[0-9][a-zA-Z0-9.+~-]*", entry["version"]),
                "Invalid package metadata")
        if path in bundled or (entry.get("inBundle") is True and
                               any(path.startswith(root + "/node_modules/") for root in bundled)):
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


def validate_engine(recipe):
    source = recipe["oronix"]
    version = source["version"]
    require(re.fullmatch(r"\d+\.\d+\.\d+", version)
            and source["url"] == f"https://github.com/Era-Nova/oronix/releases/download/v{version}/oronix-v{version}.apk"
            and re.fullmatch(r"[0-9a-f]{40}", source["commit"]), "Unexpected Janux source")
    previous = recipe["previousStoreWriters"]
    require(isinstance(previous, list) and all(isinstance(d, str) and re.fullmatch(r"[0-9a-f]{64}", d) for d in previous)
            and len(previous) == len(set(previous)) and recipe["libjanux"]["sha256"] not in previous,
            "Invalid Janux store writer history")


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
    recipe = json.loads((ROOT / "tools/janux/runtime.json").read_bytes(), object_pairs_hook=unique)
    require(set(recipe) == {"abi", "node", "nodeAbi", "nodeDist", "installLock", "oronix", "libjanux", "previousStoreWriters",
                            "bwrap", "closure"} and recipe["abi"] == ABI and recipe["node"] == "26"
            and recipe["nodeAbi"] == 147 and re.fullmatch(r"26\.\d+\.\d+", recipe["nodeDist"]["version"]),
            "Unexpected Janux runtime contract")
    validate_engine(recipe)
    for key in ("oronix", "libjanux", "bwrap", "closure"):
        item = recipe[key]
        require(re.fullmatch(r"[a-f0-9]{64}", item["sha256"]) and 0 < item["bytes"] <= 128 << 20,
                f"Invalid runtime pin: {key}")
    lock = (TOOLS / "package-lock.json").read_bytes()
    require(recipe["installLock"] == {"sha256": hashlib.sha256(lock).hexdigest()}, "Lock digest mismatch")
    validate_lock(lock)
    files[LOCK] = lock
    return recipe, files
