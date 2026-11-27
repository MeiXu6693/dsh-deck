from pathlib import Path
import datetime,runpy,time
w=runpy.run_path(str(Path(__file__).with_name("vetro-guest-poll.py")))
s=w['s']; v=w['v']
assert not s['call_active']()
def log(phase,msg):
 print(datetime.datetime.now().isoformat(timespec='seconds'),phase,msg,flush=True)
try:
 log('visible before switch',w['metric'](8))
except Exception as e:
 log('precondition failed',str(e))
 raise
assert 'com.wangzan101.vetroprobe/' in s['foreground']()
s['device']('shell am start -W -a android.settings.SETTINGS')
assert 'com.android.settings/' in s['foreground']()
t=time.monotonic()
for seconds in (1,15,30,60):
 time.sleep(max(0,t+seconds-time.monotonic()))
 if 'com.android.settings/' not in s['foreground'](): raise SystemExit('Background run interrupted by host app change')
 try:
  sample=w['metric'](8)
  log('background at '+str(seconds),sample)
  if sample['visibility'] != 'hidden':raise RuntimeError('Expected hidden WebView')
  if seconds==1:
   v['evaluate']("(()=>{document.querySelector('#nav-recents').click();return 1})()",8)
 except Exception as e:log('probe error at '+str(seconds),type(e).__name__)
