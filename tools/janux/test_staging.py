import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from prepare_runtime import prepare
from runtime_contract import ABI, inputs


def pin(data):
    return {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


class StagingTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.target = Path(folder.name) / "output" / "libjanux.so"
        self.source = Path(folder.name) / self.target.name
        self.good = b"verified"
        self.pins, _ = inputs()
        self.pins["libjanux"] = pin(self.good)

    def stage_apk(self, library, corrupt=False):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as archive:
            archive.writestr(f"lib/{ABI}/{self.target.name}", library)
        data = stream.getvalue()
        self.pins["oronix"] = pin(data)
        if corrupt:
            data = data[::-1]
        with patch("prepare_runtime.download", lambda lib, path: path.write_bytes(data)):
            prepare(self.pins, self.target)

    def test_corrupt_download_or_extraction_never_replaces_previous_library(self):
        self.target.parent.mkdir()
        self.target.write_bytes(b"previous")
        for library, corrupt in [(self.good, True), (b"bad data", False), (b"bad", False)]:
            with self.subTest(corrupt=corrupt, library=library), self.assertRaises(ValueError):
                self.stage_apk(library, corrupt)
            self.assertEqual(self.target.read_bytes(), b"previous")
            self.assertEqual(list(self.target.parent.iterdir()), [self.target])
        self.stage_apk(self.good)
        self.assertEqual(self.target.read_bytes(), self.good)

    def test_offline_staging_validates_both_copies_and_check_only_never_repairs(self):
        self.source.write_bytes(self.good)
        with patch("prepare_runtime.download", side_effect=AssertionError):
            with self.assertRaises(ValueError):
                prepare(self.pins, self.target, self.source, check=True)
            self.assertFalse(self.target.exists())
            prepare(self.pins, self.target, self.source)
            self.assertEqual(self.target.read_bytes(), self.good)
            self.target.write_bytes(b"bad data")
            with self.assertRaisesRegex(ValueError, "digest"):
                prepare(self.pins, self.target, self.source, check=True)
            self.assertEqual(self.target.read_bytes(), b"bad data")
            prepare(self.pins, self.target, self.source)
            self.source.write_bytes(b"bad data")
            with self.assertRaisesRegex(ValueError, "digest"):
                prepare(self.pins, self.target, self.source)
            self.assertEqual(self.target.read_bytes(), self.good)

    def test_symlink_is_not_a_regular_input(self):
        self.source.write_bytes(self.good)
        self.target.parent.mkdir()
        self.target.symlink_to(self.source)
        with self.assertRaisesRegex(ValueError, "regular file"):
            prepare(self.pins, self.target, self.source, check=True)
