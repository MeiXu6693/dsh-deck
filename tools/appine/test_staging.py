import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from prepare_runtime import prepare


class StagingTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.cache = self.root / "cache" / "libappine.so"
        self.target = self.root / "output" / self.cache.name
        self.good = b"verified"
        self.recipe = dict(bytes=len(self.good), sha256=hashlib.sha256(self.good).hexdigest(),
                           url="https://example.org/libappine.so")

    def stage(self, **options):
        prepare(self.recipe, self.cache, self.target, **options)

    def test_cache_repair_never_publishes_corrupt_bytes(self):
        self.cache.parent.mkdir()
        self.cache.write_bytes(b"previous")
        self.target.parent.mkdir()
        self.target.write_bytes(self.good)
        with patch("prepare_runtime.download", lambda lib, path: path.write_bytes(b"bad data")):
            with self.assertRaisesRegex(ValueError, "digest"):
                self.stage(fetch=True)
        self.assertEqual(self.cache.read_bytes(), b"previous")
        self.assertEqual(self.target.read_bytes(), self.good)
        self.assertEqual(list(self.cache.parent.iterdir()), [self.cache])
        with patch("prepare_runtime.download", lambda lib, path: path.write_bytes(self.good)):
            self.stage(fetch=True)
        self.assertEqual(self.cache.read_bytes(), self.good)

    def test_staged_copy_is_verified_and_offline_check_does_not_repair_it(self):
        self.cache.parent.mkdir()
        self.cache.write_bytes(self.good)
        self.stage()
        self.assertEqual(self.target.read_bytes(), self.good)
        self.target.write_bytes(b"old")
        with self.assertRaisesRegex(ValueError, "size"):
            self.stage(check=True)
        self.assertEqual(self.target.read_bytes(), b"old")
        with patch("prepare_runtime.shutil.copyfile", lambda source, path: path.write_bytes(b"truncated")):
            with self.assertRaises(ValueError):
                self.stage()
        self.assertEqual(self.target.read_bytes(), b"old")
        self.assertEqual(list(self.target.parent.iterdir()), [self.target])

    def test_explicit_input_cannot_be_a_link_or_trigger_a_download(self):
        self.target.parent.mkdir()
        self.target.write_bytes(self.good)
        self.cache.parent.mkdir()
        self.cache.symlink_to(self.target)
        with patch("prepare_runtime.download", side_effect=AssertionError("network")):
            with self.assertRaises(ValueError):
                self.stage()
            self.cache.unlink()
            with self.assertRaises(ValueError):
                self.stage()
