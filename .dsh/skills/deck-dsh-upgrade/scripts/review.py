"""Read verified public npm archives without extracting or executing upstream code."""
import argparse
import base64
import concurrent.futures
import hashlib
import io
import json
import re
import tarfile
import urllib.request
from pathlib import Path

# Paths are relative to the host's @deepseek-ai directory.
FILES = {
    "dsh-cua": ["lib/index.js", "lib/client.js", "lib/protocol.js"],
    **{name: ["lib/index.js"] for name in (
        "dsh-client-modules", "dsh-computer-use", "dsh-mcp-client", "dsh-plugin-manager",
        "dsh-web-app", "dsh-app-boot", "dsh-config-editor", "dsh-typert-registry", "dsh-settings",
    )},
}


def read(url, limit):
    with urllib.request.urlopen(url, timeout=30) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError("Oversized response for " + url)
    return data


def inspect(name, version):
    base = "https://registry.npmjs.org/@deepseek-ai/" + name
    meta = json.loads(read(base + "/" + version, 2 << 20))
    if meta["name"] != "@deepseek-ai/" + name or meta["version"] != version:
        raise ValueError("Unexpected metadata for " + name)
    blob = read(base + "/-/" + name + "-" + version + ".tgz", 32 << 20)
    actual = "sha512-" + base64.b64encode(hashlib.sha512(blob).digest()).decode()
    if actual != meta["dist"]["integrity"]:
        raise ValueError("Integrity mismatch for " + name)
    files = {}
    with tarfile.open(fileobj=io.BytesIO(blob), mode="r|gz") as archive:
        for entry in archive:
            key = entry.name.removeprefix("package/")
            if key not in FILES[name]:
                continue
            if not entry.isfile() or entry.size > 8 << 20 or key in files:
                raise ValueError("Unexpected archive entry for " + name)
            files[key] = archive.extractfile(entry).read()
    if set(files) != set(FILES[name]):
        raise ValueError("Missing files in " + name)
    return files


def sha(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--patch", default="external", help="Patch containing the original edits")
    args = parser.parse_args()
    if not re.fullmatch(r"\d+\.\d+\.\d+(?:-[\w.-]+)?", args.version):
        parser.error("Supply an exact npm version")
    manifest = json.loads(args.manifest.read_text(encoding="utf8"))
    template = manifest["patches"][args.patch]
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        packages = dict(zip(FILES, pool.map(lambda name: inspect(name, args.version), FILES)))
    hashes = {name + "/" + path: sha(data) for name, files in packages.items() for path, data in files.items()}
    patch = {"editsFrom": args.patch}
    for key in ("index", "client"):
        data = packages["dsh-cua"]["lib/" + key + ".js"]
        text = data.decode("utf8")
        for i, (old, new) in enumerate(template[key]["edits"]):
            if not old or text.count(old) != 1:
                raise ValueError(f"Review {key} edit {i + 1} before declaring support")
            text = text.replace(old, new)
        patch[key] = {"before": sha(data), "after": sha(text.encode("utf8"))}
    print(json.dumps({"version": args.version, "files": hashes, "patch": patch}, indent=2))


if __name__ == "__main__":
    main()
