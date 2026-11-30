from pathlib import Path
import runpy, re, sys, time
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device,nodes,find,visit=(m[k] for k in ('device','nodes','find','visit'))
def click(*labels):
 if not visit(*labels):
  raise RuntimeError('Control missing: '+repr(labels))
def send(prompt):
 assert re.fullmatch(r'[-A-Za-z0-9_ ./,]+',prompt)
 rows=nodes()
 target=next(n for n in rows if n.get('class')=='android.widget.EditText')
 m['tap'](target)
 assert device('shell input text '+prompt.replace(' ','%s')).returncode==0
 click('发送','Send')
 print('Prompt sent',flush=True)
if sys.argv[1]=='enter':
 for _ in range(3):
  rows=nodes()
  if find(rows,'Deck-ADB-Check') is not None and find(rows,'新建工作区') is not None: break
  if not visit('返回','Back'): device('shell input keyevent KEYCODE_BACK')
 click('Deck-ADB-Check')
 send('Read fixtures/verify.txt in this workspace and respond with its contents.')
elif sys.argv[1]=='file':
 send('Read fixtures/verify.txt in this workspace and respond with its contents.')
elif sys.argv[1]=='resume':
 send('Reply exactly DECK_RESUME_OK.')
elif sys.argv[1]=='phone':
 send('Open the Calculator app com.miui.calculator and report what is displayed. Use the Deck phone tools.')
elif sys.argv[1]=='status':
 for n in nodes():
  t=n.get('text','')
  if n.get('password')!='true' and re.search(r'失败|处理中|停止|Deck-ADB-Check|DECK_|Harness|OpenCode|Calculator|计算器|Ac[pP]|timeout|unavailable|approval|审批|EACCES|failed',t):
   if not re.search(r'oc_sk_',t): print(t[:480].replace('\n',' '))
 for n in nodes():
  if n.get('content-desc') in ('停止','Stop','取消','Cancel'): print(n.get('content-desc'))
