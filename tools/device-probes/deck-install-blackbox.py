from pathlib import Path
import runpy,time
m=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
device,ui,tap=(m[f] for f in ('device','ui','tap'))
def ready(): return device('shell pm path top.niunaijun.blackbox').stdout.strip().startswith('package:')
if not ready():
 assert device('shell am start -W -a android.intent.action.VIEW -d file:///sdcard/Download/BlackBoxReborn-v2.1.0.apk -t application/vnd.android.package-archive').returncode==0
 for i in range(8):
  if ready(): break
  rows=ui()
  button=next((n for n in rows if n.get('package')=='com.miui.packageinstaller' and n.get('text') in ('安装','继续安装','仍然安装') and n.get('enabled')=='true'),None)
  if button is not None: tap(button)
  time.sleep(1)
assert ready()
print('Verified BlackBoxReborn package is installed.',flush=True)
