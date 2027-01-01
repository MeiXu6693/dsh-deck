"""The normal maintenance suite runs without a sibling checkout, network or SDK."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import upstreams


class UpstreamInputsTest(unittest.TestCase):
    def test_checked_in_sources_and_install_graph(self):
        recipe, deps, members, projects = upstreams.inventory()
        self.assertEqual(recipe["oronix"]["commit"], projects["janux"].base)
        self.assertEqual("reference only", projects["extinguish"].kind)
        self.assertEqual({"@deepseek-ai/dsh", upstreams.BUNDLE}, set(deps))
        self.assertIn("dsh-cua-android", members)
        self.assertTrue(set(members).isdisjoint(deps))

    def test_report_focuses_on_features_and_keeps_bundle_members(self):
        report = subprocess.check_output(
            [sys.executable, upstreams.__file__], text=True, encoding="utf-8",
        )
        _, deps, members, projects = upstreams.inventory()
        for name, version in {**deps, **members}.items():
            self.assertIn(f"{name}@{version}", report)
        for source in projects.values():
            self.assertIn(f"{source.project}/tree/{source.base}", report)
        for tool in ("pnpm@", "koffi@", "Node "):
            self.assertNotIn(tool, report)

    def test_webview_is_opt_in_and_propagates_failure(self):
        with patch.object(subprocess, "call", return_value=2) as run:
            with patch.object(sys, "argv", ["upstreams.py", "--webview", "alpha"]):
                self.assertEqual(2, upstreams.main())
            checker = upstreams.ROOT / "tools/maintenance/webview/check.mjs"
            run.assert_called_once_with(["node", str(checker), "alpha"], cwd=upstreams.ROOT)
            with patch.object(sys, "argv", ["upstreams.py", "--webview", "locked"]), \
                    patch.object(upstreams, "inputs", side_effect=ValueError("bad lock")), \
                    patch.object(sys, "stderr"):
                with self.assertRaises(SystemExit) as stopped:
                    upstreams.main()
                self.assertEqual(2, stopped.exception.code)
            self.assertEqual(1, run.call_count)

    def test_members_come_from_the_verified_bridge_entry(self):
        recipe, files = upstreams.inputs()
        lock = json.loads(files[upstreams.LOCK])
        packages = lock["packages"]
        parent = "node_modules/" + upstreams.BUNDLE
        packages[parent]["bundleDependencies"].append("future-member")
        packages[parent]["dependencies"]["future-member"] = "1.2.3"
        packages[parent + "/node_modules/future-member"] = {"inBundle": True, "version": "1.2.3"}
        files[upstreams.LOCK] = json.dumps(lock).encode()
        with patch.object(upstreams, "inputs", return_value=(recipe, files)):
            self.assertEqual("1.2.3", upstreams.inventory()[2]["future-member"])

    def test_rejects_drift_in_original_attribution_or_build_provenance(self):
        read = upstreams.read
        for path, replacement, reason in (
            (upstreams.NOTICES, "SHA-256", "RecorderGuard"),
            (upstreams.JAVA + "gvoice/air/service/VoiceInterceptor.java", "GVoice-Air/tree", "attribution"),
            ("tools/janux/README.md", "Era-Nova/oronix/tree", "pinned source"),
            ("tools/remote-client/README.md", "remote/blob/", "pinned source"),
            ("tools/janux/build-bwrap.sh", "containers/bubblewrap", "Bubblewrap"),
            ("app/src/main/assets/remote/licenses.txt", "ds-harness-remote", "Remote revision"),
        ):
            def modified(name):
                return read(name).replace(replacement, replacement + "changed") if name == path else read(name)
            with self.subTest(path=path), patch.object(upstreams, "read", modified):
                with self.assertRaisesRegex(ValueError, reason):
                    upstreams.inventory()


class UpstreamComparisonTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.repo = Path(tmp.name)
        self.git("init", "-q")
        self.source = self.repo / "voice"
        self.source.mkdir()
        (self.source / "old.java").write_text("v1")
        (self.repo / "LICENSE").write_text("v1")
        self.base = self.commit()
        self.project = upstreams.Source("example/voice", self.base, "selected source", {"voice": "app"})

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.repo), *args], text=True).strip()

    def commit(self):
        self.git("add", ".")
        self.git("-c", "user.name=test", "-c", "user.email=test@example.invalid",
                 "-c", "commit.gpgSign=false", "commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def test_only_reviewed_paths_and_licenses_at_committed_revisions(self):
        (self.source / "old.java").unlink()
        (self.source / "new.java").write_text("v2")
        (self.repo / "LICENSE").write_text("v2")
        (self.repo / "other").write_text("v2")
        candidate = self.commit()
        self.git("tag", "review")
        (self.source / "dirty.java").write_text("uncommitted")
        before = self.git("status", "--porcelain")
        base, end, changes = upstreams.compare(self.project, self.repo, "review")
        self.assertEqual((self.base, candidate), (base, end))
        self.assertEqual(["M\tLICENSE", "A\tvoice/new.java", "D\tvoice/old.java"], changes.splitlines())
        self.assertEqual(before, self.git("status", "--porcelain"))
        self.assertEqual("", upstreams.compare(self.project, self.repo, self.base)[2])

    def test_missing_baseline_path_is_not_reported_as_unchanged(self):
        project = self.project._replace(paths={"absent": "app"})
        with self.assertRaisesRegex(ValueError, "Missing upstream paths"):
            upstreams.compare(project, self.repo, "HEAD")

    def test_janux_includes_the_release_build_and_embedded_policy(self):
        project = upstreams.inventory()[3]["janux"]
        for name in ("janux/engine.c", "Makefile", ".github/workflows/release.yml", "app/jni/janux/policy.c"):
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("v1")
        project = project._replace(base=self.commit())
        policy = self.repo / "app/jni/janux/policy.c"
        policy.write_text("v2")
        (policy.parent / "extra.c").write_text("new")
        (self.repo / "Makefile").write_text("v2")
        (self.repo / ".github/workflows/release.yml").write_text("v2")
        (self.repo / "app/other.java").write_text("unrelated")
        changes = upstreams.compare(project, self.repo, self.commit())[2]
        self.assertEqual(["M\t.github/workflows/release.yml", "M\tMakefile",
                          "A\tapp/jni/janux/extra.c", "M\tapp/jni/janux/policy.c"], changes.splitlines())

    def test_unchanged_file_must_match_local_digest_and_git_object(self):
        guard = self.repo / upstreams.GUARD
        guard.parent.mkdir(parents=True)
        local = upstreams.JAVA + "gvoice/air/service/RecorderGuard.java"
        original = (upstreams.ROOT / local).read_bytes()
        guard.write_bytes(original)
        project = self.project._replace(base=self.commit(), paths={upstreams.GUARD: local})
        self.assertEqual("", upstreams.compare(project, self.repo, "HEAD")[2])
        guard.write_bytes(original + b"\n")
        newer = project._replace(base=self.commit())
        with self.assertRaisesRegex(ValueError, "selected upstream commit"):
            upstreams.compare(newer, self.repo, "HEAD")
        notices = upstreams.read(upstreams.NOTICES)
        with patch.object(upstreams, "ROOT", self.repo), patch.object(upstreams, "read", return_value=notices):
            with self.assertRaisesRegex(ValueError, "differs"):
                upstreams.check_voice(project._replace(paths={upstreams.GUARD: upstreams.GUARD}))


if __name__ == "__main__":
    unittest.main()
