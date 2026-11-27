from pathlib import Path
import runpy,subprocess,re,json
m=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
cmd='shell run-as '+m['app']+' '
id=next(e['id'] for e in json.loads(m['device'](cmd+'cat files/projects/projects-v1.json').stdout)['projects'] if e['name']=='Mika-ADB-Check')
base='files/sandbox/work/p-'+id+'/.dsh/sessions'
assert re.fullmatch('[a-z0-9-]+',id)
f=next(e for e in m['device'](cmd+'find '+base+' -name session.v4.jsonl.zstd').stdout.splitlines() if e.startswith(base))
assert re.fullmatch('[a-zA-Z0-9._/-]+',f)
args=m['ssh']+[m['adb']+'exec-out run-as '+m['app']+' cat '+f]
p=subprocess.run(args,capture_output=True,timeout=15,check=True)
q=subprocess.run(['zstd','-dc'],input=p.stdout,capture_output=True)
print('Compressed size:',len(p.stdout),'Decoded size:',len(q.stdout),'Decode exit:',q.returncode)
for line in q.stdout.splitlines()[:8]:
 try:
  e=json.loads(line)
  print('JSON record:',e.get('type'),sorted(e.keys()))
 except Exception: print('invalid JSON line; length',len(line))
