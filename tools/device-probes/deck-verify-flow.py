from pathlib import Path
import runpy, re, json, time, xml.etree.ElementTree as ET
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device, nodes, find, visit=(m[k] for k in ('device','nodes','find','visit'))
def click(*labels):
 if not visit(*labels):
  raise RuntimeError('Control missing: '+repr(labels))
def app(cmd): return device('shell run-as com.meixu6693.dshdeck.dev '+cmd)
rows=nodes()
assert find(rows,'Harness 运行时已就绪') or app('test -f no_backup/harness/active').returncode==0
print('Runtime import complete',flush=True)
click('模型')
click('OpenCode Go')
click('权限')
click('只读')
p=app('cat shared_prefs/harness-sessions.xml')
if p.returncode==0:
 from xml.etree.ElementTree import fromstring
 root=fromstring(p.stdout)
 print('Settings persisted:', any((e.text or '').lower().replace('_','') in ('opencodego','opencode-go') for e in root),any((e.text or '').lower().replace('_','') in ('readonly','read-only') for e in root),flush=True)
click('工作区')
click('新建工作区')
assert device('shell input text Deck-ADB-Check').returncode==0
click('保存')
p=app('cat files/projects/projects-v1.json')
obj=json.loads(p.stdout)
if isinstance(obj,dict): obj=obj.get('projects',[])
fixture=next(t for t in obj if t.get('name')=='Deck-ADB-Check')
assert fixture['harness'] is True
ident=fixture['id']
assert re.fullmatch(r'[a-zA-Z0-9_-]{1,64}',ident)
root='files/sandbox/work/p-'+ident+'/fixtures'
assert app('mkdir -p '+root).returncode==0
d=device("shell 'printf DECK_WORKSPACE_OK | run-as com.meixu6693.dshdeck.dev tee "+root+"/verify.txt >/dev/null'")
assert d.returncode==0
assert app('cat '+root+'/verify.txt').stdout.strip()=='DECK_WORKSPACE_OK'
print('Workspace created and fixture seeded',flush=True)
click('文件')
click('fixtures')
click('verify.txt')
assert find(nodes(),'DECK_WORKSPACE_OK')
print('Nested workspace file and contents shown',flush=True)
