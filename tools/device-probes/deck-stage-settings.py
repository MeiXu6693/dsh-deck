import os, shlex
import re, subprocess, time, xml.etree.ElementTree as X
config='/data/git/.ssh/config'
ssh=['ssh','-F',config,'-o','BatchMode=yes','unraid'] if os.path.isfile(config) else ['ssh','-o','BatchMode=yes','root@100.122.93.11']
serial=os.environ.get('DECK_ADB_SERIAL','192.168.3.33:34801')
adb='docker exec adb-tools /opt/platform-tools/adb -s '+shlex.quote(serial)+' '
app='com.meixu6693.dshdeck.dev'
apk='/mnt/cache/deck-dev/build-app/outputs/apk/debug/app-debug.apk'
def run(cmd,timeout=30):
 return subprocess.run(ssh+[cmd],capture_output=True,text=True,timeout=timeout)
def device(cmd,timeout=30):
 return run(adb+cmd,timeout)
def foreground():
 return device('shell "dumpsys activity activities | grep topResumedActivity | tail -1"').stdout
def ui():
 status=device('shell "uiautomator dump /data/local/tmp/deck-verification.xml >/dev/null && cat /data/local/tmp/deck-verification.xml"')
 return list(X.fromstring(status.stdout).iter('node')) if status.stdout.startswith('<?xml') else []
def tap(node):
 points=list(map(int,re.findall(r'\d+',node.get('bounds'))))
 x,y=(points[0]+points[2])//2,(points[1]+points[3])//2
 return device(f'shell input tap {x} {y}').returncode
def installed():
 result=device(f'shell pm path {app}').stdout.strip().removeprefix('package:')
 if result.startswith('/data/app/'):
  return device('shell sha256sum '+result).stdout.partition(' ')[0]
def call_active():
 top=foreground().lower()
 return any(x in top for x in ('voip','com.android.incallui','incallactivity'))
if __name__=='__main__':
 expected=run('sha256sum '+apk).stdout.partition(' ')[0]
 assert len(expected)==64
 if expected!=installed():
  staged = device('shell sha256sum /sdcard/Download/Deck-Harness-dev.apk').stdout.partition(' ')[0]
  assert staged==expected,'The staged package did not match the Tower build.'
  device('shell am start -W -a android.intent.action.VIEW -d file:///sdcard/Download/Deck-Harness-dev.apk -t application/vnd.android.package-archive')
  for _ in range(5):
   if expected==installed(): break
   nodes=ui()
   button=next((n for n in nodes if n.get('package','').startswith('com.miui.packageinstaller') and n.get('text') in {'继续安装','安装','更新','继续更新','确认更新','仍然安装'} and n.get('enabled')=='true'),None)
   if button is None: time.sleep(2)
   else: tap(button); time.sleep(2)
 assert expected==installed(),'The new APK is stored in Downloads but was not installed.'
 print('Installed Deck Dev package matches the Tower build SHA-256.',flush=True)
