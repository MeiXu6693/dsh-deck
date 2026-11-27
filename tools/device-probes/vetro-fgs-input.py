from pathlib import Path
import datetime,re,runpy,sys,time,xml.etree.ElementTree as ET
w=runpy.run_path(str(Path(__file__).with_name("vetro-guest-poll.py")))
s=w['s']
v=w['v']
def log(*args): print(datetime.datetime.now().isoformat(timespec='seconds'),*args,flush=True)
def valid():
    if 'com.android.settings/' not in s['foreground']():
        raise RuntimeError('Host no longer on Settings')
def adb(cmd,limit=45):
    valid()
    ret=w['guest'](cmd,limit)
    if ret.get('exitCode'):
        raise RuntimeError(str(ret.get('stderr') or ret.get('stdout'))[:350])
    return ret.get('stdout','').strip()
def tree():
    out=adb('uiautomator dump /data/local/tmp/vetro-background.xml >/dev/null && cat /data/local/tmp/vetro-background.xml',30)
    return list(ET.fromstring(out[out.index('<?xml'):]).iter('node'))
def tap(n):
    x1,y1,x2,y2=map(int,re.findall(r'\d+',n.get('bounds','')))
    adb(f'input tap {(x1+x2)//2} {(y1+y2)//2}')
for _ in range(36):
    valid()
    try:
        m=w['metric'](8)
        if m['visibility']=='hidden' and m['ready']=='ready':
            log('guest ADB ready',m['frames'])
            break
    except Exception as e:log('sample',type(e).__name__)
    time.sleep(10)
else:sys.exit('Guest ADB did not become ready within the observation window')
log('identity',adb('getprop ro.build.version.release'))
adb('am start -a android.settings.SETTINGS')
search=None
for _ in range(5):
    nodes=tree()
    search=next((n for n in nodes if (
        'search' in n.get('resource-id','').lower() or 'search settings' in n.get('text','').lower())
     and n.get('package','').startswith('com.android.settings')),None)
    if search is not None: break
    time.sleep(2)
if search is None:sys.exit('Could not find guest Settings search')
tap(search)
token='VetroBackgroundProbe'
adb('input text '+token)
for _ in range(3):
    nodes=tree()
    if any(token in n.get('text','') for n in nodes):
        m=w['metric'](8)
        assert m['visibility']=='hidden'
        log('verified guest text while host remained in Settings',m['frames'])
        break
    time.sleep(3)
else:sys.exit('Guest Settings did not contain typed text')
