"""Exercise the bundled FUSE dispatcher without mounting a filesystem or reading user files."""
import errno
import runpy
import unittest
from struct import pack, unpack_from
from unittest.mock import Mock, call

from runtime_contract import ROOT

storage = runpy.run_path(str(ROOT / 'app/src/main/assets/harness/deck-storage.py'))


class PhoneStorageTest(unittest.TestCase):
    def setUp(self):
        self.fs = storage['Storage']({})
        self.meta = {'dir': False, 'ino': '7', 'size': 2}
        self.node = unpack_from('<Q', self.fs.entry('/a', self.meta))[0]
        self.fs.request = Mock(return_value={})

    def test_fsync_keeps_original_handle_and_supports_legacy_path(self):
        self.fs.io_enabled = True
        self.fs.handle(storage['FSYNC'], self.node, pack('<QII', 12, 0, 0))
        self.fs.request.assert_called_once_with('sync', '/a', ino='7', handle=12)
        self.fs.io_enabled = False
        self.fs.handle(storage['FSYNC'], self.node, pack('<QII', 0, 0, 0))
        self.fs.request.assert_called_with('sync', '/a', ino='7')

    def test_truncate_uses_returned_metadata_without_replaying(self):
        self.fs.request.return_value = self.meta
        self.fs.handle(storage['SETATTR'], self.node, pack('<IIQQ', 8, 0, 0, 2))
        self.fs.request.assert_called_once_with('truncate', '/a', ino='7', offset=2)

    def test_old_truncate_reply_requires_matching_identity(self):
        self.fs.request.side_effect = [{}, dict(self.meta, ino='8')]
        with self.assertRaises(OSError) as failure:
            self.fs.handle(storage['SETATTR'], self.node, pack('<IIQQ', 8, 0, 0, 2))
        self.assertEqual(failure.exception.errno, errno.ESTALE)
        self.assertEqual(self.fs.request.call_args_list, [
            call('truncate', '/a', ino='7', offset=2), call('stat', '/a')])

    def test_bad_binary_replies_fail_without_retry(self):
        for op, data, reply in [(1, b'', pack('<iI', 0, 2) + b'ab'),
                                (2, b'a', pack('<iI', 0, 1) + b'x'),
                                (2, b'a', pack('<iI', 0, 2))]:
            self.fs.exchange = Mock(return_value=reply)
            with self.assertRaises(OSError) as failure:
                self.fs.transfer(op, 1, 0, 1, data)
            self.assertEqual(failure.exception.errno, errno.EIO)
            self.fs.exchange.assert_called_once()
