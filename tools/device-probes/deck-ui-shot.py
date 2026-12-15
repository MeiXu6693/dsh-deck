from pathlib import Path
import runpy,subprocess,sys
m=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
assert 'com.meixu6693.dshdeck.dev/' in m['foreground']()
p=subprocess.run(m['ssh']+[m['adb']+'exec-out screencap -p'],capture_output=True,timeout=10)
assert p.stdout.startswith(b'\x89PNG')
open(sys.argv[1] if len(sys.argv)>1 else '/tmp/deck-sidebar-current.png','wb').write(p.stdout)
