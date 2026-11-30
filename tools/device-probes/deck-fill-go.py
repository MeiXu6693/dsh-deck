import json,pathlib,re,subprocess,time,xml.etree.ElementTree as ET
from getpass import getpass
key=getpass("OpenCode Go API key: ").strip()
if not key:
    raise SystemExit("Enter an API key to continue")
ssh=['ssh','-o','BatchMode=yes','root@100.122.93.11']
adb='docker exec -i adb-tools /opt/platform-tools/adb -s 192.168.3.33:34801'
def remote(command, data=None):
 return subprocess.run(ssh+[adb+' '+command],input=data,text=True,capture_output=True,timeout=32)
def ui():
 p=remote('shell "uiautomator dump /data/local/tmp/deck-config.xml >/dev/null && cat /data/local/tmp/deck-config.xml"')
 if p.returncode or not p.stdout.startswith('<?xml'): return []
 return [n for n in ET.fromstring(p.stdout).iter('node') if n.get('package')=='com.meixu6693.dshdeck.dev']
def find(nodes,label): return next((n for n in nodes if n.get('text')==label and n.get('enabled')=='true'),None)
def coords(node):
 a,b,c,d=map(int,re.findall(r'\d+',node.get('bounds')))
 return (a+c)//2,(b+d)//2
def tap(node):
 x,y=coords(node)
 assert remote(f'shell input tap {x} {y}').returncode==0
def saved():
 call=remote('exec-out run-as com.meixu6693.dshdeck.dev cat files/settings/providers.json')
 try: return any(u.get('name')=='OpenCode Go' for u in json.loads(call.stdout).get('providers',[]))
 except (json.JSONDecodeError,AttributeError): return False
assert remote('shell am start -W -n com.meixu6693.dshdeck.dev/com.meixu6693.dshdeck.ui.MainActivity').returncode==0
for i in range(3):
 nodes=ui()
 if find(nodes,'手机操作') is not None:
  print('Already on Phone operations. OpenCode Go is saved:',saved()); raise SystemExit
 for label in ('开始使用','配置模型','OpenCode Go'):
  n=find(nodes,label)
  if label=='配置模型' and find(nodes,'OpenCode Go') is not None: continue
  if n is not None:
   if label!='配置模型' or n.get('clickable')=='true': tap(n)
   break
 field=next((n for n in ui() if n.get('class')=='android.widget.EditText' and n.get('password')=='true'),None)
 if field is not None: break
else: raise SystemExit('No OpenCode Go API-key field is visible in Deck Dev.')
if not field.get('text'):
 x,y=coords(field)
 script=f'input tap {x} {y}\nsleep 0.6\ninput text {key}\n'
 assert remote('shell -T',script).returncode==0
else:
 print('The masked key field already contains text.')
nodes=ui()
if not nodes: raise SystemExit('Deck Dev lost the foreground while the key was being entered.')
save=find(nodes,'测试并保存')
if save is None:
 remote('shell input keyevent KEYCODE_BACK')
 nodes=ui()
 save=find(nodes,'测试并保存')
if save is None:
 remote('shell input swipe 550 1850 550 1150 350')
 nodes=ui()
 save=find(nodes,'测试并保存')
if save is None: raise SystemExit('The key is entered. Save was not visible in Deck Dev.')
tap(save)
print('OpenCode Go Test and Save submitted.',flush=True)
for i in range(6):
 time.sleep(1)
 nodes=ui()
 if find(nodes,'手机操作') is not None:
  print('Phone operation setup shown. Go saved:',saved(),flush=True)
  print('Targets shown:',[name for name in ('原生 Android','两仪','Shizuku') if find(nodes,name) is not None],flush=True)
  break
 if saved() and find(nodes,'下一步') is not None:
  tap(find(nodes,'下一步'))
  nodes=ui()
  print('OpenCode Go saved; Phone operation setup:',find(nodes,'手机操作') is not None,flush=True)
  break
else: print('OpenCode Go saved:',saved(),flush=True)
