from pathlib import Path
import datetime,json,runpy,time
w=runpy.run_path(str(Path(__file__).with_name("vetro-guest-poll.py")))
s=w['s']
v=w['v']
if s['call_active'](): raise SystemExit('Active call')
def sample():
    return json.loads(v['evaluate']("""JSON.stringify({
        visibility:document.visibilityState, frames:window.vetroState?.perf?.frames,
        adb:window.vetroAndroid?.state()?.adb?.state,
        steps:document.querySelector('#stats')?.textContent?.slice(0,120)
    })""",8))

def report(label, obj):
    print(datetime.datetime.now().isoformat(timespec='seconds'),label,obj,flush=True)
report('visible baseline',sample())
s['device']('shell am start -W -a android.settings.SETTINGS')
assert 'com.android.settings/' in s['foreground']()
t=time.monotonic()
failed=0
for n, seconds in enumerate((1, 15, 30, 60, 120, 180, 240, 300, 420, 540, 600)):
    time.sleep(max(0, t + seconds - time.monotonic()))
    top=s['foreground']()
    if 'com.android.settings/' not in top:
        report('host foreground changed',top.strip())
        break
    try:
        m=sample()
        report('background '+str(round(time.monotonic()-t)),m)
        if m['visibility']!='hidden':
            report('invalid arm','WebView did not report hidden')
            break
        if n in (0,3,7):
            report('key action submitted',v['evaluate']("(()=>{document.querySelector('#nav-recents').click();return document.visibilityState})()",8))
        if m['adb']=='ready' and n in (0,2,5,9,10):
            report('guest shell',w['guest']('getprop sys.boot_completed; uptime',12))
        failed=0
    except Exception as e:
        failed+=1
        report('unresponsive',type(e).__name__)
        if failed>=3:break
