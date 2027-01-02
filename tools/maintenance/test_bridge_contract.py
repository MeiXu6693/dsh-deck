"""Keep the JS surface guarded even when Android code adds another method."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
SHELL = ROOT / 'app/src/main/java/com/meixu6693/dshdeck/webshell'


class BridgeContract(unittest.TestCase):
    def test_bridge_entry_points_require_current_page(self):
        total = 0
        annotation = r'@(?:android\.webkit\.)?JavascriptInterface\b'
        for file in SHELL.glob('*.kt'):
            source = file.read_text()
            methods = re.findall(annotation + r'\s+fun (\w+)\(proof: String\?[^)]*\)\s*(?:: [^={\n]+)?\s*[={]\s*([^\n]+)', source)
            self.assertEqual(len(methods), len(re.findall(annotation, source)), file.name)
            for name, first in methods:
                self.assertIn('authorized(proof)', first, name)
            total += len(methods)
        self.assertGreater(total, 0)
        activity = (SHELL / 'WebShellActivity.kt').read_text()
        self.assertIn('authorized = pageAccess::authorized', activity)

    def test_debug_switches_do_not_enable_process_wide_access_in_release(self):
        # One process-wide switch. Signed development APKs keep android:debuggable false.
        owner = SHELL / 'WebViewDebugging.kt'
        sources = [path for flavor in ('main', 'standard', 'gecko')
                   for path in (ROOT / 'app/src' / flavor).rglob('*.kt')]
        switches = [
            (path, argument)
            for path in sources
            for argument in re.findall(r'\bsetWebContentsDebuggingEnabled\(([^)]*)\)', path.read_text())
        ]
        self.assertEqual(switches, [(owner, 'BuildConfig.DEBUG || dev')])
        gecko = [value for path in sources
                 for value in re.findall(r'\bremoteDebuggingEnabled\(([^)]*)\)', path.read_text())]
        self.assertEqual(gecko, ['false'])
        body = owner.read_text().split('fun configureWebViewDebugging() {', 1)[1].split('}', 1)[0]
        self.assertEqual(' '.join(body.split()),
            'val dev = AppUpdateChannelRule.of(BuildConfig.APPLICATION_ID, BuildConfig.BUILD_TYPE, '
            'BuildConfig.VERSION_NAME) == AppUpdateChannel.Dev '
            'WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG || dev)')
        for entry in (SHELL / 'WebShellActivity.kt', SHELL.parent / 'remote/RemoteConnection.kt'):
            self.assertEqual(len(re.findall(r"(?m)^\s+configureWebViewDebugging\(\)\s*$", entry.read_text())), 1, entry)
        self.assertIn("import com.meixu6693.dshdeck.webshell.configureWebViewDebugging",
                      (SHELL.parent / 'remote/RemoteConnection.kt').read_text())

    def test_connect_never_grants_phone_control(self):
        source = (SHELL / 'DeckShellBridge.kt').read_text()
        self.assertNotIn('.setEnabled(', source)
        self.assertNotIn('setPhoneControlEnabled', source)
        self.assertNotIn('PhoneControlSettings.get(activity).enabled', source)

    def test_mirror_probe_uses_the_signed_recipe(self):
        source = next((ROOT / 'app/src/androidTest').rglob('MirrorProbeDeviceTest.kt')).read_text()
        self.assertIn('JanuxClosure(context.assets.open(BundledRuntime.ASSET)', source)
        self.assertIn('closure.items.maxBy { it.bytes }', source)
        self.assertIn('val mirrors = sample.sources', source)
        self.assertIn('DownloadMirror.probe(', source)
        self.assertIn('expectedSize = sample.bytes', source)
        self.assertNotIn('minirootfs-', source)
