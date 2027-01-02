"""Exercise the actual asset verifier using an offline GitHub CLI fixture."""
from hashlib import sha256
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


VERIFY = Path(__file__).resolve().parents[2] / ".dsh/skills/deck-release/scripts/verify-release.sh"


class PublishedAssets(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = {
            "PATH": str(self.root) + os.pathsep + os.environ["PATH"],
            "HOME": str(self.root),
        }
        # No network, sign-in or existing checkout is needed.
        for tool, body in {
            "git": """case "$1" in
                rev-parse) pwd ;;
                remote) echo 'https://github.com/example/deck.git' ;;
                *) exit 1 ;;
            esac""",
            "gh": """case "$1" in
                auth) exit 0 ;;
                api) case "$4" in *draft*) echo ok ;; *) cat assets ;; esac ;;
                release) cp "$7" "$9/" ;;
                *) exit 1 ;;
            esac""",
        }.items():
            path = self.root / tool
            path.write_text("#!/bin/sh\nset -eu\n" + body + "\n")
            path.chmod(0o755)

    def test_requires_both_version_matched_apks_and_their_own_digests(self):
        apk = "Deck-Harness-v1.2.3-arm64.apk"
        data = b"test"
        (self.root / apk).write_bytes(data)
        digest = sha256(data).hexdigest()
        gecko = "Deck-Harness-v1.2.3-gecko-arm64.apk"
        other = b"bundled"
        (self.root / gecko).write_bytes(other)
        gecko_digest = sha256(other).hexdigest()
        standard = f"{apk}\t{len(data)}\tsha256:{digest}\n"
        bundled = f"{gecko}\t{len(other)}\tsha256:{gecko_digest}\n"
        row = standard + bundled
        checksum = f"{digest}  ./{apk}\n{gecko_digest}  {gecko}\n"
        for assets, sums, ok in [
            (row, checksum, True),
            (standard, checksum, False),
            (bundled, checksum, False),
            (standard * 2, checksum, False),
            (row.replace("gecko-", "other-"), checksum, False),
            (row, checksum.replace(gecko_digest, digest), False),
            (row.replace("v1.2.3", "v1.2.30"), checksum.replace("v1.2.3", "v1.2.30"), False),
            (row + row.replace("arm64", "universal"), checksum, False),
            (row, checksum + checksum, False),
            (row, checksum.replace(digest, "0" * 64), False),
        ]:
            with self.subTest(assets=assets, sums=sums):
                (self.root / "assets").write_text(assets + "SHA256SUMS\t100\t\n")
                (self.root / "SHA256SUMS").write_text(sums)
                command = ["bash", VERIFY, "1.2.3"] + (["--download"] if ok else [])
                check = subprocess.run(command, cwd=self.root,
                                       env=self.env, capture_output=True, text=True, timeout=10)
                self.assertEqual(ok, check.returncode == 0, check.stderr)
