import tempfile
import unittest
from pathlib import Path

from check_scope import git, inspect, validate


class ScopeTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        git(self.root, "init", "-q")
        (self.root / "old.md").write_text("original\n")
        git(self.root, "add", ".")
        self.commit()
        self.task = dict(base=git(self.root, "rev-parse", "HEAD").decode().strip(),
                         files=["new.md"], acceptance=["can open the guide"])

    def commit(self):
        git(self.root, "-c", "user.name=test", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgSign=false", "commit", "-qm", "fixture")

    def test_rename_requires_both_paths_after_commit(self):
        git(self.root, "mv", "old.md", "new.md")
        self.commit()
        self.assertEqual(["old.md"], inspect(self.root, self.task)["outside"])
        self.task["files"].append("old.md")
        self.assertEqual("PASS", inspect(self.root, self.task)["scope"])

    def test_staged_unstaged_and_untracked(self):
        (self.root / "new.md").write_text("ok")
        self.assertEqual("PASS", inspect(self.root, self.task)["scope"])
        (self.root / "old.md").write_text("staged")
        git(self.root, "add", "old.md")
        (self.root / "old.md").write_text("original\n")
        (self.root / "other.md").write_text("untracked")
        result = inspect(self.root, self.task)
        self.assertEqual(["old.md", "other.md"], result["outside"])

    def test_rejects_wildcards_traversal_and_empty_input(self):
        for path in ("docs/**", "../docs", "/tmp/x", "a/../x", "./x", ".git/config", ""):
            with self.subTest(path=path), self.assertRaises(ValueError):
                validate(dict(self.task, files=[path]))
        with self.assertRaises(ValueError):
            validate(dict(self.task, acceptance=[]))
