from pathlib import Path
import os,runpy,re,time
s=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
if s['call_active']():raise SystemExit('Active call')
pkg='com.wangzan101.vetroprobe'
if os.environ.get('PROBE_KEEPALIVE') == '1':
    s['device']('shell am force-stop '+pkg)
    extra=' --ez probe-keepalive true'
else:
    extra=''
r=s['device']('shell am start -W -n '+pkg+'/.ProbeActivity'+extra)
print(r.stdout,flush=True)
for _ in range(8):
    pid=s['device']('shell pidof '+pkg).stdout.strip()
    if re.fullmatch(r'\d+',pid):
        r=s['device']('forward tcp:38099 localabstract:webview_devtools_remote_'+pid)
        if not r.returncode:
            print('Android WebView app PID',pid,flush=True)
            break
    time.sleep(1)
else:
    raise SystemExit('Unable to forward WebView test debugger')
