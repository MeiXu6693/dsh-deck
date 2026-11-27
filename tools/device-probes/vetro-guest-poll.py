from pathlib import Path
import json,runpy,sys,time
v=runpy.run_path(str(Path(__file__).with_name("vetro-phone-probe.py")))
s=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))

def guest(cmd,timeout=12):
    return v['evaluate']('window.vetroAndroid.shell('+json.dumps(cmd)+')',timeout)

def metric(timeout=5):
    return json.loads(v['evaluate']("""JSON.stringify({
        visibility:document.visibilityState, now:Date.now(),
        frames:window.vetroState?.perf?.frames ?? 0,
        ready:window.vetroAndroid?.state?.()?.adb?.state,
        boot:window.vetroState?.boot,
        note:document.getElementById('status')?.textContent
    })""",timeout))

def bench():
    for before in range(3):
        m=metric(10)
        print('baseline',m,flush=True)
        if m.get('ready') == 'device' or m.get('boot'): break
        time.sleep(5)
    print('guest identity',guest('getprop ro.build.version.release'),flush=True)

if __name__=='__main__':
    if len(sys.argv)>1: print(guest(' '.join(sys.argv[1:])))
    else: bench()
