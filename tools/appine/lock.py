"""Regenerate the Linux arm64 npm lock in isolation and verify it before updating the APK recipe."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

from runtime_contract import ROOT, TOOLS, require, shared_dsh_graph, unique, validate_lock

LOCK = TOOLS / "package-lock.json"
RECIPE = ROOT / "app/src/main/assets/appine/MANIFEST.json"


def generate():
    with tempfile.TemporaryDirectory() as work:
        temp = Path(work)
        (temp / "package.json").write_bytes((TOOLS / "package.json").read_bytes())
        lock = temp / LOCK.name
        # Seeding npm with the previous release can retain old peers at the
        # root and duplicate the host services inside every new consumer.
        previous = LOCK.read_bytes()
        graph = json.loads(previous, object_pairs_hook=unique)["packages"]
        selected = json.loads((temp / "package.json").read_bytes())["dependencies"]["@deepseek-ai/dsh"]
        if shared_dsh_graph(graph, selected):
            lock.write_bytes(previous)
        flags = ["--ignore-scripts", "--include=optional", "--no-audit", "--no-fund",
                 "--os=linux", "--cpu=arm64", "--libc=glibc", "--registry=https://registry.npmjs.org"]
        subprocess.run(["npm", "install", "--package-lock-only", *flags], cwd=temp, check=True)
        candidate = lock.read_bytes()
        validate_lock(candidate)
        subprocess.run(["npm", "ci", "--dry-run", "--offline", "--cache", temp / "empty-cache", *flags],
                       cwd=temp, check=True, stdout=subprocess.DEVNULL)
        return candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="update the lock and its SHA-256 in the recipe")
    args = parser.parse_args()
    data = generate()
    source = RECIPE.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    previous = json.loads(source, object_pairs_hook=unique)["installLock"]["sha256"]
    if LOCK.read_bytes() != data or previous != digest:
        require(args.write, "Install inputs changed. Run python3 tools/appine/lock.py --write and review the diff.")
        require(len(previous) == 64 and source.count(previous.encode()) == 1, "Ambiguous install lock digest")
        LOCK.write_bytes(data)
        RECIPE.write_bytes(source.replace(previous.encode(), digest.encode()))
    print("Verified install lock", digest)


if __name__ == "__main__":
    main()
