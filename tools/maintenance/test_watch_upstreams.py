"""Watch policy, negative controls and local regressions, without a network or SDK."""
from contextlib import redirect_stdout
import hashlib
from io import BytesIO, StringIO
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import upstreams
import watch_upstreams as watch


class WatchTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo = Path(temp.name)

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.repo), *args], text=True).strip()

    def commit(self):
        self.git("add", ".")
        self.git("-c", "user.name=test", "-c", "user.email=test@example.invalid",
                 "-c", "commit.gpgSign=false", "commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def test_sources_keep_references_and_self_maintained_plugins_separate(self):
        _, sources = watch.projects()
        self.assertEqual(set(sources), {"janux", "gvoice", "bubblewrap", "remote", "scrcpy", "extinguish", "mika"})
        self.assertIsNone(sources["mika"])
        self.assertNotIn("mika", upstreams.inventory()[3])
        self.assertEqual("reference only", sources["extinguish"].kind)
        self.assertEqual("review point", sources["scrcpy"].kind)
        self.assertEqual("selected source", sources["gvoice"].kind)
        self.assertEqual(4, len(sources["gvoice"].paths))
        for classes in watch.PHONE_TESTS.values():
            for cls in classes:
                self.assertTrue(list((upstreams.ROOT / "app/src/test").rglob(cls + ".kt")), cls)

    def test_same_path_new_content_changes_key_but_outside_edits_do_not(self):
        self.git("init", "-q", "-b", "candidate")
        tracked = self.repo / "selected"
        tracked.write_text("base")
        source = upstreams.Source("example/project", self.commit(), "built client", {"selected": "app"})

        def inspect():
            with patch.object(watch, "fetch", return_value=self.git("rev-parse", "HEAD")), \
                    patch.object(watch, "remote_entries", return_value={"selected"}):
                return watch.inspect("remote", source, self.repo, {})

        self.assertEqual("CURRENT", inspect()["state"])
        tracked.write_text("update")
        self.commit()
        first = inspect()
        self.assertEqual("REVIEW", first["state"])
        (self.repo / "other").write_text("outside")
        self.commit()
        self.assertEqual(first["key"], inspect()["key"])
        tracked.write_text("another update")
        self.commit()
        self.assertNotEqual(first["key"], inspect()["key"])
        tracked.rename(self.repo / "renamed")
        (self.repo / "LICENSE").write_text("license")
        self.commit()
        removed = inspect()
        self.assertEqual("FAIL", removed["state"])
        self.assertEqual(["selected"], removed["imports"]["missing"])
        self.assertEqual(["selected", "LICENSE"], removed["sample"])

    def test_remote_watch_covers_direct_imports_without_bundle_suites(self):
        paths = watch.remote_entries()
        for target in ("app-core/src/services/api.ts", "protocol/src/base64url.ts", "client-core/src/index.ts",
                       "plugin/src/pairing-contract.ts", "plugin/src/plugin-stream.ts"):
            self.assertIn("packages/" + target, paths)
        self.assertEqual(["controller.test.mjs", "hosts.test.mjs"], [p.name for p in watch.REMOTE_TESTS])

    def test_gvoice_changes_distinguish_the_original_from_adapted_code(self):
        self.git("init", "-q", "-b", "candidate")
        source = watch.projects()[1]["gvoice"]
        original = upstreams.ROOT / source.paths[upstreams.GUARD]
        for path in source.paths:
            file = self.repo / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(original.read_bytes() if path == upstreams.GUARD else b"fixture")
        source = source._replace(base=self.commit())

        def inspect():
            with patch.object(watch, "fetch", return_value=self.git("rev-parse", "HEAD")):
                return watch.inspect("gvoice", source, self.repo, {})

        (self.repo / "other.java").write_text("not used")
        self.commit()
        self.assertEqual("CURRENT", inspect()["state"])
        (self.repo / upstreams.VOICE / "core/DeviceDetector.java").write_text("change")
        self.commit()
        adapted = inspect()
        self.assertEqual("REVIEW", adapted["state"])
        self.assertIn("RecorderGuard 原件一致", adapted["notes"])
        self.assertIn("改编来源有变化", adapted["notes"][-1])
        (self.repo / upstreams.GUARD).write_text("changed upstream")
        self.commit()
        self.assertIn("RecorderGuard 原件有变化", inspect()["notes"])
        self.assertEqual(self.git("rev-parse", source.base + ":" + upstreams.GUARD),
                         self.git("hash-object", "--no-filters", str(original)))

    def test_design_filters_changes_to_public_text_and_does_not_publish_it(self):
        docs = "+++ b/README.md\n@@ sample @@\n-悬浮窗\n+副屏\n+Phone preview\n+智慧助手 SECRET_VALUE"
        self.assertEqual([], watch.design_changes("+backup\n 悬浮窗 unchanged")[0])
        self.assertEqual(["智慧助手"], watch.design_changes("", "Default assistant")[0])
        with patch.object(watch, "fetch", return_value="1" * 40), \
                patch.object(watch, "release", return_value={"tag": "v1.2.3", "body": "PRIVATE_NOTES"}), \
                patch.object(watch, "git", side_effect=["2" * 40, docs]) as git:
            row = watch.inspect("mika", None, self.repo, {})
        self.assertEqual(list(watch.DESIGN), row["areas"])
        self.assertTrue(all(p.endswith(".md") for p in git.call_args.args[-2:]))
        watch.plan([row], "changes", {})
        output = watch.summary([row]) + json.dumps(row)
        self.assertNotIn("SECRET_VALUE", output)
        self.assertNotIn("PRIVATE_NOTES", output)
        self.assertNotIn("source", row)

    def test_mika_review_uses_release_text_only_for_new_releases(self):
        base = upstreams.pin(watch.MIKA, watch.DOC)
        for commit, notes, selected in [(base, "悬浮窗", []), ("a" * 40, "预览手机", ["手机预览"]),
                                        ("b" * 40, "general release", list(watch.DESIGN))]:
            with patch.object(watch, "release", return_value={"tag": "v2.3.4", "body": notes}), \
                    patch.object(watch, "fetch", return_value="1" * 40), \
                    patch.object(watch, "git", side_effect=[commit, "+unrelated docs"]), \
                    patch.object(upstreams, "compare", side_effect=AssertionError):
                row = watch.inspect("mika", None, self.repo, {})
            watch.plan([row], "changes", {})
            self.assertEqual(selected, row.get("targets", []))
            self.assertEqual("PENDING" if selected else "SKIPPED", row["test"])

    def test_same_tag_different_release_identity_is_a_failure(self):
        recipe, sources = watch.projects()
        pin = recipe["oronix"]
        release = {"tag": "v" + pin["version"], "bytes": pin["bytes"], "sha256": "0" * 64}
        with patch.object(watch, "fetch", return_value=pin["commit"]), \
                patch.object(watch, "release", return_value=release), \
                patch.object(watch, "git", return_value=pin["commit"]), \
                patch.object(upstreams, "compare", return_value=("", "", "")):
            row = watch.inspect("janux", sources["janux"], self.repo, recipe)
        self.assertEqual("FAIL", row["state"])
        self.assertEqual(1, watch.outcome([dict(row, test="PASS")]))

    def test_new_release_checks_its_own_tree_and_records_the_engine_separately(self):
        recipe, sources = watch.projects()
        source = sources["janux"]
        release = {"tag": "v1.2.3", "bytes": 42, "sha256": "f" * 64}
        with patch.object(watch, "fetch", return_value="1" * 40), \
                patch.object(watch, "release", return_value=release), \
                patch.object(watch, "git", return_value="2" * 40), \
                patch.object(upstreams, "compare", return_value=("", "", "")) as compare, \
                patch.object(watch, "candidate_engine", return_value=recipe["libjanux"]):
            row = watch.inspect("janux", source, self.repo, recipe)
        self.assertEqual(["candidate", "published"], [c.args[2] for c in compare.call_args_list])
        self.assertEqual("REVIEW", row["state"])
        self.assertEqual(recipe["libjanux"], row["release"]["engine"])
        self.assertIn("引擎字节未变", row["notes"][-1])

    def test_apk_requires_matching_bytes_digest_and_arm64_engine(self):
        lib = b"\x7fELF\x02\x01" + bytes(12) + b"\xb7\x00" + bytes(44)

        def inspect(content, *, path="lib/arm64-v8a/libjanux.so", **changes):
            buffer = BytesIO()
            with zipfile.ZipFile(buffer, "w") as apk:
                apk.writestr(path, content)
            raw = buffer.getvalue()
            asset = {"asset": 10, "bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}
            with patch.object(watch, "request", return_value=raw) as read:
                result = watch.candidate_engine("example/engine", {**asset, **changes})
                self.assertTrue(read.call_args.kwargs["binary"])
                return result

        self.assertEqual({"sha256": hashlib.sha256(lib).hexdigest(), "bytes": len(lib)}, inspect(lib))
        self.assertIsNone(inspect(lib, bytes=1))
        self.assertIsNone(inspect(lib, sha256="0" * 64))
        self.assertIsNone(inspect(lib, path="lib/x86/libjanux.so"))
        self.assertIsNone(inspect(lib[:18] + b"\x3e\x00" + lib[20:]))
        self.assertIsNone(inspect(b"not an ELF file"))
        with patch.object(watch, "request") as read, self.assertRaises(ValueError):
            watch.candidate_engine("example/engine", {"bytes": 33 << 20})
        read.assert_not_called()

    def test_release_notes_and_unsupported_tags_never_reach_git(self):
        with patch.object(watch, "request", return_value='{"tag_name": "v1.2.3:injected"}'):
            with self.assertRaises(ValueError):
                watch.release(watch.MIKA)

    def test_bubblewrap_patch_is_dry_run_and_detects_conflicts(self):
        self.git("init", "-q", "-b", "candidate")
        source = self.repo / "bubblewrap.c"
        lines = [line[1:] for line in upstreams.read("tools/janux/android-devices.patch").splitlines()
                 if line.startswith("-") and not line.startswith("--- ")]
        source.write_text("\n" * 1438 + lines[0] + "\n" * 26 + "\n".join(lines[1:]) + "\n")
        self.commit()
        self.assertTrue(watch.check_patch(self.repo))
        self.assertEqual("", self.git("status", "--porcelain"))
        source.write_text("unrelated contents\n")
        self.commit()
        self.assertFalse(watch.check_patch(self.repo))
        self.assertEqual("", self.git("status", "--porcelain"))

    def test_blocked_project_does_not_hide_other_results_or_diagnostics(self):
        def inspect(name, *_):
            if name == "janux":
                raise ValueError("PRIVATE_TEXT")
            return {"name": name, "state": "CURRENT", "key": "test", "notes": []}

        with patch.object(watch, "inspect", side_effect=inspect), patch("builtins.print"):
            rows = watch.scan()
        watch.plan(rows, "full", {})
        self.assertEqual(2, watch.outcome(rows))
        self.assertEqual(len(watch.LABELS) - 1, sum(r["test"] == "PENDING" for r in rows))
        self.assertNotIn("PRIVATE_TEXT", watch.summary(rows))

    def test_transport_failures_identify_the_step_without_logging_command_or_body(self):
        timeout = subprocess.TimeoutExpired(["gh", "api", "PRIVATE_URL"], 60, stderr=b"PRIVATE_BODY")
        failed = subprocess.CalledProcessError(128, ["git", "fetch", "PRIVATE_URL"], stderr=b"PRIVATE_BODY")
        self.assertIn("发布物超时", watch.blocked_reason(timeout))
        self.assertIn("Git 获取失败", watch.blocked_reason(failed))
        for error in (failed, timeout):
            self.assertNotIn("PRIVATE", watch.blocked_reason(error))

    def test_daily_reuses_only_identical_success_and_full_run_is_never_skipped(self):
        def plan(mode, key, state="REVIEW"):
            row = {"name": "remote", "state": state, "key": "current"}
            watch.plan([row], mode, {"remote": key})
            return row["test"]
        self.assertEqual("REUSED", plan("daily", "current"))
        self.assertEqual("PENDING", plan("daily", "older"))
        self.assertEqual("PENDING", plan("daily", "current", "FAIL"))
        self.assertEqual("SKIPPED", plan("daily", "older", "CURRENT"))
        self.assertEqual("PENDING", plan("full", "current", "CURRENT"))
        self.assertEqual("PENDING", plan("full", "current"))

    def test_only_deck_commands_run_and_failures_are_not_silently_skipped(self):
        rows = [
            {"name": "mika", "areas": ["手机预览"], "state": "REVIEW"},
            {"name": "extinguish", "state": "CURRENT"},
            {"name": "remote", "state": "REVIEW", "sample": ["never-execute"]},
            {"name": "janux", "state": "REVIEW"},
        ]
        watch.plan(rows, "changes", {})
        with patch.object(subprocess, "run", return_value=subprocess.CompletedProcess([], 1)) as invoke:
            watch.regress(rows)
        self.assertEqual(["FAIL", "SKIPPED", "FAIL", "FAIL"], [r["test"] for r in rows])
        self.assertEqual(1, watch.outcome(rows))
        self.assertNotIn("never-execute", str(invoke.call_args_list))
        self.assertEqual(["node", "--test", "--test-concurrency=1", *watch.REMOTE_TESTS],
                         invoke.call_args_list[0].args[0])
        self.assertIn("*.CapsulePreviewTest", invoke.call_args.args[0])
        self.assertNotIn("*.VolumeKeyDarkScreenRulesTest", invoke.call_args.args[0])
        self.assertNotIn("*.CapsuleVoiceTest", invoke.call_args.args[0])

    def test_daily_round_trip_retries_failures_and_caches_only_success(self):
        report = self.repo / "report.json"
        verified = self.repo / "verified.json"
        verified.write_text("damaged cache")
        results = self.repo / "output"

        def scan():
            return [{"name": k, "state": "REVIEW" if k == "remote" else "CURRENT",
                     "notes": [], "areas": [], "key": "new"} for k in watch.LABELS]

        with patch.multiple(watch, OUTPUT=self.repo, REPORT=report, VERIFIED=verified, scan=scan), \
                patch.dict(os.environ, DECK_UPSTREAM_MODE="daily", GITHUB_OUTPUT=str(results)), \
                patch.object(subprocess, "run") as run, redirect_stdout(StringIO()):
            self.assertEqual(0, watch.main("scan"))
            self.assertEqual(["janux=false", "android=false", "remote=true"], results.read_text().splitlines())
            run.return_value = subprocess.CompletedProcess([], 1)
            self.assertEqual(1, watch.main("test"))
            self.assertEqual("damaged cache", verified.read_text())
            run.return_value = subprocess.CompletedProcess([], 0)
            self.assertEqual(0, watch.main("test"))
            self.assertEqual({"remote": "new"}, json.loads(verified.read_text()))
            self.assertEqual(0, watch.main("scan"))
            self.assertEqual(0, watch.main("test"))
            self.assertEqual(2, run.call_count)
            rows = json.loads(report.read_text())
            self.assertEqual(["remote"], [r["name"] for r in rows if r["test"] == "REUSED"])
