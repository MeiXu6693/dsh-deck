"""Run Debian setup in a disposable directory with an offline package manager."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from runtime_contract import inputs


class BootstrapTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.recipe, files = inputs()
        cls.init = files["assets/appine/init.sh"].decode()
        subprocess.run(["/bin/sh", "-n"], input=cls.init, text=True, check=True)

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        # Redirect guest paths, including absolute tools. The only command search
        # path is this fixture. No real package manager or model is contacted.
        script = re.sub(r"(?<![\w./-])/(?=(?:etc|opt|run|root|workspace|tmp|var|bin|usr)(?:/|\b))", "./", self.init)
        self.write("init.sh", script)
        self.write("etc/os-release", 'ID=debian\nVERSION_ID="13"\n')
        self.write("usr/share/keyrings/debian-archive-keyring.pgp", "local fixture")
        self.write("opt/deck/bootstrap-ca.pem", "local fixture")
        self.write("etc/apt/deck-main.list", "")
        self.write("node.tar.xz", "")
        for name in ("grep", "cat", "awk", "cut", "mkdir", "chmod"):
            self.link("bin/" + name, name)
        self.write("bin/apt-cache", "echo 'Filename: pool/fixture.deb'\necho 'Size: 1024'", True)
        self.write("bin/apt-get", """
            printf '%s\\n' "$@" > apt.args
            if [ "$FAILURE" ]; then echo "$FAILURE"; exit 1; fi
            if [ "$STALL" ]; then exec /bin/sleep 10; fi
        """, True)
        self.write("bin/date", "read n < now; echo $((n+10)) > now; echo $n", True)
        self.write("bin/du", 'read n < now; if [ "$STALL" = slow ]; then echo "$n"; else echo 0; fi', True)
        self.write("bin/sleep", "exec /bin/sleep 0.05", True)
        self.write("now", "0\n")

    def write(self, path, text, executable=False):
        file = self.root / path
        file.parent.mkdir(exist_ok=True, parents=True)
        file.write_text(("#!/bin/sh\n" if executable else "") + text)
        if executable:
            file.chmod(0o700)

    def link(self, path, name):
        link = self.root / path
        link.parent.mkdir(exist_ok=True, parents=True)
        link.symlink_to(shutil.which(name))

    def setup_guest(self, phase, expected, failure="", stall=""):
        node = self.recipe["nodeDist"]
        mirrors = self.recipe["mirrors"]
        result = subprocess.run([
            "/bin/sh", "init.sh", phase, "1", "node.tar.xz", node["sha256"], node["version"],
            str(self.recipe["nodeAbi"]), str(len(mirrors)), *mirrors, *self.recipe["packages"],
        ], cwd=self.root, env={"PATH": str(self.root / "bin"), "FAILURE": failure, "STALL": stall},
            capture_output=True, text=True, timeout=8)
        self.assertEqual(result.returncode, expected, result.stderr + result.stdout)
        return result.stdout

    @property
    def args(self):
        return (self.root / "apt.args").read_text().splitlines()

    def test_index_preserves_mirror_order_and_requires_signed_sources(self):
        output = self.setup_guest("index", 0)
        self.assertIn("DECK_APT_INDEXED", output)
        self.assertIn("DECK_APT_SAMPLE 1024 pool/fixture.deb", output)
        self.assertIn("--error-on=any", self.args)
        sources = (self.root / "etc/apt/sources.list.d/debian.sources").read_text()
        for entry in sources.strip().split("\n\n"):
            self.assertRegex(entry, r"Signed-By: \.?/usr/share/keyrings/debian-archive-keyring\.pgp")
            self.assertNotIn("trusted: yes", entry.lower())
        for name in ("main", "security"):
            urls = (self.root / f"etc/apt/deck-{name}.list").read_text().splitlines()
            self.assertEqual(len(urls), len(self.recipe["mirrors"]))
            for priority, (line, mirror) in enumerate(zip(urls, self.recipe["mirrors"]), start=1):
                self.assertTrue(line.startswith(mirror + "/"))
                self.assertTrue(line.endswith(f"priority:{priority}"))

    def test_only_fetch_downloads_and_only_transient_failures_retry(self):
        self.assertIn("DECK_APT_DOWNLOADED", self.setup_guest("fetch", 0))
        self.assertIn("--download-only", self.args)
        self.assertEqual(self.args[-len(self.recipe["packages"]):], self.recipe["packages"])
        for message, reason in [("Hash Sum mismatch", "integrity"), ("NO_PUBKEY", "signature"),
                                ("No space left on device", "disk")]:
            with self.subTest(reason=reason):
                self.assertIn("DECK_APT_FAIL " + reason, self.setup_guest("index", 65, message))
        self.assertIn("DECK_APT_FAIL network", self.setup_guest("index", 75, "Could not resolve"))
        self.assertIn("DECK_APT_FAIL install", self.setup_guest("finish", 65, "Could not resolve"))
        self.assertIn("--no-download", self.args)

    def test_supervisor_reaps_and_reports_stalled_or_slow_fetch(self):
        for problem in ("stalled", "slow"):
            with self.subTest(problem=problem):
                self.assertIn("DECK_APT_RETRY " + problem, self.setup_guest("fetch", 75, stall=problem))
