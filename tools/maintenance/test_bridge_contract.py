"""Keep the JS surface guarded even when Android code adds another method."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
SHELL = ROOT / 'app/src/main/java/com/meixu6693/dshdeck/webshell'


class BridgeContract(unittest.TestCase):
    def test_bridge_entry_points_require_current_page(self):
        for file in ('DeckShellBridge.kt', 'WebShellActivity.kt'):
            source = (SHELL / file).read_text()
            methods = re.findall(r'@(?:android\.webkit\.)?JavascriptInterface\s+fun (\w+)[^\n]*?\)\s*(?:: [^={\n]+)?\s*[={]\s*([^\n]+)', source)
            self.assertGreater(len(methods), 0)
            self.assertEqual(len(methods), len(re.findall(r'@(?:android\.webkit\.)?JavascriptInterface\b', source)))
            for name, first in methods:
                self.assertIn('onLoopbackPage', first, name)

    def test_connect_never_grants_phone_control(self):
        source = (SHELL / 'DeckShellBridge.kt').read_text()
        self.assertNotIn('.setEnabled(true)', source)
        self.assertEqual(source.count('.setEnabled(enabled)'), 1)

    def test_mirror_probe_uses_the_signed_recipe(self):
        source = next((ROOT / 'app/src/androidTest').rglob('MirrorProbeDeviceTest.kt')).read_text()
        self.assertIn('RuntimeRecipe.parse', source)
        self.assertNotIn('minirootfs-', source)
