"""Regression cases for the runtime boundary. No Android SDK or signing keys needed."""
import hashlib
import importlib.util
import io
import json
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path

from runtime_contract import LOCK, inputs, validate_engine, validate_lock

spec = importlib.util.spec_from_file_location("verify_apk", Path(__file__).with_name("verify-apk.py"))
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


class RuntimeContractTest(unittest.TestCase):
    def setUp(self):
        self.recipe, self.files = inputs()
        self.lib = b"fixture"
        for key in ("libjanux", "bwrap", "closure"):
            self.recipe[key].update(bytes=len(self.lib), sha256=hashlib.sha256(self.lib).hexdigest())

    def test_history_only_accepts_distinct_previous_writers_and_pinned_source(self):
        current = self.recipe["libjanux"]["sha256"]
        for invalid in ("a" * 64, ["unknown"], [current], ["b" * 64] * 2):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                validate_engine(dict(self.recipe, previousStoreWriters=invalid))
        for changes in ({"version": "0.0.0"}, {"commit": "invalid"}, {"url": "https://example.invalid"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                validate_engine(dict(self.recipe, oronix=dict(self.recipe["oronix"], **changes)))

    def check(self, extras=(), replace=None):
        archive = io.BytesIO()
        items = {**self.files, audit.NATIVE: self.lib,
                 **dict.fromkeys(audit.JANUX_ASSETS, self.lib), **(replace or {})}
        with warnings.catch_warnings(), zipfile.ZipFile(archive, "w") as z:
            warnings.simplefilter("ignore", UserWarning)
            for key, data in [*items.items(), *extras]:
                z.writestr(key, data)
        with zipfile.ZipFile(archive) as z:
            audit.verify_contents(z, self.recipe, self.files)

    def test_only_the_reviewed_recovery_files_are_accepted(self):
        for leaf in ("deck-rescue.yml", "rescue/manifest.json", "rescue/client.js", "rescue/host.mjs"):
            path = "assets/harness/" + leaf
            self.assertIn(path, self.files)
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.check(replace={path: b"changed"})
        with self.assertRaises(ValueError):
            self.check([("assets/harness/rescue/extra.js", b"extra")])
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp)
            for key, data in self.files.items():
                if key != LOCK:
                    target = app / "src/main" / key
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(data)
            self.assertEqual(inputs(app)[1], self.files)
            folder = app / "src/main/assets/harness/rescue"
            extra = folder / "extra.js"
            extra.touch()
            with self.assertRaises(ValueError):
                inputs(app)
            extra.unlink()
            folder.rename(app / "renamed")
            folder.symlink_to(app / "renamed", target_is_directory=True)
            with self.assertRaises(ValueError):
                inputs(app)

    def test_all_variants_require_only_the_supported_abi(self):
        self.check()
        for name in ("lib/x86/libandroidx.graphics.path.so", "LIB/ARM64-V8A/library.so", "lib/arm64-v8a/a/b.so"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.check([(name, b"fixture")])

    def test_payloads_and_ambiguous_paths_are_rejected(self):
        for name in (LOCK, "assets/other/package-lock.json", "assets/.npm/foo",
                     "assets/else/package.json", "assets/Sandbox/other", "assets/.npm-cli/foo",
                     "assets/appine/demo", "assets/old/node_modules/pkg/a.js", "assets/other/pnpm.zip",
                     "lib/x86/libappine.so", "lib/arm64-v8a/libproot.so", "assets/../lib/file",
                     "assets/extra/foo.cjs", "assets/harness/npm.tgz", "assets/tmp/node", "assets/.cache/artifact.node"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.check([(name, b"x")])
        for signature in (b"\x1f\x8b\x08", b"\xfd7zXZ\x00", b"PK\x03\x04", b"\x7fELF"):
            with self.assertRaises(ValueError):
                self.check([("assets/other/data.bin", signature)])

    def test_public_suffix_database_must_match_the_dependency(self):
        with self.assertRaisesRegex(ValueError, "Wrong runtime input"):
            self.check([(audit.PUBLIC_SUFFIX, b"x" * audit.PUBLIC_SUFFIX_PIN["bytes"])])
        with self.assertRaises(ValueError):
            self.check([("assets/publicsuffixes.gz", b"x")])

    def test_apk_copies_and_native_digest_must_match(self):
        for name in (LOCK, *audit.JANUX_ASSETS,
                     "assets/sandbox/deck", "assets/harness/deck-runtime.mjs", audit.NATIVE):
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.check(replace={name: b"changed"})

    def test_janux_requires_exactly_one_engine_and_pinned_bootstrap(self):
        for path in ("lib/arm64-v8a/libappine.so", "assets/janux/nix.zip", "assets/janux/other",
                     "lib/x86/libjanux.so", "assets/other/libjanux.so", "assets/other/rootfs.gz",
                     audit.NATIVE, *audit.JANUX_ASSETS):
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.check([(path, self.lib)])
        link = zipfile.ZipInfo("assets/other/link")
        link.external_attr = 0o120777 << 16
        with self.assertRaisesRegex(ValueError, "Symlink"):
            self.check([(link, b"target")])

    def test_bridge_owns_members_but_lock_still_covers_bundled_files(self):
        lock = json.loads(self.files[LOCK])
        packages = lock["packages"]
        parent = "node_modules/dsh-deck-bridge"
        bridge = packages[parent]
        provider = "dsh-cua-android"
        for child in list(bridge["bundleDependencies"]):
            if child != provider:
                bridge["bundleDependencies"].remove(child)
                del bridge["dependencies"][child], packages[parent + "/node_modules/" + child]
        validate_lock(json.dumps(lock).encode())
        bridge["bundleDependencies"].append("extra-provider")
        bridge["dependencies"]["extra-provider"] = "1.0.0"
        with self.assertRaisesRegex(ValueError, "Incomplete plugin group"):
            validate_lock(json.dumps(lock).encode())
        extra_path = parent + "/node_modules/extra-provider"
        extra = packages[extra_path] = {"version": "1.0.0", "inBundle": True}
        nested = packages[extra_path + "/node_modules/helper"] = {"version": "1.0.0", "inBundle": True}
        validate_lock(json.dumps(lock).encode())
        nested["integrity"] = "invalid"
        with self.assertRaisesRegex(ValueError, "bridge tarball"):
            validate_lock(json.dumps(lock).encode())
        del nested["integrity"]
        extra["resolved"] = "file:/tmp/pkg"
        with self.assertRaisesRegex(ValueError, "bridge tarball"):
            validate_lock(json.dumps(lock).encode())

    def test_android_provider_must_be_unique_and_match_lock(self):
        parent = "node_modules/dsh-deck-bridge"
        for children in ([], ["extra-provider"], ["dsh-cua-android", "dsh-cua-android"]):
            lock = json.loads(self.files[LOCK])
            lock["packages"][parent]["bundleDependencies"] = children
            with self.subTest(children=children), self.assertRaisesRegex(ValueError, "Invalid bundle declaration"):
                validate_lock(json.dumps(lock).encode())
        lock = json.loads(self.files[LOCK])
        lock["packages"][parent]["dependencies"]["dsh-cua-android"] = "0.0.0"
        with self.assertRaisesRegex(ValueError, "Android CUA version mismatch"):
            validate_lock(json.dumps(lock).encode())

    def test_even_rehashed_lock_requires_registry_metadata(self):
        for change in ({"resolved":"file:/tmp/pkg"}, {"resolved":"https://example.org/pkg.tgz"},
                       {"scripts":{"install":"run"}}, {"integrity":"invalid"}, {"inBundle":True}):
            lock = json.loads(self.files[LOCK])
            lock["packages"]["node_modules/pnpm"].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                validate_lock(json.dumps(lock).encode())
        with self.assertRaises(ValueError):
            validate_lock(b'{"packages": {}, "packages": {}}')
