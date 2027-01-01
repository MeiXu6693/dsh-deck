"""Show Deck baselines and compare Git trees offline. --watch and --webview are explicit online checks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from typing import NamedTuple

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "janux"))
from prepare_runtime import verify
from runtime_contract import BUNDLE, LOCK, ROOT, inputs, require

JAVA = "app/src/main/java/com/"
APP = JAVA + "meixu6693/dshdeck/"
VOICE = "src/com/gvoice/air/"
GUARD = VOICE + "service/RecorderGuard.java"
NOTICES = "licenses/THIRD_PARTY_NOTICES.md"


class Source(NamedTuple):
    project: str
    base: str
    kind: str
    paths: dict[str, str]  # upstream path -> Deck review starting point


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def pin(project, path=NOTICES):
    links = re.findall(r"https://github\.com/" + re.escape(project) + r"/(tree|blob)/([^/)]+)", read(path))
    revision = next((ref for kind, ref in links if kind == "tree"), "")
    require(re.fullmatch("[0-9a-f]{40}", revision) and all(ref == revision for _, ref in links),
            f"{path}: expected one pinned source for {project}")
    return revision


def sources(recipe):
    # Use the existing attributions for source imports, the actual build inputs for binaries.
    remote = "liguobao/ds-harness-remote"
    revision = pin(remote, "tools/remote-client/README.md")
    require(re.search(rf"""^const revision = ['"]{revision}['"]""", read("tools/remote-client/build.mjs"), re.M) and
            read("app/src/main/assets/remote/licenses.txt").startswith(f"ds-harness-remote {revision}\n"),
            "Remote revision mismatch: check build.mjs, README.md and generated licenses.txt")
    oronix = "Era-Nova/oronix"
    engine = recipe["oronix"]["commit"]
    require(pin(oronix) == pin(oronix, "tools/janux/README.md") == engine,
            "Janux source links must match runtime.json")
    bwrap = "containers/bubblewrap"
    bubble = pin(bwrap)
    require(pin(bwrap, "tools/janux/README.md") == bubble and
            f"{bwrap} {bubble}" in read("tools/janux/build-bwrap.sh"), "Bubblewrap source mismatch")
    voice = "ken-0819/GVoice-Air"
    reference = "Moderpach/Extinguish"
    return {
        "gvoice": Source(voice, pin(voice), "selected source", {
            GUARD: JAVA + "gvoice/air/service/RecorderGuard.java",
            VOICE + "service/VolumeKeyAccessibilityService.java": JAVA + "gvoice/air/service/VoiceInterceptor.java",
            VOICE + "core/OemProfileRegistry.java": JAVA + "gvoice/air/core/OemProfileRegistry.java",
            VOICE + "core/DeviceDetector.java": JAVA + "gvoice/air/core/OemProfileRegistry.java",
        }),
        "extinguish": Source(reference, pin(reference, "docs/dev/upstreams.md"), "reference only", {
            "hidden-api/src/main/java": APP + "cap/phone/shell/DisplayPowerControl.kt",
            "shizuku-service/src/main/java": APP + "cap/phone/shell/DisplayPowerControl.kt",
        }),
        "janux": Source(oronix, engine, "release binary", {
            "janux": "janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/JanuxRuntime.kt",
            "app/jni/janux": "tools/janux/runtime.json",
            "Makefile": "tools/janux/runtime.json",
            ".github/workflows/release.yml": "tools/janux/prepare_runtime.py",
        }),
        "bubblewrap": Source(bwrap, bubble, "Janux sandbox patch", {".": "tools/janux/android-devices.patch"}),
        "remote": Source(remote, revision, "built client", {
            **{f"packages/{name}/src": "tools/remote-client/client.js"
               for name in ("client-core", "protocol", "crypto", "p2p", "webrtc")},
            "packages/app-core/src/services": "tools/remote-client/client.js",
            "packages/plugin/src": "tools/remote-client",
            "docs/device-pairing-v1.md": "tools/remote-client/pairing.js",
            "docs/dsh-web-client.zh.md": "tools/remote-client/client.js",
        }),
    }


def check_voice(source):
    guard = ROOT / source.paths[GUARD]
    require(not guard.is_symlink() and guard.is_file(), f"Expected regular source file: {guard}")
    hashes = re.findall(re.escape(GUARD) + r"`\s+\(SHA-256 `([0-9a-f]{64})`\)", read(NOTICES))
    require(hashes == [hashlib.sha256(guard.read_bytes()).hexdigest()],
            f"{guard.name} differs from the unchanged upstream file recorded in {NOTICES}")
    for path in set(source.paths.values()) - {source.paths[GUARD]}:
        header = read(path).split("*/", 1)[0]
        require(f"https://github.com/{source.project}/tree/{source.base}" in header and
                "SPDX-License-Identifier: Apache-2.0" in header, f"Check upstream attribution in {path}")


