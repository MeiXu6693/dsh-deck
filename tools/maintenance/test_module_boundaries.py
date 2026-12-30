"""Dependency direction and placement checks for the runtime modules."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
GRAPH = {"install": set(), "web-contract": set(), "janux": {"core"}, "core": set(),
         "app": {"install", "web-contract", "janux", "core"}}


class ModuleBoundaries(unittest.TestCase):
    def test_project_dependencies(self):
        settings = (ROOT / "settings.gradle.kts").read_text()
        for module, expected in GRAPH.items():
            with self.subTest(module=module):
                self.assertIn(f'":{module}"', settings)
                script = (ROOT / module / "build.gradle.kts").read_text()
                self.assertEqual(expected, set(re.findall(r'project\(\s*"[:]([^"]+)"', script)))

    def test_jvm_contracts(self):
        for name in ("install", "web-contract", "janux"):
            for path in (ROOT / name / "src/main").rglob("*"):
                if path.suffix in {".kt", ".java"}:
                    self.assertNotRegex(path.read_text(), r"(?m)^\s*import (?:android|androidx)\.", str(path))

    def test_owners(self):
        for module, files in {
            "janux": ("JanuxRuntime.kt", "GuestWorkspace.kt", "GuestRuntime.kt"),
            "install": ("DshInstall.kt", "DshSelection.kt", "RuntimeArchive.kt"),
            "web-contract": ("ShellOrigin.kt", "HostHealth.kt", "WebPageLinks.kt"),
            "app": ("DeckShellBridge.kt", "WebShellActivity.kt", "JanuxBootstrap.kt"),
        }.items():
            for filename in files:
                owners = [name for name in GRAPH if any((ROOT / name / "src/main").rglob(filename))]
                self.assertEqual([module], owners, filename)