def inventory():
    recipe, files = inputs()
    verify(ROOT / "tools/janux/bwrap", recipe["bwrap"])
    verify(ROOT / "app/src/janux/assets/janux/closure.json", recipe["closure"])
    projects = sources(recipe)
    for source in projects.values():
        for path in source.paths.values():
            require((ROOT / path).exists(), f"Missing Deck review path: {path}")
    check_voice(projects["gvoice"])
    packages = json.loads(files[LOCK])["packages"]
    parent = "node_modules/" + BUNDLE
    members = {name: packages[parent + "/node_modules/" + name]["version"]
               for name in packages[parent]["bundleDependencies"]}
    # The runtime contract verifies the whole lock. Surface only the host and its feature bundle.
    features = {name: packages[""]["dependencies"][name] for name in ("@deepseek-ai/dsh", BUNDLE)}
    return recipe, features, members, projects


def compare(source, repo, ref, *, raw=False):
    def git(*args):
        return subprocess.check_output(
            ["git", "--no-replace-objects", "-C", str(repo), *args],
            env={**os.environ, "GIT_NO_LAZY_FETCH": "1", "GIT_ALLOW_PROTOCOL": ""},
            text=True, encoding="utf-8",
        ).rstrip()

    def commit(value):
        return git("rev-parse", "--verify", "--end-of-options", value + "^{commit}")

    base, candidate = commit(source.base), commit(ref)
    paths = list(source.paths)
    expected = set(paths) - {"."}
    if expected:
        found = git("ls-tree", "--name-only", base, "--", *sorted(expected)).splitlines()
        missing = expected.difference(found)
        require(not missing, f"Missing upstream paths at {base}: {sorted(missing)}")
    if GUARD in source.paths:
        require(git("rev-parse", base + ":" + GUARD) ==
                git("hash-object", "--no-filters", str(ROOT / source.paths[GUARD])),
                "RecorderGuard.java does not match the selected upstream commit")
    format_args = ("--raw", "--abbrev=40") if raw else ("--name-status",)
    changes = git("diff", "--no-ext-diff", "--no-textconv", "--no-renames", *format_args,
                  base, candidate, "--", *paths, "LICENSE*", "COPYING*", "NOTICE*")
    return base, candidate, changes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--compare", nargs=3, metavar=("PROJECT", "CHECKOUT", "REF"),
                        help="show changes in the reviewed paths, ignoring the working tree")
    action.add_argument("--webview", metavar="DSH",
                        help="run the isolated Web check for locked, latest, alpha or an exact DSH version")
    action.add_argument("--watch", nargs="?", const="scan", choices=("scan", "test"),
                        help="inspect public upstreams, or run Deck regressions for the saved scan with --watch test")
    args = parser.parse_args()
    try:
        if args.watch:
            import watch_upstreams
            return watch_upstreams.main(args.watch)
        if args.webview is not None:
            if args.webview == "locked":
                inputs()
            checker = ROOT / "tools/maintenance/webview/check.mjs"
            return subprocess.call(["node", str(checker), args.webview], cwd=ROOT)
        recipe, deps, members, projects = inventory()
        if args.compare:
            name, repo, ref = args.compare
            if name not in projects:
                parser.error("choose a project from " + ", ".join(projects))
            source = projects[name]
            base, candidate, changes = compare(source, repo, ref)
            print(source.project, f"({source.kind})", base, "->", candidate)
            for path, local in source.paths.items():
                print(f"  {path} -> {local}")
            print(changes or "No changes in the reviewed paths.")
        else:
            print("Deck feature upstreams (repository baselines)")
            for name, version in deps.items():
                print(f"  {name}@{version}")
                if name == BUNDLE:
                    for child, child_version in members.items():
                        print(f"    {child}@{child_version}")
            for name, source in projects.items():
                print(name, f"({source.kind})", f"https://github.com/{source.project}/tree/{source.base}")
                if name == "janux":
                    print(f"  Oronix {recipe['oronix']['version']} libjanux.so SHA-256 {recipe['libjanux']['sha256']}")
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError) as error:
        parser.exit(2 if args.webview is not None or args.watch else 1, f"upstreams: {error}\n")


if __name__ == "__main__":
    sys.exit(main())
